#!/usr/bin/env bash
# Signs and publishes one XamPulse agent release to releases/<version>/ in the release bucket.
#
#   bash deploy/xampulse/release/publish-release.sh <folder> <version> [--also-latest]
#
# <folder> holds the files built for the release (agent and collector for amd64 and arm64, and the Beyla archives).
# The script writes SHA256SUMS, has AWS KMS sign it (the private key never leaves KMS), checks the signature against
# the key the install script pins, and uploads. A published version is never replaced: a fixed build gets a new name.
# --also-latest also copies the release to latest/, for servers whose XamOps backend names no release yet.
# Needs: aws (allowed kms:Sign and kms:GetPublicKey on the key, s3:PutObject on the bucket), openssl, base64, curl.
# See deploy/xampulse/release/README.md.
set -euo pipefail

KEY=${XP_RELEASE_KEY:-alias/xamops-xampulse-release}
KEY_REGION=${XP_RELEASE_KEY_REGION:-ap-south-1}
BUCKET=${XP_RELEASE_BUCKET:-xamopscftemplate}
PREFIX=${XP_RELEASE_PREFIX:-xampulse/releases}
PUBLIC_URL=${XP_RELEASE_BASE_URL:-https://xamopscftemplate.s3.ap-south-1.amazonaws.com/xampulse/releases}
HERE=$(cd "$(dirname "$0")" && pwd)
INSTALLER=${XP_INSTALLER:-$HERE/../../../cloudformation/xampulse/ssm-snippets/install-linux.sh}

die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
say() { printf '\n== %s\n' "$*"; }

[ $# -ge 2 ] || die "usage: $0 <folder> <version> [--also-latest]"
FOLDER=$(cd "$1" && pwd)
VERSION=$2
ALSO_LATEST=no
[ "${3:-}" = "--also-latest" ] && ALSO_LATEST=yes

# The same rule as the installer and the backend: a plain folder name.
[[ "$VERSION" =~ ^[A-Za-z0-9._-]{1,32}$ ]] && [[ "$VERSION" != *..* ]] && [ "$VERSION" != latest ] \
  || die "version must be 1-32 letters, digits, '.', '_' or '-' (for example 1.7.0), not 'latest'"
for tool in aws openssl base64 curl; do command -v "$tool" >/dev/null || die "$tool is not installed"; done
[ -r "$INSTALLER" ] || die "cannot read the install script at $INSTALLER (set XP_INSTALLER)"
if command -v sha256sum >/dev/null; then sha256() { sha256sum "$1"; }; else sha256() { shasum -a 256 "$1"; }; fi

say "Files in $FOLDER"
FILES=()
for f in xampulse-agent_linux_amd64 xampulse-agent_linux_arm64 xampulse-otelcol_linux_amd64 xampulse-otelcol_linux_arm64; do
  [ -f "$FOLDER/$f" ] || die "missing $f"
  FILES+=("$f")
done
for f in xampulse-beyla_linux_amd64.tar.gz xampulse-beyla_linux_arm64.tar.gz; do
  if [ -f "$FOLDER/$f" ]; then FILES+=("$f"); else echo "note: no $f (servers will not get application tracing from this release)"; fi
done
for f in "$FOLDER"/*; do
  case " ${FILES[*]} SHA256SUMS SHA256SUMS.sig " in *" $(basename "$f") "*) ;; *) echo "note: $(basename "$f") is not part of a release; not uploaded" ;; esac
done

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
( cd "$FOLDER" && for f in "${FILES[@]}"; do sha256 "$f"; done ) > "$WORK/SHA256SUMS"
cat "$WORK/SHA256SUMS"
# A signature vouches for these exact files on every customer server: a person compares the checksums first.
if [ "${XP_YES:-}" != 1 ]; then
  printf '\nSign and publish exactly these files as %s? Compare the checksums with the build first. [y/N] ' "$VERSION"
  read -r answer
  case "$answer" in y|Y|yes) ;; *) die "stopped; nothing was signed or uploaded" ;; esac
fi

say "Signing with $KEY ($KEY_REGION)"
openssl dgst -sha256 -binary "$WORK/SHA256SUMS" > "$WORK/digest"
aws kms sign --region "$KEY_REGION" --key-id "$KEY" --message "fileb://$WORK/digest" --message-type DIGEST \
  --signing-algorithm ECDSA_SHA_256 --query Signature --output text > "$WORK/SHA256SUMS.sig"
aws kms get-public-key --region "$KEY_REGION" --key-id "$KEY" --query PublicKey --output text | base64 -d > "$WORK/key.der"
openssl pkey -pubin -inform DER -in "$WORK/key.der" -out "$WORK/key.pem"

# The check every server makes (install-linux.sh, verify_release).
base64 -d < "$WORK/SHA256SUMS.sig" > "$WORK/sig.der"
openssl dgst -sha256 -verify "$WORK/key.pem" -signature "$WORK/sig.der" "$WORK/SHA256SUMS" >/dev/null \
  || die "the signature KMS returned does not verify"
KEY_BODY=$(grep -v -- '-----' "$WORK/key.pem" | tr -d '\n\r ')
# Each key pinned in the install script's RELEASE_KEYS, as one base64 line.
awk '/-----BEGIN PUBLIC KEY-----/ { k = 1; b = ""; next } /-----END PUBLIC KEY-----/ { if (k) print b; k = 0; next } k { b = b $0 }' \
  "$INSTALLER" | tr -d '\r ' > "$WORK/pinned"
grep -qxF "$KEY_BODY" "$WORK/pinned" \
  || die "this key is not pinned in $INSTALLER: servers would refuse the release. Pin it first (README.md)."
echo "signature verified with the pinned key"

say "Checking that $VERSION is new"
if aws s3api head-object --bucket "$BUCKET" --key "$PREFIX/$VERSION/SHA256SUMS" >/dev/null 2>&1; then
  die "$PREFIX/$VERSION/ is already published. Versions are never replaced: publish the build under a new version name."
fi

upload() { # $1 = folder name under the prefix. Binaries first, then the signature, then SHA256SUMS: an installer that
           # sees the new SHA256SUMS also finds its signature and its files.
  for f in "${FILES[@]}"; do
    aws s3 cp --only-show-errors "$FOLDER/$f" "s3://$BUCKET/$PREFIX/$1/$f"
  done
  aws s3 cp --only-show-errors --content-type text/plain "$WORK/SHA256SUMS.sig" "s3://$BUCKET/$PREFIX/$1/SHA256SUMS.sig"
  aws s3 cp --only-show-errors --content-type text/plain "$WORK/SHA256SUMS" "s3://$BUCKET/$PREFIX/$1/SHA256SUMS"
  for f in SHA256SUMS SHA256SUMS.sig; do
    curl -fsS --max-time 30 "$PUBLIC_URL/$1/$f" | cmp -s - "$WORK/$f" \
      || die "$PUBLIC_URL/$1/$f is not publicly readable or differs: servers download it without credentials"
  done
  echo "published $PUBLIC_URL/$1/"
}

say "Uploading releases/$VERSION/"
upload "$VERSION"
if [ "$ALSO_LATEST" = yes ]; then
  say "Uploading releases/latest/"
  upload latest
fi

say "Done. Next, the backend settings (README.md, Rolling it out):"
echo "  a new release, staged:  XAMPULSE_RELEASE_CANDIDATE_VERSION=$VERSION  XAMPULSE_RELEASE_CANARY_AWS_ACCOUNTS=<our accounts>"
echo "                          then XAMPULSE_RELEASE_CANDIDATE_PERCENT=10, then 100"
echo "  the first signed release (what every server already runs):  XAMPULSE_RELEASE_STABLE_VERSION=$VERSION"

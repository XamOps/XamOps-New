#!/usr/bin/env bash
#
# Publishes the AutoSpotting-only CloudFormation templates to the template bucket, under the version that is
# in the template's own metadata:
#
#   s3://<bucket>/autospotting-only/<version>/xamops-autospotting-only-role.yml
#   s3://<bucket>/autospotting-only/<version>/xamops-autospotting-events-nested.yaml
#
# The quick-create link and the "View template" link the backend builds point at these keys
# (autospotting.only.template-url and autospotting.only.events-template-url), so a customer's stack is created
# from exactly what is published here.
#
# The default is a DRY RUN: nothing is read from or written to AWS (the script does not call `aws` at all).
# Uploading needs --apply. A key that already exists is never overwritten (OQ-18: only the platform owner
# replaces a published version, by hand); bump the template version instead. After an upload the object is read
# back and its sha256 compared with the local file.
#
#   ./scripts/publish-autospotting-only-template.sh uat            # plan only
#   ./scripts/publish-autospotting-only-template.sh prod --apply   # upload
#
# Environment: TEMPLATE_BUCKET (default xamops-cloudformation-templates). The region is fixed to ap-south-1.
#
set -euo pipefail
ENV="${1:-}"
APPLY="${2:-}"
BUCKET="${TEMPLATE_BUCKET:-xamops-cloudformation-templates}"
REGION="ap-south-1"
if [[ -z "$ENV" || ! "$ENV" =~ ^(uat|preprod|prod)$ || ( -n "$APPLY" && "$APPLY" != "--apply" ) ]]; then
  echo "usage: $0 <uat|preprod|prod> [--apply]" >&2
  exit 2
fi
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CFN="$ROOT/cloudformation"
MAIN="xamops-autospotting-only-role.yml"
NESTED="xamops-autospotting-events-nested.yaml"
PROPS="$ROOT/xamops-service/src/main/resources/application-${ENV}.properties"
CAPS="$ROOT/xamops-service/src/main/java/com/xammer/cloud/service/autospotting/aws/AsOnlyCapabilities.java"
for f in "$CFN/$MAIN" "$CFN/$NESTED" "$PROPS" "$CAPS"; do
  [[ -f "$f" ]] || { echo "Missing file: $f" >&2; exit 1; }
done

sha() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi
}
fail() { echo "ERROR: $*" >&2; exit 1; }

# The version in the template's metadata (the first TemplateVersion key, indented under Metadata.XamOps).
VERSION="$(grep -E '^    TemplateVersion:' "$CFN/$MAIN" | head -1 | sed -E 's/^[^:]+:[[:space:]]*//' | tr -d "[:space:]'\"")"
[[ "$VERSION" =~ ^as-[0-9]{4}\.[0-9]{2}\.[0-9]+$ ]] || fail "template version '$VERSION' is not as-YYYY.MM.N"
# The version the backend requires (AsOnlyCapabilities.MINIMUM_VERSION): publishing anything else would leave the
# backend asking customers to update to a version that is not there, or to run one it does not know.
REQUIRED="$(grep -E 'MINIMUM_VERSION[[:space:]]*=' "$CAPS" | head -1 | sed -E 's/.*"([^"]+)".*/\1/')"
[[ "$VERSION" == "$REQUIRED" ]] || fail "template version $VERSION differs from AsOnlyCapabilities.MINIMUM_VERSION $REQUIRED"

# The version segment of the URLs the environment's properties file points at. A blank value (prod and preprod
# take the URL from the environment) is skipped; the URL given at deploy time must match what is published here.
prop_default() {
  local v
  v="$(grep -E "^[[:space:]]*$1[[:space:]]*=" "$PROPS" | tail -1 | cut -d= -f2- | tr -d '[:space:]' || true)"
  v="${v#\$\{}"; v="${v%\}}"
  [[ "$v" == *:* ]] && v="${v#*:}" || v=""
  echo "$v"
}
for key in 'autospotting\.only\.template-url' 'autospotting\.only\.events-template-url'; do
  url="$(prop_default "$key")"
  if [[ -n "$url" ]]; then
    seg="$(echo "$url" | sed -nE 's#.*/autospotting-only/([^/]+)/.*#\1#p')"
    [[ "$seg" == "$VERSION" ]] || fail "$key in $(basename "$PROPS") points at version '$seg', the template is $VERSION"
    case "$url" in
      *"/$MAIN"|*"/$NESTED") ;;
      *) fail "$key does not end in $MAIN or $NESTED: $url" ;;
    esac
  fi
done

PREFIX="autospotting-only/$VERSION"
echo "Environment : $ENV"
echo "Version     : $VERSION (matches AsOnlyCapabilities.MINIMUM_VERSION)"
echo "Bucket      : s3://$BUCKET ($REGION)"
for f in "$MAIN" "$NESTED"; do
  echo "  $f"
  echo "    sha256 $(sha "$CFN/$f")"
  echo "    -> s3://$BUCKET/$PREFIX/$f"
done

if [[ "$APPLY" != "--apply" ]]; then
  echo
  echo "Dry run: nothing was uploaded. Run again with --apply to publish."
  exit 0
fi

command -v aws >/dev/null 2>&1 || fail "the aws CLI is required for --apply"
export AWS_DEFAULT_REGION="$REGION"
# Refuse to overwrite: every key must be provably absent (404) before anything is uploaded. Any other answer
# (it exists, access denied, network error) stops the run, so an unreadable bucket never turns into an overwrite.
for f in "$MAIN" "$NESTED"; do
  if out="$(aws s3api head-object --bucket "$BUCKET" --key "$PREFIX/$f" 2>&1)"; then
    fail "s3://$BUCKET/$PREFIX/$f already exists and is never overwritten. Bump the template version, or have the platform owner replace it by hand."
  fi
  case "$out" in
    *"(404)"*|*"Not Found"*) ;;
    *) fail "could not confirm that s3://$BUCKET/$PREFIX/$f is absent: ${out:-no output}" ;;
  esac
done
for f in "$MAIN" "$NESTED"; do
  aws s3 cp --only-show-errors "$CFN/$f" "s3://$BUCKET/$PREFIX/$f" --content-type "application/x-yaml"
done
# Read back and compare.
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
for f in "$MAIN" "$NESTED"; do
  aws s3 cp --only-show-errors "s3://$BUCKET/$PREFIX/$f" "$TMP/$f"
  [[ "$(sha "$TMP/$f")" == "$(sha "$CFN/$f")" ]] || fail "$f read back from S3 differs from the local file"
done
echo
echo "Published and verified: s3://$BUCKET/$PREFIX/"

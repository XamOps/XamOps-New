# Publishing and rolling out an agent release

Servers install the XamPulse agent through the install document (`cloudformation/xampulse/ssm-snippets/install-linux.sh`),
which runs every 30 minutes. Two rules protect them:

1. **Signed.** A server installs a release only when its `SHA256SUMS` carries a valid signature from a key pinned in the
   install script (`RELEASE_KEYS`). The private key lives in AWS KMS and never leaves it. Someone who can write to the
   release bucket still cannot get a file installed. With no valid signature, nothing is installed, replaced or removed.
2. **Staged.** Each release has its own folder, `releases/<version>/`, and is never replaced. The backend tells each
   server which version to install (`desired-state?feature=version`), so a new release reaches a few servers first.

A server restarts its agent only when the agent or collector binary actually changed.

## One-time setup: the signing key

Run once, as an administrator, in the account that owns the release bucket (ap-south-1):

```bash
KEY_ID=$(aws kms create-key --region ap-south-1 --key-spec ECC_NIST_P256 --key-usage SIGN_VERIFY \
  --description "XamPulse agent release signing" --query KeyMetadata.KeyId --output text)
aws kms create-alias --region ap-south-1 --alias-name alias/xamops-xampulse-release --target-key-id "$KEY_ID"
aws kms get-public-key --region ap-south-1 --key-id alias/xamops-xampulse-release --query PublicKey --output text \
  | base64 -d | openssl pkey -pubin -inform DER -outform PEM
```

The last command prints the public key (public by design). Paste it between the quotes of `RELEASE_KEYS=''` in
`install-linux.sh`, run `scripts/xampulse/sync-snippets.sh`, and embed the script in the four templates (the
`SsmSnippetTest` and `XamPulseTemplateTest` checks fail until all copies match and a key is pinned).

Allow `kms:Sign` on this key only to the people or role that publish releases, and not to the roles that can write
to the template bucket: the protection comes from those being different.

## Publishing a release

Build the agent with its version (`go build -ldflags "-X main.version=1.7.0"`) and the collector, for amd64 and
arm64, into one folder with the Beyla archives. Then:

```bash
bash deploy/xampulse/release/publish-release.sh ~/Desktop/xampulse-release-1.7.0 1.7.0
```

The script writes `SHA256SUMS`, signs it with KMS, checks the signature against the pinned key, refuses a version
that already exists, uploads (the files first, `SHA256SUMS` last) and checks the public URL. Add `--also-latest` to
copy the release to `latest/` too, for servers whose stack still has the old install document or whose backend names
no release.

## Rolling it out

The backend settings (environment of xamops-service):

| Step | Settings | Who gets the new release |
|---|---|---|
| 1. Canary | `XAMPULSE_RELEASE_CANDIDATE_VERSION=1.7.0`, `XAMPULSE_RELEASE_CANARY_AWS_ACCOUNTS=605134457560`, `XAMPULSE_RELEASE_CANDIDATE_PERCENT=0` | our own servers |
| 2. Some customers | `XAMPULSE_RELEASE_CANDIDATE_PERCENT=10` | plus 10% of customer servers |
| 3. Everyone | `XAMPULSE_RELEASE_CANDIDATE_PERCENT=100` | everyone |
| Done | `XAMPULSE_RELEASE_STABLE_VERSION=1.7.0`, `XAMPULSE_RELEASE_CANDIDATE_VERSION=` | everyone, as the stable release |

Wait at least a day between steps and watch Setup, Fleet. Servers move within 30 minutes of a change. Which servers
are in the 10% is fixed for a release (a hash of the instance ID), and raising the percentage only adds servers.

**Roll back:** set `XAMPULSE_RELEASE_CANDIDATE_VERSION=` (blank). Every server goes back to the stable release on its
next run.

**Automatic halt:** every minute the backend compares the servers in the percentage cohort with the others. When the
share that stopped reporting (no heartbeat for 15 minutes) is 20 points higher on the new release, with at least 5
servers on it, the release is halted for good: the backend logs `XamPulse agent release ... HALTED` and its servers
go back to the stable release. Our canary accounts are not part of that comparison (one Auto Scaling group scaling in
would look like a failure), so watch step 1 yourself. A halted version stays halted; ship the fix as a new version.
To clear a halt that was wrong: `DELETE FROM xp_release_halt WHERE version = '1.7.0';`.

## Rotating the signing key

Create the new key, pin both keys in `RELEASE_KEYS` (the script accepts either), deploy the install document, publish
the next release with the new key (`XP_RELEASE_KEY=<new alias>`), and remove the old key from `RELEASE_KEYS` once no
server needs a release signed with it.

## Switching on signed releases (once)

The install document refuses unsigned releases, so the order matters:

1. Create the key and pin it (above).
2. Publish the current release signed, in its own folder and in latest/:
   `bash deploy/xampulse/release/publish-release.sh ~/Desktop/xampulse-release-1.6.0-tracing 1.6.0 --also-latest`
3. Deploy the backend and set `XAMPULSE_RELEASE_STABLE_VERSION=1.6.0`.
4. Only then update the stacks (the new install document). Agents do not restart: their binaries are unchanged.

A stack updated before step 2 makes its servers log "not signed by XamOps" and leaves their running agents alone
until the signed release is there.

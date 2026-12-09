#!/usr/bin/env bash
#
# XamOps Kubernetes onboarding — one command per cluster, safe to run repeatedly.
#
# Handles AKS, EKS and GKE from a single file, selected with --provider. Roughly 85% of the work
# is identical across clouds — the five Helm installs, the agent RBAC/ConfigMap/Deployment, and
# verification do not differ — so keeping one script is what stops them drifting. We already
# learned that lesson from having the same bug in three separate guide modals.
#
# This is the executable form of the in-app setup guides. Every command a guide asks a user to
# paste is reproduced here in the same order with the same flags. If you change one, change the
# other: .github/workflows/setup-guide-validation.yml validates both.
#
# It lives under xamops-service/src/main/resources so the backend can serve it, unauthenticated
# and with no secrets in it, from GET /api/v1/agent/install/{aks,eks,gke}.sh — see
# AgentInstallScriptController. Cloud Shell has no XamOps session, so a session-protected
# download would make `curl | bash` impossible; the server URL and API key arrive as flags that
# the setup guide fills in for the environment the user is signed in to.
#
# RE-RUNNING IS THE NORMAL CASE, NOT A SPECIAL ONE
#   `helm upgrade --install` installs when absent and upgrades when present. `kubectl apply`
#   creates or updates. So a cluster set up with an older version of a guide converges to the
#   current one by running this — there is no uninstall step to perform first.
#
#   The things that genuinely do not self-heal are handled explicitly in repair_legacy().
#
# WHAT IT WILL NOT DO
#   It creates and updates its own objects only. It never deletes a namespace, never touches a
#   workload it did not install, and in `default` it addresses exactly three objects by name.
#   On EKS it never modifies IAM unless --setup-ebs-csi is passed, or XamOps issued the connect
#   token with "create the read-only IAM role" ticked (then one CloudFormation stack, below).
#   On GKE it never touches IAM at all — the Persistent Disk CSI driver is already there.
#
# CONNECT TOKENS (EKS)
#   The CloudK8s Connect drawer renders
#     curl … /eks.sh | bash -s -- --phase read-only --cluster C --region R --connect-token xct_… [--create-iam]
#   The token is short-lived and single-use. After the cluster checks pass it is exchanged at
#   POST /api/v1/agent/connect/exchange for this cluster's data-agent key, so no long-lived key is
#   ever pasted. With the read role, the stack comes from the served eks-cluster-roles.yml, checked
#   against the SHA-256 the exchange returned, with parameters XamOps derived from the token.
#
# Usage:
#   ./install-k8s.sh --provider aks --cluster NAME --resource-group RG
#   ./install-k8s.sh --provider eks --cluster NAME --region REGION
#   ./install-k8s.sh --provider eks --all --region REGION
#   ./install-k8s.sh --provider gke --cluster NAME --location LOC --project PROJECT_ID
#
set -uo pipefail

# ─── Versions ─────────────────────────────────────────────────────────────────────────────
# Bump STACK_VERSION on any change to what gets installed. It is stamped onto every namespace
# this script creates, so `kubectl get ns xamops-system -o jsonpath='{.metadata.labels}'`
# answers "which version of the setup is this cluster on?" without asking the customer.
STACK_VERSION="1.1.0"

AGENT_IMAGE="docker.io/xamops/agent:v2.1.0"

# The automation (consolidation) agent image. Pinned alongside AGENT_IMAGE and substituted from
# xamops.k8s.onboarding.automation-image when the script is served; the phase-2 flow deploys this
# image INERT (DRY_RUN=true, ENABLE_CONSOLIDATION=false) so onboarding never mutates a live cluster.
AUTOMATION_IMAGE="${AUTOMATION_IMAGE:-__AUTOMATION_IMAGE__}"
DEFAULT_AUTOMATION_IMAGE="docker.io/xamops/automation:v2.1.0"

# The automation RBAC and NetworkPolicy manifests are substituted here when the script is served,
# from the single source of truth in xamops-autoscaler/manifests/xamops-autoscaler-complete.yaml
# (see AgentInstallScriptController + setup-guide-validation.yml, which assert the served copies
# match that manifest). A quoted heredoc is used so the manifest body — which contains YAML
# punctuation and apostrophes in comments — is captured verbatim with no shell interpretation. The
# literal marker line is what a standalone (unsubstituted) run sees; the phase-2 flow refuses to
# install automation when it is still present, exactly as the server URL / API key placeholders are
# refused in preflight.
AUTOMATION_RBAC_MANIFEST="$(cat <<'XAMOPS_AUTOMATION_RBAC_EOF'
__AUTOMATION_RBAC__
XAMOPS_AUTOMATION_RBAC_EOF
)"
AUTOMATION_NETPOL_MANIFEST="$(cat <<'XAMOPS_AUTOMATION_NETPOL_EOF'
__AUTOMATION_NETPOL__
XAMOPS_AUTOMATION_NETPOL_EOF
)"

# Substituted when the script is served from the backend, so a customer never copies a URL or
# key by hand. Overridable by flag for standalone use.
XAMOPS_SERVER_URL="${XAMOPS_SERVER_URL:-__XAMOPS_SERVER_URL__}"
XAMOPS_API_KEY="${XAMOPS_API_KEY:-__XAMOPS_API_KEY__}"

DEFAULT_SERVER_URL="https://live.xamops.com"
# SEC-6: no committed default key. The key comes from --api-key, the XAMOPS_API_KEY env var, or
# the backend-substituted __XAMOPS_API_KEY__ placeholder; without one the install fails closed.
DEFAULT_API_KEY=""

# Which cloud. Baked in per endpoint when served by the backend, so the customer-facing command
# does not need --provider; overridable for standalone use.
PROVIDER="${PROVIDER:-__PROVIDER__}"

# Prometheus storage. Left empty and resolved per provider: AKS already has managed-csi and GKE
# standard-rwo, EKS has to be given (or install) a CSI-backed default.
STORAGE_CLASS=""
AKS_STORAGE_CLASS="managed-csi"
EKS_STORAGE_CLASS="gp3"
GKE_STORAGE_CLASS="standard-rwo"

HELM_TIMEOUT="10m"

# ─── Arguments ────────────────────────────────────────────────────────────────────────────
CLUSTER_NAME=""
RESOURCE_GROUP=""
SUBSCRIPTION_ID=""
REGION=""
# GKE: the project, and the zone or region the cluster lives in. GKE clusters are addressed by
# location rather than region because a cluster may be zonal (us-central1-a) or regional
# (us-central1), and the two need different gcloud flags.
PROJECT_ID=""
LOCATION=""
# Set per cluster in detect_autopilot: Autopilot forbids the privileged workloads that Falco and
# node-exporter need, so those two are skipped rather than left permanently rejected by admission.
AUTOPILOT=false
# Resolved in preflight: subscription id for AKS, 12-digit account number for EKS, project id
# for GKE.
CLOUD_ACCOUNT_ID=""
ALL_CLUSTERS=false
DRY_RUN=false
ASSUME_YES=false
SKIP_VERIFY=false
# Opting in to an account-level IAM change. Deliberately NOT implied by --yes: consenting to
# unattended execution is not consenting to editing your IAM.
SETUP_EBS_CSI=false

# ─── Phase 2 (automation / connect-token) ───────────────────────────────────────────────────
# Phase 2 is a separate, opt-in flow: a one-time connect token (issued by XamOps "Enable
# automation") is exchanged for a cluster-scoped automation key, the per-cluster IAM roles are
# deployed from the served CloudFormation template, and the automation agent is installed INERT
# (DRY_RUN=true, ENABLE_CONSOLIDATION=false). It NEVER restarts or touches the phase-1 data agent.
CONNECT_TOKEN=""
# read-only | automation. With a token it picks the flow; without one only read-only is valid.
PHASE=""
# --create-iam / --no-iam as typed. XamOps decides from the token whether the read role is made;
# the flag only moves the identity check ahead of the exchange so a failure leaves the token unused.
CREATE_IAM=""
ROTATE_KEY=false
# data | automation, from --rotate-key KIND. A bare --rotate-key (older commands) means automation.
ROTATE_KIND=""
UNINSTALL_AUTOMATION=false
# Set when --api-key is typed, so it can be refused alongside a token (an XAMOPS_API_KEY in the
# environment is simply ignored when a token is used).
API_KEY_FLAG=false
# Read-only connect: what the cluster can use for pod AWS credentials (PodIdentity, IRSA, NONE),
# and for IRSA the OIDC provider the read role's trust policy names.
DETECTED_IDENTITY_MODE="NONE"
OIDC_PROVIDER_ARN=""
OIDC_ISSUER_HOST_PATH=""
IAM_REQUIRED=false
# --phase read-only with neither a token nor --api-key: the Disable automation command. It only
# removes the automation agent and its write role.
DISABLE_MODE=false
# Resolved from the exchange response. PodIdentity on EKS unless the exchange says IRSA. Folded
# into the data agent's config-revision so a mode change rolls the pod.
IDENTITY_MODE=""
# Turned on when the automation path is active, so the data agent also collects the read-only
# nodegroup scaling facts the preflight/NodeGroups panel need. Folded into config-revision too.
COLLECTOR_CLOUD_NODEGROUPS="false"

usage() {
  cat <<'USAGE'
XamOps Kubernetes onboarding (AKS / EKS / GKE)

  --provider aks|eks|gke    Which cloud (baked in when served from the XamOps guide)
  --cluster NAME            Cluster name
  --all                     Onboard every healthy cluster in the subscription (AKS), region (EKS)
                            or project (GKE)

  AKS only:
  --resource-group RG       Resource group containing the cluster
  --subscription ID         Azure subscription id (default: current az subscription)

  EKS only:
  --region REGION           AWS region (required)
  --setup-ebs-csi           Install the EBS CSI driver, which ATTACHES AN IAM POLICY to the node
                            group role. Off by default; without it the installer stops and prints
                            the commands for you to run instead.

  GKE only:
  --project PROJECT_ID      GCP project id (default: current gcloud project)
  --location LOC            Cluster zone (us-central1-a) or region (us-central1). Resolved from
                            the cluster name when omitted.

  Connect tokens (EKS only; the command is rendered by XamOps CloudK8s):
  --connect-token TOKEN     One-time token from XamOps. Exchanged for the agent key, so --api-key
                            is not used with it. One cluster per token (no --all).
  --phase read-only|automation
                            read-only (default): install the data agent stack, as without a token.
                            automation: install the automation agent INERT (DRY_RUN, consolidation
                            off) and its IAM roles. Never restarts the data agent.
  --create-iam / --no-iam   read-only: whether you ticked "create the read-only IAM role". XamOps
                            decides from the token; --create-iam checks the cluster can use the role
                            (EKS Pod Identity agent or an IAM OIDC provider) before the token is used.
  --rotate-key data|automation
                            Replace that agent's key with the one the rotate token issues.
  --uninstall               With an automation token: remove the automation agent and its write role.

  Disable automation (EKS; the command XamOps shows after you disable it):
  --phase read-only         With no --connect-token and no --api-key: remove the automation agent
                            and its write role. The data agent and the read role stay. Removes only.

  --server-url URL          XamOps backend base URL (default: the server this script came from)
  --api-key KEY             XamOps agent API key (installs without a connect token)
  --storage-class NAME      StorageClass for the Prometheus PVC
  --timeout DURATION        Helm timeout per release (default: 10m)
  --dry-run                 Print every command without changing anything
  --skip-verify             Skip the post-install verification pass
  --yes                     Do not prompt for confirmation
  -h, --help                This message

Examples
  ./install-k8s.sh --provider aks --cluster my-aks --resource-group my-rg
  ./install-k8s.sh --provider eks --cluster my-eks --region ap-south-1
  ./install-k8s.sh --provider eks --all --region ap-south-1 --dry-run
  ./install-k8s.sh --provider gke --cluster my-gke --location us-central1-a
  ./install-k8s.sh --provider gke --all --project my-project-123456
USAGE
}

while [ $# -gt 0 ]; do
  case "$1" in
    --provider)       PROVIDER="${2:-}"; shift 2 ;;
    --cluster)        CLUSTER_NAME="${2:-}"; shift 2 ;;
    --resource-group) RESOURCE_GROUP="${2:-}"; shift 2 ;;
    --subscription)   SUBSCRIPTION_ID="${2:-}"; shift 2 ;;
    --region)         REGION="${2:-}"; shift 2 ;;
    --setup-ebs-csi)  SETUP_EBS_CSI=true; shift ;;
    --connect-token)  CONNECT_TOKEN="${2:-}"; shift 2 ;;
    --phase)          PHASE="${2:-}"; shift 2 ;;
    --create-iam)     CREATE_IAM=true; shift ;;
    --no-iam)         CREATE_IAM=false; shift ;;
    --rotate-key)
      ROTATE_KEY=true
      # The kind is optional so the bare flag from older commands keeps working.
      case "${2:-}" in
        data|automation) ROTATE_KIND="$2"; shift 2 ;;
        *)               shift ;;
      esac ;;
    --uninstall)      UNINSTALL_AUTOMATION=true; shift ;;
    --project)        PROJECT_ID="${2:-}"; shift 2 ;;
    --location)       LOCATION="${2:-}"; shift 2 ;;
    --server-url)     XAMOPS_SERVER_URL="${2:-}"; shift 2 ;;
    --api-key)        XAMOPS_API_KEY="${2:-}"; API_KEY_FLAG=true; shift 2 ;;
    --storage-class)  STORAGE_CLASS="${2:-}"; shift 2 ;;
    --timeout)        HELM_TIMEOUT="${2:-}"; shift 2 ;;
    --all)            ALL_CLUSTERS=true; shift ;;
    --dry-run)        DRY_RUN=true; shift ;;
    --skip-verify)    SKIP_VERIFY=true; shift ;;
    --yes|-y)         ASSUME_YES=true; shift ;;
    -h|--help)        usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 2 ;;
  esac
done

# ─── Output ───────────────────────────────────────────────────────────────────────────────
if [ -t 1 ]; then
  C_RESET=$'\033[0m'; C_BOLD=$'\033[1m'; C_DIM=$'\033[2m'
  C_RED=$'\033[31m'; C_GREEN=$'\033[32m'; C_YELLOW=$'\033[33m'; C_BLUE=$'\033[34m'
else
  C_RESET=""; C_BOLD=""; C_DIM=""; C_RED=""; C_GREEN=""; C_YELLOW=""; C_BLUE=""
fi

# Warnings and failures accumulate in files rather than arrays because each cluster is
# onboarded in a subshell — see onboard_cluster — so a fatal error on one cluster cannot take
# the rest of the run down with it. Array appends made in a subshell would be discarded.
NOTES_DIR="$(mktemp -d)"
WARN_FILE="$NOTES_DIR/warnings"
FAIL_FILE="$NOTES_DIR/failures"
: > "$WARN_FILE"; : > "$FAIL_FILE"
cleanup_notes() { rm -rf "$NOTES_DIR"; }
trap cleanup_notes EXIT

CURRENT_CLUSTER=""
note_prefix() { [ -n "$CURRENT_CLUSTER" ] && printf '[%s] ' "$CURRENT_CLUSTER"; }

step()  { printf '\n%s▶ %s%s\n' "$C_BOLD$C_BLUE" "$*" "$C_RESET"; }
info()  { printf '   %s\n' "$*"; }
dim()   { printf '   %s%s%s\n' "$C_DIM" "$*" "$C_RESET"; }
ok()    { printf '   %s✔%s %s\n' "$C_GREEN" "$C_RESET" "$*"; }
warn()  { printf '   %s!%s %s\n' "$C_YELLOW" "$C_RESET" "$*"; printf '%s%s\n' "$(note_prefix)" "$*" >> "$WARN_FILE"; }
fail()  { printf '   %s✘%s %s\n' "$C_RED" "$C_RESET" "$*"; printf '%s%s\n' "$(note_prefix)" "$*" >> "$FAIL_FILE"; }
die()   { printf '\n%s✘ %s%s\n\n' "$C_RED$C_BOLD" "$*" "$C_RESET" >&2; printf '%s%s\n' "$(note_prefix)" "$*" >> "$FAIL_FILE"; exit 1; }

# Connect-token failures carry a machine-readable exit code so the XamOps UI can map a Cloud Shell
# run to a specific remediation (die itself keeps exiting 1 for every --api-key path). Codes:
#   2 flag conflict, or token/exchange refused   3 IAM template or deploy failed
#   4 the cluster can't give the agent AWS credentials (identity)
die_code() {
  local code="$1"; shift
  printf '\n%s✘ %s%s\n\n' "$C_RED$C_BOLD" "$*" "$C_RESET" >&2
  printf '%s%s\n' "$(note_prefix)" "$*" >> "$FAIL_FILE"
  exit "$code"
}

# Flag combinations, checked before anything touches a cloud or a cluster. A rotate token names
# its key, so the phase follows from it when --phase is absent.
validate_flags() {
  case "$PHASE" in
    ""|read-only|automation) : ;;
    *) die_code 2 "Unknown --phase '$PHASE' (expected read-only or automation)" ;;
  esac

  if [ -z "$CONNECT_TOKEN" ]; then
    [ "$PHASE" = automation ] && die_code 2 "--phase automation needs the --connect-token from XamOps \"Enable automation\""
    [ "$ROTATE_KEY" = true ] && die_code 2 "--rotate-key needs the --connect-token from XamOps"
    if [ "$PHASE" = read-only ] && [ "$API_KEY_FLAG" != true ] && [ "$UNINSTALL_AUTOMATION" != true ]; then
      [ "$ALL_CLUSTERS" = true ] && die_code 2 "Disable automation runs per cluster; use --cluster instead of --all"
      DISABLE_MODE=true
    fi
    return 0
  fi

  [ "$API_KEY_FLAG" = true ] && die_code 2 "--connect-token and --api-key can't be used together: the token is exchanged for the agent key"
  [ "$ALL_CLUSTERS" = true ] && die_code 2 "Connect tokens are per cluster. Run Connect in XamOps for each cluster instead of using --all"

  if [ -z "$PHASE" ]; then
    case "$ROTATE_KIND" in
      data)       PHASE="read-only" ;;
      automation) PHASE="automation" ;;
      *)
        # Before --phase existed, a token always meant the automation flow, and so did a bare
        # --rotate-key or --uninstall with one.
        if [ "$ROTATE_KEY" = true ] || [ "$UNINSTALL_AUTOMATION" = true ]; then
          PHASE="automation"
        else
          PHASE="read-only"
        fi ;;
    esac
  fi
  if [ "$ROTATE_KEY" = true ] && [ -z "$ROTATE_KIND" ]; then
    if [ "$PHASE" = read-only ]; then ROTATE_KIND="data"; else ROTATE_KIND="automation"; fi
  fi
  case "$PHASE:$ROTATE_KIND" in
    read-only:automation|automation:data)
      die_code 2 "--rotate-key $ROTATE_KIND doesn't go with --phase $PHASE" ;;
  esac
  if [ "$UNINSTALL_AUTOMATION" = true ] && [ "$PHASE" = read-only ]; then
    die_code 2 "--uninstall with a connect token removes automation; it doesn't go with --phase read-only"
  fi
  return 0
}

# Runs a command, or prints it under --dry-run. Never used for anything reading stdin.
#
# Output is captured rather than discarded so a failure can show the tail of what went wrong.
# Do NOT add `>/dev/null` at call sites: that redirects this function, which silences the
# dry-run echo and makes --dry-run print nothing at all.
RUN_LOG="$NOTES_DIR/last-command.log"
run() {
  if [ "$DRY_RUN" = true ]; then
    # %q so the printed line is safe to copy into a shell. Matters for arguments like
    # 'tolerations[0].operator=Exists', which zsh glob-expands and rejects when unquoted.
    printf '   %s$' "$C_DIM"
    printf ' %q' "$@"
    printf '%s\n' "$C_RESET"
    return 0
  fi
  : > "$RUN_LOG"
  "$@" >"$RUN_LOG" 2>&1
}

# Last few lines of the most recent run(), for diagnosing a failure in place.
run_tail() {
  [ -s "$RUN_LOG" ] || return 0
  printf '   %slast output:%s\n' "$C_DIM" "$C_RESET"
  tail -n 6 "$RUN_LOG" | sed 's/^/       /'
}

# kubectl apply with a manifest on stdin. Separate from run() because the manifest has to be
# visible under --dry-run to be reviewable, which is the whole point of the flag.
apply_manifest() {
  local label="$1"; shift
  local manifest
  manifest="$(cat)"
  if [ "$DRY_RUN" = true ]; then
    printf '   %s$ kubectl apply -f -   # %s%s\n' "$C_DIM" "$label" "$C_RESET"
    printf '%s\n' "$manifest" | sed 's/^/       /'
    return 0
  fi
  # Output is captured, not discarded, and the status is returned so callers can react. An
  # earlier version sent this to /dev/null and no caller checked, which meant a rejected
  # manifest still printed a tick — a tick has to mean the thing happened.
  : > "$RUN_LOG"
  if printf '%s\n' "$manifest" | kubectl apply -f - >"$RUN_LOG" 2>&1; then
    return 0
  fi
  return 1
}

have() { command -v "$1" >/dev/null 2>&1; }

# ─── helm ─────────────────────────────────────────────────────────────────────────────────
# 3.12+ because the guide's escaped-comma --set form depends on modern parsing.
HELM_MIN_MAJOR=3
HELM_MIN_MINOR=12
# Under $HOME so no sudo is needed and Cloud Shell's persistent home keeps it between
# sessions. /usr/local/bin would need sudo and is wiped when a Cloud Shell session recycles.
HELM_INSTALL_TO="$HOME/.xamops/bin"

helm_version() { helm version --short 2>/dev/null | sed 's/^v//' | cut -d+ -f1; }

helm_is_current() {
  local hv major minor
  hv="$(helm_version)"
  [ -n "$hv" ] || return 1
  major="${hv%%.*}"; minor="$(printf '%s' "$hv" | cut -d. -f2)"
  [ "${major:-0}" -gt "$HELM_MIN_MAJOR" ] && return 0
  [ "${major:-0}" -eq "$HELM_MIN_MAJOR" ] && [ "${minor:-0}" -ge "$HELM_MIN_MINOR" ]
}

# Installs helm instead of failing preflight. Neither AWS CloudShell nor Azure Cloud Shell
# ships helm, so "Missing required tool(s): helm" stopped every customer on their first run —
# a guaranteed dead end for a step the script can simply do itself.
ensure_helm() {
  if helm_is_current; then
    ok "helm $(helm_version)"
    return 0
  fi

  local found; found="$(helm_version)"
  if [ -n "$found" ]; then
    info "helm $found is older than ${HELM_MIN_MAJOR}.${HELM_MIN_MINOR} — installing a current build"
  else
    info "helm not found — installing"
  fi

  if [ "$DRY_RUN" = true ]; then
    info "would install helm into $HELM_INSTALL_TO"
    return 0
  fi

  have curl || die "helm is missing and curl is unavailable to install it. Install helm ${HELM_MIN_MAJOR}.${HELM_MIN_MINOR}+ manually: https://helm.sh/docs/intro/install/"

  local getter; getter="$(mktemp)"
  if ! curl -fsSL https://raw.githubusercontent.com/helm/helm/main/scripts/get-helm-3 -o "$getter" 2>"$RUN_LOG"; then
    rm -f "$getter"; run_tail
    die "Could not download the helm installer. Install helm ${HELM_MIN_MAJOR}.${HELM_MIN_MINOR}+ manually: https://helm.sh/docs/intro/install/"
  fi

  mkdir -p "$HELM_INSTALL_TO"

  # PATH has to include the target directory BEFORE get-helm-3 runs. The installer verifies
  # its own work by invoking `helm` from PATH, so installing into a directory that is not on
  # PATH makes it place the binary correctly and then exit non-zero with
  # "helm not found. Is <dir> on your $PATH?". Only this shell is affected; the binary itself
  # outlives it under $HOME.
  case ":$PATH:" in
    *":$HELM_INSTALL_TO:"*) ;;
    *) PATH="$HELM_INSTALL_TO:$PATH"; export PATH ;;
  esac

  # Judged by outcome, not by exit status: get-helm-3 also exits non-zero for conditions that
  # are not failures here (notably "already latest" when a prior run installed it).
  HELM_INSTALL_DIR="$HELM_INSTALL_TO" USE_SUDO=false bash "$getter" >"$RUN_LOG" 2>&1 || true
  rm -f "$getter"
  hash -r 2>/dev/null || true

  if ! helm_is_current; then
    run_tail
    die "helm install failed. Install helm ${HELM_MIN_MAJOR}.${HELM_MIN_MINOR}+ manually: https://helm.sh/docs/intro/install/"
  fi
  ok "helm $(helm_version) — installed into $HELM_INSTALL_TO"
  info "add to your PATH to reuse it later: export PATH=\"$HELM_INSTALL_TO:\$PATH\""
}

# ─── Preflight ────────────────────────────────────────────────────────────────────────────
# The context the user was on before we started, so it can be handed back at the end.
ORIGINAL_CONTEXT=""

preflight() {
  step "Preflight"
  ORIGINAL_CONTEXT="$(kubectl config current-context 2>/dev/null || true)"

  # Resolve the provider before anything else — every later check depends on it.
  case "$PROVIDER" in
    __PROVIDER__|"") PROVIDER="aks"
      warn "No --provider given; defaulting to aks" ;;
    aks|eks|gke) : ;;
    *) die "Unknown --provider '$PROVIDER' (expected aks, eks or gke)" ;;
  esac
  ok "provider $PROVIDER"

  local cloud_cli="az"
  case "$PROVIDER" in
    eks) cloud_cli="aws" ;;
    gke) cloud_cli="gcloud" ;;
  esac

  # helm is deliberately not in this list — ensure_helm installs it rather than failing.
  local missing=()
  for t in "$cloud_cli" kubectl; do have "$t" || missing+=("$t"); done
  [ ${#missing[@]} -eq 0 ] || die "Missing required tool(s): ${missing[*]}"

  # The automation flow and Disable automation run no Helm, so they don't install it.
  if [ "$DISABLE_MODE" = true ] || { [ -n "$CONNECT_TOKEN" ] && [ "$PHASE" = automation ]; }; then
    dim "helm not needed for this step"
  else
    ensure_helm
  fi

  have jq || warn "jq not found — Kubescape result verification will be approximate"

  if [ "$PROVIDER" = "aks" ]; then
    az account show >/dev/null 2>&1 || die "Not signed in to Azure. Run: az login"

    if [ -n "$SUBSCRIPTION_ID" ]; then
      run az account set --subscription "$SUBSCRIPTION_ID" \
        || die "Cannot select subscription $SUBSCRIPTION_ID"
    else
      SUBSCRIPTION_ID="$(az account show --query id -o tsv 2>/dev/null)"
    fi
    # For Azure the subscription id is what identifies the account to XamOps.
    CLOUD_ACCOUNT_ID="$SUBSCRIPTION_ID"
    ok "subscription $SUBSCRIPTION_ID"
    STORAGE_CLASS="${STORAGE_CLASS:-$AKS_STORAGE_CLASS}"

  elif [ "$PROVIDER" = "gke" ]; then
    gcloud auth list --filter=status:ACTIVE --format="value(account)" 2>/dev/null | grep -q . \
      || die "Not signed in to Google Cloud. Run: gcloud auth login"

    if [ -z "$PROJECT_ID" ]; then
      # Prints "(unset)" rather than failing when no project is configured, so both forms of
      # "no project" have to be treated as empty.
      PROJECT_ID="$(gcloud config get-value project 2>/dev/null | tr -d '\r')"
      case "$PROJECT_ID" in
        "(unset)") PROJECT_ID="" ;;
      esac
      [ -n "$PROJECT_ID" ] && info "using project from gcloud config: $PROJECT_ID"
    fi
    [ -n "$PROJECT_ID" ] \
      || die "--project is required for GKE (or run: gcloud config set project PROJECT_ID)"

    # The project id keys the cluster in XamOps, exactly as the 12-digit account number does for
    # EKS and the subscription id for AKS. It must match the project the GCP account was
    # onboarded with, or the agent's pushes have no account to attach to.
    CLOUD_ACCOUNT_ID="$PROJECT_ID"
    ok "project $PROJECT_ID"

    # --region is accepted as a synonym for --location so a command copied from the EKS shape
    # still does the right thing rather than silently ignoring the value.
    [ -z "$LOCATION" ] && LOCATION="$REGION"
    STORAGE_CLASS="${STORAGE_CLASS:-$GKE_STORAGE_CLASS}"

  else
    aws sts get-caller-identity >/dev/null 2>&1 \
      || die "Not authenticated to AWS. Configure credentials (aws configure / SSO / instance role)."

    # The 12-digit account number, not any XamOps-internal id — it keys the cluster in
    # agent_data_cache and has to match what the dashboard looks up.
    CLOUD_ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text 2>/dev/null)"
    [ -n "$CLOUD_ACCOUNT_ID" ] || die "Could not determine the AWS account id"
    ok "aws account $CLOUD_ACCOUNT_ID"

    # AWS is regional, so unlike a subscription there is no account-wide default to fall back on.
    if [ -z "$REGION" ]; then
      REGION="$(aws configure get region 2>/dev/null || true)"
      [ -n "$REGION" ] && info "using region from aws config: $REGION"
    fi
    [ -n "$REGION" ] || die "--region is required for EKS (no default found in your aws config)"
    ok "region $REGION"
    STORAGE_CLASS="${STORAGE_CLASS:-$EKS_STORAGE_CLASS}"
  fi

  # Resolve backend config. Placeholders mean the script was not served by the backend.
  case "$XAMOPS_SERVER_URL" in
    __XAMOPS_SERVER_URL__|"")
      XAMOPS_SERVER_URL="$DEFAULT_SERVER_URL"
      warn "No --server-url given; defaulting to $XAMOPS_SERVER_URL" ;;
  esac
  # SEC-6: no shared default is baked into this script. Require an account- or cluster-scoped key
  # from XamOps, passed with --api-key (or XAMOPS_API_KEY, or the served __XAMOPS_API_KEY__
  # substitution). Fail closed when none is supplied.
  case "$XAMOPS_API_KEY" in
    __XAMOPS_API_KEY__|"")
      XAMOPS_API_KEY="$DEFAULT_API_KEY" ;;
  esac
  if [ -n "$CONNECT_TOKEN" ]; then
    # The key comes from the exchange. curl and jq are needed to do it and read the answer.
    [ "$PROVIDER" = "eks" ] || die_code 2 "Connect tokens are for EKS clusters (this is --provider $PROVIDER)"
    have curl || die_code 2 "curl is required with --connect-token but is not installed"
    have jq   || die_code 2 "jq is required with --connect-token but is not installed"
    XAMOPS_API_KEY=""
    # The 12-character prefix is what XamOps shows in the token list, so it is safe to print.
    ok "connect token ${CONNECT_TOKEN:0:12}… ($PHASE; exchanged for the agent key after the cluster checks)"
  elif [ "$DISABLE_MODE" = true ]; then
    [ "$PROVIDER" = "eks" ] || die_code 2 "Disable automation is for EKS clusters (this is --provider $PROVIDER)"
    ok "disable automation: removes the automation agent and its write role only (no key needed)"
  else
    [ -z "$XAMOPS_API_KEY" ] && die "No agent key. Paste the account- or cluster-scoped key from XamOps and re-run with --api-key <key> (or set XAMOPS_API_KEY). The shared default key has been removed."
  fi
  XAMOPS_SERVER_URL="${XAMOPS_SERVER_URL%/}"

  # A loopback or private server URL cannot be reached from inside a cluster. Worse, the agent
  # serves its own health endpoint on 8080, so localhost:8080 makes it POST to itself and log a
  # misleading HTTP 404 rather than a connection error.
  case "$XAMOPS_SERVER_URL" in
    *localhost*|*127.0.0.1*|*://10.*|*://192.168.*|*://172.1[6-9].*|*://172.2[0-9].*|*://172.3[01].*)
      warn "$XAMOPS_SERVER_URL is not reachable from inside a cluster — expose it with a tunnel and pass --server-url" ;;
  esac
  ok "backend $XAMOPS_SERVER_URL"
}

# ─── Cluster connection ───────────────────────────────────────────────────────────────────
# Which gcloud flag addresses $LOCATION.
#
# A GCP zone is its region plus a letter suffix — us-central1-a versus us-central1 — so it has
# exactly one more dash-separated part. gcloud needs to be told which of the two it was given.
# Recent releases accept --location for either, but that flag is new enough that a customer's
# local gcloud may not have it, and counting the parts works on every version.
gke_location_flag() {
  case "$(printf '%s' "$LOCATION" | tr -cd '-' | wc -c | tr -d ' ')" in
    2) printf '%s' "--zone" ;;
    *) printf '%s' "--region" ;;
  esac
}

# GKE Autopilot manages the nodes itself and rejects privileged pods, hostPath volumes and
# hostNetwork at admission. Falco and Prometheus's node-exporter need all three, so they are
# skipped there rather than installed into a permanent rejection loop.
detect_autopilot() {
  AUTOPILOT=false
  [ "$PROVIDER" = "gke" ] || return 0
  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: assuming a Standard cluster (Autopilot would skip Falco and node-exporter)"
    return 0
  fi

  local mode
  mode="$(gcloud container clusters describe "$CLUSTER_NAME" "$(gke_location_flag)" "$LOCATION" \
          --project "$PROJECT_ID" --format='value(autopilot.enabled)' 2>/dev/null | tr -d '\r')"
  case "$mode" in
    True|true)
      AUTOPILOT=true
      warn "Autopilot cluster — Falco and node-exporter will be skipped (both need privileged host access)"
      dim "everything else installs normally; node metrics come from kube-state-metrics and cadvisor"
      ;;
    *) ok "Standard cluster" ;;
  esac
}

# Guide Step 1.1.
connect_cluster() {
  local cluster="$1" rg="$2"
  step "Connecting to $cluster ($rg)"

  if [ "$PROVIDER" = "aks" ]; then
    run az aks get-credentials --resource-group "$rg" --name "$cluster" --overwrite-existing \
      || die "Could not fetch credentials for $cluster in $rg"
  elif [ "$PROVIDER" = "gke" ]; then
    run gcloud container clusters get-credentials "$cluster" \
      "$(gke_location_flag)" "$LOCATION" --project "$PROJECT_ID" \
      || die "Could not fetch credentials for $cluster in $LOCATION (project $PROJECT_ID)"
  else
    # --alias is load-bearing: without it the context is named after the cluster ARN, and the
    # assertion below (which is what stops us onboarding the wrong cluster) could never match.
    run aws eks update-kubeconfig --region "$REGION" --name "$cluster" --alias "$cluster" \
      || die "Could not fetch credentials for $cluster in $REGION"
  fi

  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: skipping context assertion and node check"
    return 0
  fi

  # get-credentials names the context after the cluster. Asserting it prevents the failure mode
  # where a stale current-context silently sends the whole install at the wrong cluster.
  #
  # gcloud is the exception: it has no --alias, and names the context
  # gke_PROJECT_LOCATION_CLUSTER. That name is deterministic, so it is asserted as-is rather
  # than renaming a context in the user's kubeconfig.
  local ctx expected="$cluster"
  [ "$PROVIDER" = "gke" ] && expected="gke_${PROJECT_ID}_${LOCATION}_${cluster}"
  ctx="$(kubectl config current-context 2>/dev/null)"
  [ "$ctx" = "$expected" ] || die "kubectl context is '$ctx', expected '$expected'"

  kubectl get nodes >/dev/null 2>&1 || die "Cannot reach the API server for $cluster"

  local nodes k8s
  nodes="$(kubectl get nodes --no-headers 2>/dev/null | wc -l | tr -d ' ')"
  k8s="$(kubectl version -o json 2>/dev/null | jq -r '.serverVersion.gitVersion' 2>/dev/null)"
  ok "context $ctx — $nodes node(s)${k8s:+, Kubernetes $k8s}"

  kubectl auth can-i create clusterrole >/dev/null 2>&1 \
    || warn "You may lack cluster-admin; ClusterRole creation could fail"

}

# ─── Storage ──────────────────────────────────────────────────────────────────────────────
# A Pending PVC keeps Prometheus from ever starting, and the cause is not obvious from the pod
# status, so this is verified rather than assumed. It is also the single most common EKS
# onboarding failure, because unlike AKS there is no CSI StorageClass out of the box.
ensure_storage_class() {
  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: skipping storage class check (would use $STORAGE_CLASS)"
    return 0
  fi

  if kubectl get storageclass "$STORAGE_CLASS" >/dev/null 2>&1; then
    ok "storageClass $STORAGE_CLASS"
    return 0
  fi

  # Any existing CSI-backed default is preferable to installing anything.
  local fallback
  fallback="$(kubectl get storageclass -o jsonpath='{range .items[?(@.metadata.annotations.storageclass\.kubernetes\.io/is-default-class=="true")]}{.metadata.name}{end}' 2>/dev/null)"
  if [ -n "$fallback" ]; then
    warn "StorageClass '$STORAGE_CLASS' not found; using cluster default '$fallback'"
    STORAGE_CLASS="$fallback"
    return 0
  fi

  # AKS ships managed-csi and GKE ships standard-rwo, so reaching here on either means the
  # cluster's storage has been changed in a way this script should not guess at.
  if [ "$PROVIDER" != "eks" ]; then
    die "StorageClass '$STORAGE_CLASS' not found and no default StorageClass exists"
  fi

  # EKS with no usable StorageClass. Fixing this means attaching an IAM policy to the node group
  # role, which is an account-level change. A script downloaded over curl must not do that
  # silently, so the default is to stop and hand the commands over.
  if [ "$SETUP_EBS_CSI" != true ]; then
    fail "no CSI StorageClass on this cluster, so Prometheus's volume can never bind"
    printf '\n   %sThis needs the EBS CSI driver, which requires an IAM change.%s\n' "$C_BOLD" "$C_RESET"
    printf '   Either re-run with %s--setup-ebs-csi%s, or run these yourself:\n\n' "$C_BOLD" "$C_RESET"
    local role
    role="$(eks_nodegroup_role "$CLUSTER_NAME")"
    cat <<EOF
     aws iam attach-role-policy \\
       --role-name ${role:-<NODEGROUP_ROLE_NAME>} \\
       --policy-arn arn:aws:iam::aws:policy/service-role/AmazonEBSCSIDriverPolicy

     aws eks create-addon --region $REGION --cluster-name $CLUSTER_NAME \\
       --addon-name aws-ebs-csi-driver --resolve-conflicts OVERWRITE

     aws eks wait addon-active --region $REGION --cluster-name $CLUSTER_NAME \\
       --addon-name aws-ebs-csi-driver

EOF
    printf '   More restrictive alternative: create a dedicated role and use IRSA on the\n'
    printf '   ebs-csi-controller-sa ServiceAccount instead of the node role.\n'
    return 1
  fi

  setup_ebs_csi || return 1
  ok "storageClass $STORAGE_CLASS"
}

# Best-effort discovery of the node group's IAM role name, so the user does not have to find it.
eks_nodegroup_role() {
  local cluster="$1" ng arn
  ng="$(aws eks list-nodegroups --region "$REGION" --cluster-name "$cluster" \
        --query 'nodegroups[0]' --output text 2>/dev/null)"
  [ -n "$ng" ] && [ "$ng" != "None" ] || return 0
  arn="$(aws eks describe-nodegroup --region "$REGION" --cluster-name "$cluster" \
         --nodegroup-name "$ng" --query 'nodegroup.nodeRole' --output text 2>/dev/null)"
  [ -n "$arn" ] && printf '%s' "${arn##*/}"
}

setup_ebs_csi() {
  step "EBS CSI driver (explicitly requested with --setup-ebs-csi)"

  local role
  role="$(eks_nodegroup_role "$CLUSTER_NAME")"
  [ -n "$role" ] || { fail "could not determine the node group IAM role for $CLUSTER_NAME"; return 1; }
  info "node group role: $role"

  # Idempotent: attaching an already-attached policy is a no-op in IAM.
  run aws iam attach-role-policy --role-name "$role" \
    --policy-arn arn:aws:iam::aws:policy/service-role/AmazonEBSCSIDriverPolicy \
    || { fail "could not attach AmazonEBSCSIDriverPolicy to $role"; run_tail; return 1; }
  ok "AmazonEBSCSIDriverPolicy attached"

  # create-addon fails if it already exists; that is fine, so the result is not fatal.
  run aws eks create-addon --region "$REGION" --cluster-name "$CLUSTER_NAME" \
    --addon-name aws-ebs-csi-driver --resolve-conflicts OVERWRITE || true
  run aws eks wait addon-active --region "$REGION" --cluster-name "$CLUSTER_NAME" \
    --addon-name aws-ebs-csi-driver \
    || { fail "the aws-ebs-csi-driver addon did not become active"; run_tail; return 1; }
  ok "aws-ebs-csi-driver addon active"

  # Demote any existing default. A patch, never a delete — existing PVCs keep working.
  local sc
  for sc in gp2 gp3; do
    kubectl get storageclass "$sc" >/dev/null 2>&1 || continue
    run kubectl patch storageclass "$sc" \
      -p '{"metadata":{"annotations":{"storageclass.kubernetes.io/is-default-class":"false"}}}' || true
  done

  apply_manifest "storageclass/gp3" <<'EOF'
apiVersion: storage.k8s.io/v1
kind: StorageClass
metadata:
  name: gp3
  annotations:
    storageclass.kubernetes.io/is-default-class: "true"
provisioner: ebs.csi.aws.com
parameters:
  type: gp3
  fsType: ext4
  encrypted: "true"
volumeBindingMode: WaitForFirstConsumer
reclaimPolicy: Delete
allowVolumeExpansion: true
EOF
  STORAGE_CLASS="gp3"
  ok "gp3 StorageClass created as cluster default"
}

# ─── Legacy repair ────────────────────────────────────────────────────────────────────────
# Everything here is a no-op on a cluster that has never run an older guide.
repair_legacy() {
  step "Checking for leftovers from earlier versions of the guide"
  local found=false

  # 1. The cost-exporter whose image was never published. Addressed by exact name; nothing else
  #    in `default` is touched.
  local co=false
  for kind in deployment/cost-exporter service/cost-exporter serviceaccount/cost-exporter-sa cronjob/cost-exporter; do
    if kubectl -n default get "$kind" >/dev/null 2>&1; then co=true; fi
  done
  if [ "$co" = true ]; then
    found=true
    info "Removing the old cost-exporter from the default namespace"
    dim "its image docker.io/xamops/cost-exporter-azure was never published, so it can only ImagePullBackOff"
    run kubectl -n default delete deployment/cost-exporter service/cost-exporter \
      serviceaccount/cost-exporter-sa cronjob/cost-exporter --ignore-not-found >/dev/null 2>&1
    ok "cost-exporter removed"
  fi

  # 2. Releases stuck in a pending state. `helm upgrade` refuses these outright, so the install
  #    would fail with a confusing "another operation is in progress".
  local pair release ns status
  for pair in prometheus:monitoring falco:falco opencost:opencost \
              trivy-operator:trivy-system kubescape:kubescape; do
    release="${pair%%:*}"; ns="${pair##*:}"
    kubectl get ns "$ns" >/dev/null 2>&1 || continue
    status="$(helm status "$release" -n "$ns" -o json 2>/dev/null | jq -r '.info.status' 2>/dev/null)"
    # jq prints the string "null" for a missing field, so both cases mean "no release here".
    if [ -z "$status" ] || [ "$status" = "null" ]; then
      continue
    fi
    case "$status" in
      pending-install|pending-upgrade|pending-rollback)
        found=true
        warn "$release is stuck in '$status' — uninstalling so it can be reinstalled cleanly"
        run helm uninstall "$release" -n "$ns" --wait --timeout "$HELM_TIMEOUT" || true
        ;;
      failed)
        # An upgrade over a failed release usually succeeds; leave it and let helm try.
        warn "$release is in 'failed' state — will attempt an in-place upgrade"
        ;;
    esac
  done

  # 3. KS_KEEP_LOCAL keeps Kubescape results in a file inside the pod, which guarantees the
  #    WorkloadConfigurationScanSummary objects stay empty and the dashboard shows no findings.
  if kubectl -n kubescape get deploy kubescape >/dev/null 2>&1; then
    if kubectl -n kubescape get deploy kubescape -o jsonpath='{.spec.template.spec.containers[*].env[*].name}' 2>/dev/null | grep -q KS_KEEP_LOCAL; then
      found=true
      info "Clearing KS_KEEP_LOCAL from the kubescape Deployment"
      run kubectl -n kubescape set env deployment/kubescape KS_KEEP_LOCAL- || true
      ok "KS_KEEP_LOCAL cleared"
    fi
  fi

  # 4. The old guide pointed the agent at Prometheus on :9090. The prometheus-community chart's
  #    server Service listens on 80, so the collector silently returned nothing. Rewritten by
  #    the ConfigMap apply below; flagged here so the change is visible in the log.
  if kubectl -n xamops-system get cm xamops-agent-config >/dev/null 2>&1; then
    if kubectl -n xamops-system get cm xamops-agent-config -o jsonpath='{.data.PROMETHEUS_URL}' 2>/dev/null | grep -q ':9090'; then
      found=true
      info "Agent PROMETHEUS_URL points at :9090; correcting to :80 (chart Service port)"
    fi
    local cur
    cur="$(kubectl -n xamops-system get deploy xamops-agent -o jsonpath='{.spec.template.spec.containers[0].image}' 2>/dev/null)"
    if [ -n "$cur" ] && [ "$cur" != "$AGENT_IMAGE" ]; then
      found=true
      info "Agent image $cur will be replaced by $AGENT_IMAGE"
    fi
  fi

  # Deliberately not phrased as "this is a first install": a cluster already onboarded with a
  # current guide also has nothing to repair, and claiming it was fresh is misleading.
  [ "$found" = true ] || ok "nothing to repair"
}

# ─── Part 1.2: Namespaces ─────────────────────────────────────────────────────────────────
install_namespaces() {
  step "Part 1.2 — Namespaces"
  # Labelled so the installed version is discoverable later, and so support can tell our
  # namespaces apart from ones the customer created.
  local ns
  for ns in monitoring falco opencost; do
    if ! apply_manifest "namespace/$ns" <<EOF
apiVersion: v1
kind: Namespace
metadata:
  name: $ns
  labels:
    app.kubernetes.io/managed-by: xamops-installer
    xamops.io/stack-version: "$STACK_VERSION"
EOF
    then
      fail "could not create namespace/$ns"
      run_tail
      return 1
    fi
  done
  ok "monitoring, falco, opencost"
}

# ─── Part 1.3: Prometheus ─────────────────────────────────────────────────────────────────
install_prometheus() {
  step "Part 1.3 — Prometheus"
  run helm repo add prometheus-community https://prometheus-community.github.io/helm-charts || true
  run helm repo update prometheus-community || true

  # node-exporter is a DaemonSet with hostPath mounts of /proc and /sys — exactly what Autopilot
  # refuses. Disabling it up front keeps the release healthy; kube-state-metrics and cadvisor
  # still cover the node metrics the agent reports.
  local node_exporter="true"
  if [ "$AUTOPILOT" = true ]; then
    node_exporter="false"
    dim "Autopilot: installing without node-exporter"
  fi

  local values
  values="$(mktemp)"
  cat > "$values" <<EOF
server:
  persistentVolume:
    enabled: true
    size: 20Gi
  retention: "15d"
alertmanager:
  enabled: false
pushgateway:
  enabled: false
nodeExporter:
  enabled: $node_exporter
kube-state-metrics:
  enabled: true
extraScrapeConfigs: |
  - job_name: falco-sidekick
    static_configs:
      - targets: ['falco-falcosidekick.falco.svc.cluster.local:2801']
  - job_name: opencost
    static_configs:
      - targets: ['opencost.opencost.svc.cluster.local:9003']
EOF

  if [ "$DRY_RUN" = true ]; then
    dim "prometheus-values.yaml:"; sed 's/^/       /' "$values"
  fi

  # --reset-values is what makes an old install converge: without it helm carries forward
  # values from the previous release, including the scrape job for the cost-exporter that no
  # longer exists.
  if run helm upgrade --install prometheus prometheus-community/prometheus \
      --namespace monitoring \
      --values "$values" \
      --set server.persistentVolume.storageClass="$STORAGE_CLASS" \
      --reset-values --wait --timeout "$HELM_TIMEOUT"; then
    ok "prometheus"
  else
    fail "prometheus install failed — kubectl -n monitoring get pods,pvc"
    run_tail
  fi
  rm -f "$values"
}

# ─── Part 1.4 (EKS): Metrics Server ───────────────────────────────────────────────────────
# AKS provides metrics-server as a managed addon and GKE has it built in on both Standard and
# Autopilot; EKS does not. The agent uses it for real-time pod/node usage, and `kubectl top`
# stops working without it.
install_metrics_server() {
  [ "$PROVIDER" = "eks" ] || return 0

  step "Metrics Server"
  if kubectl get apiservice v1beta1.metrics.k8s.io >/dev/null 2>&1; then
    ok "already present, skipping"
    return 0
  fi

  run helm repo add metrics-server https://kubernetes-sigs.github.io/metrics-server/ || true
  run helm repo update metrics-server || true

  # The quoted index matters: unquoted args[0] is glob-expanded by zsh and never reaches helm.
  if run helm upgrade --install metrics-server metrics-server/metrics-server \
      --namespace kube-system \
      --set 'args[0]=--kubelet-insecure-tls' \
      --reset-values --wait --timeout "$HELM_TIMEOUT"; then
    ok "metrics-server"
  else
    fail "metrics-server install failed — kubectl -n kube-system get pods -l app.kubernetes.io/name=metrics-server"
    run_tail
  fi
}

# ─── Part 1.4: Falco ──────────────────────────────────────────────────────────────────────
# modern_ebpf uses CO-RE and needs kernel 5.8+. Rather than install and react to a
# CrashLoopBackOff, read the node kernel versions and choose up front.
pick_falco_driver() {
  local kernels min_major min_minor k major minor
  if [ "$DRY_RUN" = true ]; then echo "modern_ebpf"; return; fi
  kernels="$(kubectl get nodes -o jsonpath='{range .items[*]}{.status.nodeInfo.kernelVersion}{"\n"}{end}' 2>/dev/null)"
  [ -n "$kernels" ] || { echo "modern_ebpf"; return; }
  min_major=99; min_minor=99
  while IFS= read -r k; do
    [ -n "$k" ] || continue
    major="$(echo "$k" | cut -d. -f1)"; minor="$(echo "$k" | cut -d. -f2 | tr -cd '0-9')"
    # An unparseable kernel string must not be compared numerically below — the arithmetic
    # test would abort the script under `set -e`.
    if [ -z "$major" ] || [ -z "$minor" ]; then
      continue
    fi
    if [ "$major" -lt "$min_major" ] || { [ "$major" -eq "$min_major" ] && [ "$minor" -lt "$min_minor" ]; }; then
      min_major="$major"; min_minor="$minor"
    fi
  done <<< "$kernels"
  if [ "$min_major" -gt 5 ] || { [ "$min_major" -eq 5 ] && [ "$min_minor" -ge 8 ]; }; then
    echo "modern_ebpf"
  else
    echo "kmod"
  fi
}

install_falco() {
  step "Part 1.4 — Falco + FalcoSidekick"

  # Falco reads syscalls, which means a privileged DaemonSet on every node. Autopilot does not
  # allow one, and the failure is an admission rejection several minutes into the install rather
  # than anything the user can fix, so say so once and move on.
  if [ "$AUTOPILOT" = true ]; then
    warn "Skipping Falco — GKE Autopilot does not permit the privileged DaemonSet it requires"
    dim "runtime security events are unavailable on Autopilot; Trivy and Kubescape are not affected"
    return 0
  fi

  run helm repo add falcosecurity https://falcosecurity.github.io/charts || true
  run helm repo update falcosecurity || true

  local driver
  driver="$(pick_falco_driver)"
  if [ "$driver" = "kmod" ]; then
    warn "Oldest node kernel is below 5.8 — using driver.kind=kmod instead of modern_ebpf"
  else
    dim "driver.kind=modern_ebpf (CO-RE; driver.kind=ebpf was removed in Falco 0.44)"
  fi

  # replicaCount=1 is deliberate: the Prometheus job above scrapes the sidekick Service by DNS,
  # so extra replicas split the event counters across pods and the totals jump around.
  if run helm upgrade --install falco falcosecurity/falco \
      --namespace falco \
      --set driver.kind="$driver" \
      --set falco.json_output=true \
      --set falcosidekick.enabled=true \
      --set falcosidekick.config.prometheus.enabled=true \
      --set falcosidekick.service.port=2801 \
      --set falcosidekick.replicaCount=1 \
      --set 'tolerations[0].operator=Exists' \
      --reset-values --wait --timeout "$HELM_TIMEOUT"; then
    ok "falco (driver.kind=$driver)"
  else
    fail "falco install failed — kubectl -n falco get pods"
    run_tail
  fi
}

# ─── Part 1.5: OpenCost ───────────────────────────────────────────────────────────────────
install_opencost() {
  step "Part 1.5 — OpenCost"
  run helm repo add opencost https://opencost.github.io/opencost-helm-chart || true
  run helm repo update opencost || true

  local values exporter_block
  case "$PROVIDER" in
    eks)
      exporter_block="    aws:
      region: \"$REGION\"" ;;
    gke)
      exporter_block="    gcp:
      projectId: \"$PROJECT_ID\"" ;;
    *)
      exporter_block="    azure:
      subscriptionId: \"$CLOUD_ACCOUNT_ID\"" ;;
  esac

  values="$(mktemp)"
  cat > "$values" <<EOF
opencost:
  prometheus:
    internal:
      enabled: true
      serviceName: prometheus-server
      namespaceName: monitoring
      port: 80
  cloudCost:
    enabled: true
  exporter:
$exporter_block
EOF

  if [ "$DRY_RUN" = true ]; then
    dim "opencost-values.yaml:"; sed 's/^/       /' "$values"
  fi

  if run helm upgrade --install opencost opencost/opencost \
      --namespace opencost \
      --values "$values" \
      --reset-values --wait --timeout "$HELM_TIMEOUT"; then
    ok "opencost"
  else
    fail "opencost install failed — kubectl -n opencost get pods"
    run_tail
  fi
  rm -f "$values"
}

# ─── Part 2.1: Trivy ──────────────────────────────────────────────────────────────────────
install_trivy() {
  step "Part 2.1 — Trivy Operator"
  run helm repo add aquasecurity https://aquasecurity.github.io/helm-charts/ || true
  run helm repo update aquasecurity || true

  # The commas in trivy.severity must reach Helm escaped. Helm treats a bare comma as a
  # separator between key=value pairs, so the unescaped form is parsed as one key plus four
  # malformed ones and the install errors out.
  #
  # concurrentScanJobsLimit is lowered from the chart default of 10. Each scan pod reserves 100m
  # CPU and ~100M memory, so the default reserves over a full vCPU in bursts and starves small
  # clusters. Scans still all complete; they queue instead of flooding the scheduler.
  if run helm upgrade --install trivy-operator aquasecurity/trivy-operator \
      --namespace trivy-system --create-namespace \
      --set trivy.ignoreUnfixed=false \
      --set 'trivy.severity=UNKNOWN\,LOW\,MEDIUM\,HIGH\,CRITICAL' \
      --set operator.vulnerabilityScanner.enabled=true \
      --set operator.configAuditScannerEnabled=true \
      --set operator.concurrentScanJobsLimit=3 \
      --reset-values --wait --timeout "$HELM_TIMEOUT"; then
    ok "trivy-operator"
  else
    fail "trivy-operator install failed — kubectl -n trivy-system get pods"
    run_tail
  fi
}

# ─── Part 2.2: Kubescape ──────────────────────────────────────────────────────────────────
install_kubescape() {
  step "Part 2.2 — Kubescape"
  run helm repo add kubescape https://kubescape.github.io/helm-charts/ || true
  run helm repo update kubescape || true

  # No --set account: supplying an account ships results to Kubescape Cloud instead of writing
  # them to in-cluster storage, which is where the agent reads them from.
  #
  # vulnerabilityScan=disable drops kubevuln, which requests 1000Mi + 300m — the single largest
  # reservation in the whole stack, and enough to be unschedulable on a 2-node cluster. Its only
  # output is vulnerabilitymanifestsummaries, which the agent never reads: the collector lists
  # workloadconfigurationscansummaries alone and emits one batch, kubescape-compliance. Image
  # CVEs come from Trivy instead.
  if run helm upgrade --install kubescape kubescape/kubescape-operator \
      --namespace kubescape --create-namespace \
      --set clusterName="$CLUSTER_NAME" \
      --set capabilities.continuousScan=enable \
      --set capabilities.vulnerabilityScan=disable \
      --set storage.enabled=true \
      --reset-values --wait --timeout "$HELM_TIMEOUT"; then
    ok "kubescape (clusterName=$CLUSTER_NAME)"
  else
    fail "kubescape install failed — kubectl -n kubescape get pods"
    run_tail
    return
  fi

  # Configuration scans otherwise run on a daily schedule, so a fresh install shows an empty
  # Security tab for up to 24h. Trigger one now.
  if [ "$DRY_RUN" = true ]; then
    dim "\$ kubectl -n kubescape create job --from=cronjob/kubescape-scheduler xamops-initial-scan"
    return
  fi
  if kubectl -n kubescape get cronjob kubescape-scheduler >/dev/null 2>&1; then
    kubectl -n kubescape delete job xamops-initial-scan --ignore-not-found >/dev/null 2>&1
    if kubectl -n kubescape create job --from=cronjob/kubescape-scheduler xamops-initial-scan >/dev/null 2>&1; then
      info "Initial configuration scan triggered"
    fi
  else
    warn "cronjob/kubescape-scheduler not found; first scan will follow the chart's own schedule"
  fi
}

# ─── Part 3.1: RBAC ───────────────────────────────────────────────────────────────────────
install_agent_rbac() {
  step "Part 3.1 — Agent RBAC (read-only)"
  # IRSA hands a pod credentials only when its service account names the role. Pod Identity needs
  # nothing here: the association made by the stack is keyed on this service account's name.
  local sa_annotations=""
  if [ "$IDENTITY_MODE" = "IRSA" ] && [ -n "$READ_ROLE_ARN" ]; then
    sa_annotations="  annotations:
    eks.amazonaws.com/role-arn: \"$READ_ROLE_ARN\""
  fi
  if ! apply_manifest "xamops-agent-rbac" <<EOF
apiVersion: v1
kind: Namespace
metadata:
  name: xamops-system
  labels:
    app.kubernetes.io/managed-by: xamops-installer
    xamops.io/stack-version: "$STACK_VERSION"
---
apiVersion: v1
kind: ServiceAccount
metadata:
  name: xamops-agent-sa
  namespace: xamops-system
$sa_annotations
---
apiVersion: rbac.authorization.k8s.io/v1
kind: ClusterRole
metadata:
  name: xamops-agent-role
rules:
  - apiGroups: [""]
    resources: [pods, nodes, namespaces, services, endpoints, persistentvolumes,
                persistentvolumeclaims, resourcequotas, limitranges, serviceaccounts,
                events, configmaps]
    verbs: [get, list, watch]
  - apiGroups: [apps]
    resources: [deployments, daemonsets, statefulsets, replicasets]
    verbs: [get, list, watch]
  - apiGroups: [batch]
    resources: [jobs, cronjobs]
    verbs: [get, list, watch]
  - apiGroups: [networking.k8s.io]
    resources: [ingresses, networkpolicies]
    verbs: [get, list, watch]
  - apiGroups: [autoscaling]
    resources: [horizontalpodautoscalers]
    verbs: [get, list, watch]
  - apiGroups: [autoscaling.k8s.io]
    resources: [verticalpodautoscalers]
    verbs: [get, list, watch]
  - apiGroups: [metrics.k8s.io]
    resources: [nodes, pods]
    verbs: [get, list]
  - apiGroups: [storage.k8s.io]
    resources: [storageclasses]
    verbs: [get, list, watch]
  - apiGroups: [apiextensions.k8s.io]
    resources: [customresourcedefinitions]
    verbs: [get, list]
  - apiGroups: [aquasecurity.github.io]
    resources: [vulnerabilityreports, configauditreports, exposedsecretreports,
                rbacassessmentreports, infraassessmentreports, clustercompliancereports,
                clusterconfigauditreports, clusterinfraassessmentreports,
                clusterrbacassessmentreports]
    verbs: [get, list, watch]
  - apiGroups: [spdx.softwarecomposition.kubescape.io]
    resources: [configurationscansummaries, vulnerabilitymanifestsummaries,
                workloadconfigurationscans, workloadconfigurationscansummaries,
                vulnerabilitymanifests, applicationprofiles, applicationactivities,
                networkneighborhoods, generatednetworkpolicies, knownservers,
                openvulnerabilityexchangecontainers, seccompprofiles]
    verbs: [get, list, watch]
  - apiGroups: [kubescape.io]
    resources: [workloadconfigurationscans, workloadconfigurationscansummaries]
    verbs: [get, list, watch]
---
apiVersion: rbac.authorization.k8s.io/v1
kind: ClusterRoleBinding
metadata:
  name: xamops-agent-binding
subjects:
  - kind: ServiceAccount
    name: xamops-agent-sa
    namespace: xamops-system
roleRef:
  kind: ClusterRole
  name: xamops-agent-role
  apiGroup: rbac.authorization.k8s.io
EOF
  then
    fail "agent RBAC could not be applied — the agent cannot read the cluster without it"
    run_tail
    return 1
  fi
  ok "namespace, service account, cluster role, binding"
}

# ─── Part 3.2: ConfigMap + Secret ─────────────────────────────────────────────────────────
install_agent_config() {
  step "Part 3.2 — Agent ConfigMap and Secret"

  # Karpenter is AWS-only, so enabling its collector elsewhere just logs failures every cycle.
  # GKE's equivalent, Node Auto Provisioning, is read from the GCP API rather than the cluster.
  local cloud_provider collect_karpenter
  case "$PROVIDER" in
    eks) cloud_provider="AWS";   collect_karpenter="true" ;;
    gke) cloud_provider="GCP";   collect_karpenter="false" ;;
    *)   cloud_provider="AZURE"; collect_karpenter="false" ;;
  esac
  # The nodegroup collector builds its EKS client from AWS_REGION; neither Pod Identity nor the
  # SDK's defaults supply a region inside the pod.
  local region_line=""
  [ "$PROVIDER" = "eks" ] && [ -n "$REGION" ] && region_line="  AWS_REGION: \"$REGION\""

  # CLUSTER_NAME must match the Kubescape --set clusterName exactly; both come from the same
  # variable here, which is the main reason this script exists.
  if ! apply_manifest "xamops-agent-config" <<EOF
apiVersion: v1
kind: ConfigMap
metadata:
  name: xamops-agent-config
  namespace: xamops-system
data:
  COLLECT_INTERVAL: "300"
  PUSH_INTERVAL: "300"
  HEARTBEAT_INTERVAL: "60"
  XAMOPS_SERVER_URL: "$XAMOPS_SERVER_URL"
  CLUSTER_NAME: "$CLUSTER_NAME"
  CLOUD_ACCOUNT_ID: "$CLOUD_ACCOUNT_ID"
  CLOUD_PROVIDER: "$cloud_provider"
  COLLECTOR_K8S_RESOURCES: "true"
  COLLECTOR_PROMETHEUS_METRICS: "true"
  PROMETHEUS_URL: "http://prometheus-server.monitoring.svc.cluster.local:80"
  COLLECTOR_TRIVY: "true"
  COLLECTOR_KUBESCAPE: "true"
  COLLECTOR_OPENCOST: "true"
  COLLECTOR_KARPENTER: "$collect_karpenter"
  COLLECTOR_CLOUD_NODEGROUPS: "$COLLECTOR_CLOUD_NODEGROUPS"
$region_line
EOF
  then
    fail "agent ConfigMap could not be applied"
    run_tail
    return 1
  fi

  if [ "$DRY_RUN" = true ]; then
    printf '   %s$ kubectl apply -f -   # xamops-agent-secret (XAMOPS_API_KEY redacted)%s\n' "$C_DIM" "$C_RESET"
  else
    # Applied separately and never echoed, so the key does not land in terminal scrollback or
    # CI logs.
    printf '%s\n' "apiVersion: v1
kind: Secret
metadata:
  name: xamops-agent-secret
  namespace: xamops-system
type: Opaque
stringData:
  XAMOPS_API_KEY: \"$XAMOPS_API_KEY\"" | kubectl apply -f - >/dev/null
  fi
  ok "config for cluster '$CLUSTER_NAME' → $XAMOPS_SERVER_URL"
}

# ─── Part 3.3: Agent Deployment ───────────────────────────────────────────────────────────
install_agent() {
  step "Part 3.3 — Agent Deployment"
  if ! apply_manifest "xamops-agent-deployment" <<EOF
apiVersion: apps/v1
kind: Deployment
metadata:
  name: xamops-agent
  namespace: xamops-system
  labels:
    app: xamops-agent
    xamops.io/stack-version: "$STACK_VERSION"
spec:
  replicas: 1
  selector:
    matchLabels:
      app: xamops-agent
  template:
    metadata:
      labels:
        app: xamops-agent
      annotations:
        # Forces a rollout when only the ConfigMap changed, which a Deployment would otherwise
        # ignore, leaving the agent running with stale settings.
        xamops.io/config-revision: "$(printf '%s|%s|%s|%s|%s|%s' "$XAMOPS_SERVER_URL" "$CLUSTER_NAME" "$CLOUD_ACCOUNT_ID" "$STACK_VERSION" "$IDENTITY_MODE" "$COLLECTOR_CLOUD_NODEGROUPS" | cksum | cut -d' ' -f1)"
    spec:
      serviceAccountName: xamops-agent-sa
      containers:
        - name: xamops-agent
          image: $AGENT_IMAGE
          imagePullPolicy: Always
          resources:
            requests:
              cpu: 50m
              memory: 64Mi
            limits:
              cpu: 500m
              memory: 256Mi
          envFrom:
            - configMapRef:
                name: xamops-agent-config
            - secretRef:
                name: xamops-agent-secret
EOF
  then
    fail "agent Deployment could not be applied"
    run_tail
    return 1
  fi

  if [ "$DRY_RUN" = true ]; then
    ok "agent $AGENT_IMAGE (dry-run)"
    return
  fi

  if kubectl -n xamops-system rollout status deploy/xamops-agent --timeout=180s >/dev/null 2>&1; then
    ok "agent $AGENT_IMAGE running"
  else
    fail "agent did not become ready — kubectl -n xamops-system describe pod -l app=xamops-agent"
  fi
}

# ─── Part 4: Verification ─────────────────────────────────────────────────────────────────
verify() {
  step "Part 4 — Verification ($(kubectl config current-context 2>/dev/null))"
  if [ "$DRY_RUN" = true ]; then dim "skipped under --dry-run"; return; fi

  local ns total ready
  for ns in monitoring falco opencost trivy-system kubescape xamops-system; do
    # Falco was deliberately not installed on Autopilot, so an empty namespace there is the
    # expected outcome rather than a failure that should fail the whole run.
    if [ "$ns" = "falco" ] && [ "$AUTOPILOT" = true ]; then
      dim "falco: skipped on Autopilot"
      continue
    fi
    total="$(kubectl -n "$ns" get pods --no-headers 2>/dev/null | wc -l | tr -d ' ')"
    ready="$(kubectl -n "$ns" get pods --no-headers 2>/dev/null | awk '$3=="Running"||$3=="Completed"' | wc -l | tr -d ' ')"
    if [ "$total" = "0" ]; then
      fail "$ns: no pods"
    elif [ "$ready" = "$total" ]; then
      ok "$ns: $ready/$total pods ready"
    else
      warn "$ns: only $ready/$total pods ready (scanners can take a few minutes)"
    fi
  done

  # Prometheus is the agent's data source, so query it the way the agent will rather than
  # trusting that the pod is merely Running.
  local q
  q="$(kubectl -n monitoring exec deploy/prometheus-server -c prometheus-server -- \
        wget -qO- 'http://localhost:9090/api/v1/query?query=up' 2>/dev/null | head -c 4000)"
  if printf '%s' "$q" | grep -q '"status":"success"'; then
    ok "Prometheus is answering queries"
  else
    warn "Could not query Prometheus in-cluster; check: kubectl -n monitoring get pods"
  fi

  # Trivy and Kubescape populate over minutes, so absence here is not a failure.
  local vulns
  vulns="$(kubectl get vulnerabilityreports -A --no-headers 2>/dev/null | wc -l | tr -d ' ')"
  info "Trivy VulnerabilityReports: $vulns (first scan takes 5–15 min)"

  if have jq; then
    local summ ctl
    summ="$(kubectl get workloadconfigurationscansummaries -A -o json 2>/dev/null | jq '.items | length' 2>/dev/null)"
    ctl="$(kubectl get workloadconfigurationscansummaries -A -o json 2>/dev/null | jq '[.items[] | select(.spec.controls != null)] | length' 2>/dev/null)"
    if [ "${summ:-0}" -gt 0 ] && [ "${ctl:-0}" -eq 0 ]; then
      # Counting rows is not enough: Kubescape creates a summary per workload as soon as it
      # sees one, with controls still null until results are written.
      warn "Kubescape has ${summ} summaries but 0 with controls — scan results are not reaching storage yet"
      dim "if this persists: kubectl -n kubescape logs deploy/kubescape --tail=60"
    else
      info "Kubescape summaries: ${summ:-0} (${ctl:-0} with controls evaluated)"
    fi
  fi

  # Check the image the running pod actually uses, rather than grepping the log for a startup
  # line. The log approach gave a false warning on an already-running agent: its boot line is
  # long past the --tail window, so a healthy cluster looked broken.
  local running
  running="$(kubectl -n xamops-system get pods -l app=xamops-agent \
    -o jsonpath='{.items[0].spec.containers[0].image}' 2>/dev/null)"
  if [ -z "$running" ]; then
    fail "no agent pod found in xamops-system"
  elif [ "$running" = "$AGENT_IMAGE" ]; then
    ok "agent pod is running $running"
  else
    warn "agent pod is running $running but this installer expects $AGENT_IMAGE"
  fi

  # A version line is a bonus when the pod restarted during this run; its absence on a
  # long-running pod means nothing, so it is reported as information rather than a warning.
  local ver
  ver="$(kubectl -n xamops-system logs -l app=xamops-agent --tail=400 2>/dev/null \
    | grep -o 'Starting XamOps Agent.*' | tail -1)"
  [ -n "$ver" ] && info "agent boot line: $ver"

  if kubectl -n xamops-system logs -l app=xamops-agent --tail=200 2>/dev/null | grep -qiE 'connection refused|no such host|timeout|401|403'; then
    warn "agent logs contain connection or auth errors — verify $XAMOPS_SERVER_URL is reachable from the cluster"
  fi
}

# ─── Phase 2: automation (connect-token) ────────────────────────────────────────────────────
# Enable automation installs the automation agent INERT (DRY_RUN=true, ENABLE_CONSOLIDATION=false)
# next to a running data agent, with its own key and an AWS write role from the per-cluster stack.
# It never runs Helm and never changes the data agent (verify_automation checks that). Everything
# that can fail without changing anything runs before the single-use token is exchanged.
EXCHANGE_FILE=""
IAM_TEMPLATE_FILE=""
AUTOMATION_KEY=""
READ_ROLE_ARN=""
WRITE_ROLE_ARN=""
TEMPLATE_SHA256=""
IAM_STACK_NAME=""
# check_stack: the stack's status (NONE when there is no stack) and its IdentityMode parameter.
STACK_STATUS="NONE"
STACK_MODE=""
# Same vocabulary as the server's NodeScalerDetector (NONE, KARPENTER, CLUSTER_AUTOSCALER, BOTH).
DETECTED_NODE_SCALER="UNKNOWN"
# The data agent's Deployment generation before phase 2; phase 2 must leave it unchanged.
DATA_AGENT_GENERATION=""
AUTOMATION_STATE_CM="xamops-onboarding-automation"

phase2_http_code() {
  # $1 method, $2 path, $3 bearer, $4 body-file (may be empty), $5 out-file
  local method="$1" path="$2" bearer="$3" body_file="$4" out_file="$5"
  local args=(-sS -o "$out_file" -w '%{http_code}' -X "$method" \
    -H 'Content-Type: application/json' -H "Authorization: Bearer $bearer")
  if [ -n "$body_file" ]; then
    args+=(--data-binary "@$body_file")
  fi
  curl "${args[@]}" "$XAMOPS_SERVER_URL$path" 2>/dev/null
}

# One message per exchange refusal the two token flows share. TOKEN_USED is handled by the caller.
exchange_refused() {
  local code="$1" err="$2" msg="$3"
  case "$code:$err" in
    409:CLUSTER_MISMATCH)
      die_code 2 "This token is for a different cluster than '$CLUSTER_NAME'. Run the command XamOps gave for this cluster." ;;
    409:ACCOUNT_MISMATCH)
      die_code 2 "This token is for a different AWS account than $CLOUD_ACCOUNT_ID (the account your AWS credentials are for). Sign in to the cluster's account and re-run." ;;
    409:PHASE_MISMATCH)
      die_code 2 "This token is for a different step than this command runs. Run the command exactly as XamOps rendered it." ;;
    409:TOKEN_USED)
      die_code 2 "This connect token was already used. Get a new command from XamOps." ;;
    409:PERMISSIONS_CHANGED)
      die_code 2 "The permissions changed since this command was made. Open Enable automation in XamOps again for a new command." ;;
    409:NODE_SCALER_CHANGED)
      die_code 2 "This cluster's node scaler (now $DETECTED_NODE_SCALER) changed since you reviewed Enable automation. Open it again in XamOps for a new command." ;;
    409:PHASE1_NOT_HEALTHY)
      die_code 2 "XamOps doesn't see the read-only data agent reporting from this cluster yet. Wait a few minutes after connecting, then get a new command." ;;
    401:*) die_code 2 "XamOps didn't recognise the connect token. Get a new command from XamOps." ;;
    410:*) die_code 2 "The connect token has expired or was replaced (tokens last 10 minutes). Get a new command from XamOps." ;;
    429:*) die_code 2 "XamOps is rate-limiting connect requests from this address. Wait a minute and re-run; the token was not used." ;;
    000:*) die_code 2 "Could not reach $XAMOPS_SERVER_URL. The token was not used; check the network and re-run." ;;
    *)     die_code 2 "Token exchange failed (HTTP $code${err:+, $err}${msg:+: $msg}). The token was not used unless XamOps says otherwise; re-run, or get a new command." ;;
  esac
}

# Mirrors the server's NodeScalerDetector over the live Deployments, because XamOps compares the
# answer with the node scaler the user saw when consenting (NODE_SCALER_CHANGED).
detect_node_scaler() {
  DETECTED_NODE_SCALER="UNKNOWN"
  if [ "$DRY_RUN" = true ]; then DETECTED_NODE_SCALER="NONE"; dim "dry-run: assuming no node scaler"; return 0; fi
  local json
  if ! json="$(kubectl get deploy -A -o json 2>/dev/null)"; then
    warn "could not list Deployments, so the node scaler is unknown"
    return 0
  fi
  DETECTED_NODE_SCALER="$(printf '%s' "$json" | jq -r '
    [ .items[] | select((.spec.replicas // 1) >= 1)
      | { name: (.metadata.name | ascii_downcase),
          images: ([.spec.template.spec.containers[]?.image] | join(" ") | ascii_downcase) } ]
    | (map(select((.images | contains("/karpenter/controller")) or (.images | contains("public.ecr.aws/karpenter/"))
                  or .name == "karpenter")) | length > 0) as $k
    | (map(select(.images | contains("cluster-autoscaler"))) | length > 0) as $ca
    | if $k and $ca then "BOTH" elif $k then "KARPENTER" elif $ca then "CLUSTER_AUTOSCALER" else "NONE" end' 2>/dev/null)"
  [ -n "$DETECTED_NODE_SCALER" ] || DETECTED_NODE_SCALER="UNKNOWN"
  ok "node scaler: $DETECTED_NODE_SCALER"
}

# Phase 2 adds to a connected cluster; without a running data agent there is nothing to add to.
require_data_agent() {
  if [ "$DRY_RUN" = true ]; then dim "dry-run: assuming the data agent is running"; return 0; fi
  local ready
  ready="$(kubectl -n xamops-system get deploy xamops-agent -o jsonpath='{.status.readyReplicas}' 2>/dev/null)"
  if ! [ "${ready:-0}" -ge 1 ] 2>/dev/null; then
    die_code 4 "The XamOps data agent isn't running in xamops-system. Connect the cluster (read-only) first; the token was not used."
  fi
  DATA_AGENT_GENERATION="$(kubectl -n xamops-system get deploy xamops-agent -o jsonpath='{.metadata.generation}' 2>/dev/null)"
  ok "data agent running"
}

# Sets STACK_STATUS and STACK_MODE for stack $1 and stops on states CloudFormation won't update.
check_stack() {
  local name="$1"
  STACK_STATUS="NONE"
  STACK_MODE=""
  [ "$DRY_RUN" = true ] && return 0
  STACK_STATUS="$(aws cloudformation describe-stacks --region "$REGION" --stack-name "$name" \
                  --query 'Stacks[0].StackStatus' --output text 2>/dev/null)"
  [ -n "$STACK_STATUS" ] && [ "$STACK_STATUS" != "None" ] || STACK_STATUS="NONE"
  case "$STACK_STATUS" in
    NONE) return 0 ;;
    ROLLBACK_COMPLETE)
      printf '\n   An earlier attempt to create %s failed and left an empty stack that\n' "$name"
      printf '   CloudFormation will not update. Delete it, then re-run the same command:\n\n'
      printf '     aws cloudformation delete-stack --region %s --stack-name %s\n' "$REGION" "$name"
      printf '     aws cloudformation wait stack-delete-complete --region %s --stack-name %s\n\n' "$REGION" "$name"
      die_code 3 "Stack $name is in ROLLBACK_COMPLETE" ;;
    *_IN_PROGRESS)
      die_code 3 "Stack $name is busy ($STACK_STATUS). Wait for it to finish, then re-run." ;;
  esac
  STACK_MODE="$(stack_parameter "$name" IdentityMode)"
}

stack_parameter() {
  local v
  v="$(aws cloudformation describe-stacks --region "$REGION" --stack-name "$1" \
       --query "Stacks[0].Parameters[?ParameterKey=='$2'].ParameterValue | [0]" --output text 2>/dev/null)"
  [ "$v" = "None" ] && v=""
  printf '%s' "$v"
}

stack_output() {
  local v
  v="$(aws cloudformation describe-stacks --region "$REGION" --stack-name "$1" \
       --query "Stacks[0].Outputs[?OutputKey=='$2'].OutputValue | [0]" --output text 2>/dev/null)"
  [ "$v" = "None" ] && v=""
  printf '%s' "$v"
}

# aws cloudformation deploy with the given --parameter-overrides; prints the failed events on error.
cfn_deploy() {
  local stack="$1"; shift
  if [ "$DRY_RUN" = true ]; then
    printf '   %s$ aws cloudformation deploy --stack-name %s --capabilities CAPABILITY_IAM --parameter-overrides%s' "$C_DIM" "$stack" "$C_RESET"
    printf ' %q' "$@"
    printf '\n'
    return 0
  fi
  : > "$RUN_LOG"
  if aws cloudformation deploy \
      --region "$REGION" \
      --stack-name "$stack" \
      --template-file "$IAM_TEMPLATE_FILE" \
      --capabilities CAPABILITY_IAM \
      --no-fail-on-empty-changeset \
      --parameter-overrides "$@" \
      --tags "xamops:cluster=$CLUSTER_NAME" "xamops:managed-by=xamops-onboarding" \
      >"$RUN_LOG" 2>&1; then
    return 0
  fi
  run_tail
  aws cloudformation describe-stack-events --region "$REGION" --stack-name "$stack" \
    --query "StackEvents[?ends_with(ResourceStatus, '_FAILED')] | [0:10].[LogicalResourceId,ResourceStatusReason]" \
    --output text 2>/dev/null | sed 's/^/       /'
  die_code 3 "CloudFormation could not deploy $stack. Re-running is safe once the cause above is fixed."
}

fetch_iam_template() {
  step "Fetching IAM template"
  IAM_TEMPLATE_FILE="$(mktemp)"
  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: would GET /api/v1/agent/install/eks-cluster-roles.yml and verify X-Content-SHA256"
    printf '# dry-run placeholder template\n' > "$IAM_TEMPLATE_FILE"
    return 0
  fi

  local hdr; hdr="$(mktemp)"
  local code
  code="$(curl -sS -D "$hdr" -o "$IAM_TEMPLATE_FILE" -w '%{http_code}' \
          "$XAMOPS_SERVER_URL/api/v1/agent/install/eks-cluster-roles.yml" 2>/dev/null)"
  [ "$code" = "200" ] || { rm -f "$hdr"; die_code 3 "Could not fetch the IAM template (HTTP $code)"; }

  # The served hash. tr strips CR so the comparison survives CRLF headers.
  local served_sha
  served_sha="$(grep -i '^X-Content-SHA256:' "$hdr" | head -1 | cut -d: -f2 | tr -d ' \r')"
  rm -f "$hdr"

  local local_sha
  local_sha="$(sha256_of "$IAM_TEMPLATE_FILE")"
  # The exchange's templateSha256 is the authority; the header must equal it and the body must hash
  # to it. Any mismatch is fail-closed.
  if [ -n "$TEMPLATE_SHA256" ] && [ "$served_sha" != "$TEMPLATE_SHA256" ]; then
    die_code 3 "Served template hash does not match the exchange (expected $TEMPLATE_SHA256, header $served_sha)"
  fi
  if [ -n "$served_sha" ] && [ "$local_sha" != "$served_sha" ]; then
    die_code 3 "Downloaded IAM template failed its integrity check (header $served_sha, body $local_sha)"
  fi
  ok "IAM template verified${local_sha:+ (sha256 ${local_sha%"${local_sha#??????????}"}…)}"
}
sha256_of() {
  if have sha256sum; then sha256sum "$1" | cut -d' ' -f1
  elif have shasum; then shasum -a 256 "$1" | cut -d' ' -f1
  else printf ''; fi
}

# POST /connect/exchange with phase AUTOMATION. $1=resume: on TOKEN_USED carry on with the key and
# instructions this cluster already holds (a run that failed after the exchange); anything else stops.
exchange_automation_token() {
  local on_used="$1"
  step "Exchanging the connect token"
  EXCHANGE_FILE="$NOTES_DIR/exchange.json"

  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: would POST /api/v1/agent/connect/exchange with token ${CONNECT_TOKEN:0:12}… (phase AUTOMATION)"
    AUTOMATION_KEY="<exchanged-key>"
    jq -n --arg c "$CLUSTER_NAME" --arg im "$DETECTED_IDENTITY_MODE" --arg r "$REGION" '{
      iam: {required: true, stackName: ("xamops-cluster-" + $c), parameters: {ClusterName: $c, IdentityMode: $im,
            CreateReadRole: "false", EnableAutomation: "true", NodeRemoval: "false", PermissionManifestHash: "<from-exchange>"}},
      agentEnv: {DRY_RUN: "true", AWS_REGION: $r}, images: {}}' > "$EXCHANGE_FILE"
    return 0
  fi

  local req="$NOTES_DIR/exchange-request.json" code err msg
  jq -n --arg c "$CLUSTER_NAME" --arg a "$CLOUD_ACCOUNT_ID" --arg r "$REGION" --arg v "$STACK_VERSION" \
        --arg ns "$DETECTED_NODE_SCALER" --arg im "$DETECTED_IDENTITY_MODE" \
    '{clusterName:$c, cloudAccountId:$a, region:$r, phase:"AUTOMATION", installerVersion:$v,
      detected:{nodeScaler:(if $ns == "UNKNOWN" then null else $ns end),
                identityMode:(if $im == "NONE" then null else $im end)}}' > "$req"
  code="$(phase2_http_code POST /api/v1/agent/connect/exchange "$CONNECT_TOKEN" "$req" "$EXCHANGE_FILE")"
  err="$(jq -r '.error // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  msg="$(jq -r '.message // empty' "$EXCHANGE_FILE" 2>/dev/null)"

  if [ "$code" = "200" ]; then
    AUTOMATION_KEY="$(jq -r '.agentKey // empty' "$EXCHANGE_FILE")"
    [ -n "$AUTOMATION_KEY" ] || die_code 2 "The exchange succeeded but returned no automation key. Get a new command from XamOps."
    ok "token exchanged for this cluster's automation key (kept out of the output)"
    return 0
  fi
  if [ "$code:$err" = "409:TOKEN_USED" ] && [ "$on_used" = resume ]; then
    resume_automation
    return 0
  fi
  exchange_refused "$code" "$err" "$msg"
}

# Re-run after the token was spent: the key and the non-secret instructions were saved in the
# cluster right after the exchange (save_automation_state).
resume_automation() {
  local key saved
  key="$(kubectl -n xamops-system get secret xamops-automation-secret \
         -o jsonpath='{.data.XAMOPS_API_KEY}' 2>/dev/null | base64 -d 2>/dev/null)"
  saved="$(kubectl -n xamops-system get configmap "$AUTOMATION_STATE_CM" \
           -o jsonpath='{.data.exchange\.json}' 2>/dev/null)"
  if [ -z "$key" ] || [ -z "$saved" ] \
     || [ "$(printf '%s' "$saved" | jq -r '.clusterName // empty' 2>/dev/null)" != "$CLUSTER_NAME" ]; then
    die_code 2 "This connect token was already used. In XamOps, open Enable automation again for a new command and run that."
  fi
  warn "connect token already used; continuing with the automation key already in this cluster"
  AUTOMATION_KEY="$key"
  printf '%s' "$saved" > "$EXCHANGE_FILE"
}

# Reads the non-secret half of the exchange.
apply_automation_instructions() {
  TEMPLATE_SHA256="$(jq -r '.iam.templateSha256 // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  IAM_STACK_NAME="$(jq -r '.iam.stackName // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  [ -n "$IAM_STACK_NAME" ] || IAM_STACK_NAME="xamops-cluster-$CLUSTER_NAME"
  [ "$(jq -r '.iam.required // false' "$EXCHANGE_FILE" 2>/dev/null)" = true ] \
    || die_code 3 "XamOps didn't return the IAM instructions for automation. Get a new command and re-run."
}

# The key goes to its Secret and the instructions to a ConfigMap before any IAM change, so a
# CloudFormation failure doesn't lose the spent token's key. The key is never printed.
save_automation_state() {
  if [ "$DRY_RUN" = true ]; then
    printf '   %s$ kubectl apply -f -   # xamops-automation-secret (exchanged key redacted)%s\n' "$C_DIM" "$C_RESET"
    dim "dry-run: would save the connect details in configmap/$AUTOMATION_STATE_CM"
    return 0
  fi
  printf '%s\n' "apiVersion: v1
kind: Secret
metadata:
  name: xamops-automation-secret
  namespace: xamops-system
type: Opaque
stringData:
  XAMOPS_API_KEY: \"$AUTOMATION_KEY\"
  XAMOPS_SERVER_URL: \"$XAMOPS_SERVER_URL\"" | kubectl apply -f - >/dev/null 2>&1 \
    || die_code 4 "Could not store the automation key in xamops-system. Check that you can create Secrets there, then re-run."
  local plain="$NOTES_DIR/automation-plain.json"
  jq --arg c "$CLUSTER_NAME" 'del(.agentKey) | .clusterName = (.clusterName // $c)' "$EXCHANGE_FILE" > "$plain" 2>/dev/null \
    || printf '{"clusterName":"%s"}' "$CLUSTER_NAME" > "$plain"
  kubectl -n xamops-system create configmap "$AUTOMATION_STATE_CM" --from-file=exchange.json="$plain" \
      --dry-run=client -o yaml 2>/dev/null | kubectl apply -f - >/dev/null 2>&1 \
    || warn "Could not save the connect details in configmap/$AUTOMATION_STATE_CM; a failed run will need a new command"
  # Local record used by --uninstall to find the stack; no secrets.
  local dir="$HOME/.xamops"
  mkdir -p "$dir" 2>/dev/null && {
    printf 'CLUSTER_NAME=%s\nREGION=%s\nIAM_STACK_NAME=%s\n' "$CLUSTER_NAME" "$REGION" "$IAM_STACK_NAME" \
      > "$dir/onboarding-$CLUSTER_NAME.env"
    chmod 600 "$dir/onboarding-$CLUSTER_NAME.env" 2>/dev/null
  }
  ok "automation key stored in secret/xamops-automation-secret (never printed)"
}

# Creates the stack with the write role, or adds it to the stack the read-only connect made. A new
# stack gets every parameter; an existing one keeps its identity mode, OIDC settings and read role,
# and only gains EnableAutomation, NodeRemoval and the manifest hash the user consented to.
deploy_write_role() {
  step "Automation IAM role (CloudFormation stack $IAM_STACK_NAME)"
  local want_cluster want_hash want_removal want_read
  want_cluster="$(jq -r '.iam.parameters.ClusterName // empty' "$EXCHANGE_FILE")"
  want_hash="$(jq -r '.iam.parameters.PermissionManifestHash // empty' "$EXCHANGE_FILE")"
  want_removal="$(jq -r '.iam.parameters.NodeRemoval // "false"' "$EXCHANGE_FILE")"
  want_read="$(jq -r '.iam.parameters.CreateReadRole // "false"' "$EXCHANGE_FILE")"
  if [ -n "$want_cluster" ] && [ "$want_cluster" != "$CLUSTER_NAME" ]; then
    die_code 3 "XamOps returned IAM parameters for '$want_cluster', not '$CLUSTER_NAME'. Nothing was deployed."
  fi
  [ "$want_removal" = true ] || want_removal=false
  [ "$want_read" = true ] || want_read=false
  if [ "$DRY_RUN" != true ]; then
    printf '%s' "$want_hash" | grep -Eq '^[0-9a-f]{64}$' \
      || die_code 3 "XamOps didn't return a valid permission manifest hash. Get a new command and re-run."
  fi

  check_stack "$IAM_STACK_NAME"
  local -a params=("EnableAutomation=true" "NodeRemoval=$want_removal" "PermissionManifestHash=$want_hash")
  if [ "$STACK_STATUS" = "NONE" ]; then
    IDENTITY_MODE="$DETECTED_IDENTITY_MODE"
    params+=("ClusterName=$CLUSTER_NAME" "IdentityMode=$IDENTITY_MODE" "CreateReadRole=$want_read")
    if [ "$IDENTITY_MODE" = "IRSA" ]; then
      params+=("OidcProviderArn=$OIDC_PROVIDER_ARN" "OidcIssuerHostPath=$OIDC_ISSUER_HOST_PATH")
    fi
  else
    IDENTITY_MODE="$STACK_MODE"
    info "stack exists ($STACK_STATUS, $IDENTITY_MODE); adding the automation role and keeping its other settings"
  fi
  if [ "$want_removal" = true ]; then
    info "node removal ON in the role: it may terminate instances in this cluster's managed nodegroups (the agent still starts in simulate mode)"
  else
    info "node removal off: the automation role gets no AWS permissions; it only identifies the agent"
  fi

  fetch_iam_template
  cfn_deploy "$IAM_STACK_NAME" "${params[@]}"
  if [ "$DRY_RUN" = true ]; then
    WRITE_ROLE_ARN="arn:aws:iam::${CLOUD_ACCOUNT_ID}:role/xamops/<write-role>"
    return 0
  fi
  WRITE_ROLE_ARN="$(stack_output "$IAM_STACK_NAME" WriteRoleArn)"
  READ_ROLE_ARN="$(stack_output "$IAM_STACK_NAME" ReadRoleArn)"
  [ -n "$WRITE_ROLE_ARN" ] || die_code 3 "Stack $IAM_STACK_NAME deployed but has no WriteRoleArn output"
  ok "automation role ${WRITE_ROLE_ARN##*/} ($IDENTITY_MODE)"
}

# The automation agent's image: what XamOps pinned in the exchange, else the one baked into this
# script when it was served. A moving tag (:latest, or none) is refused.
automation_image() {
  local image image_marker
  image="$(jq -r '.images.automation // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  image_marker="__AUTOMATION""_IMAGE__"
  if [ -z "$image" ]; then
    image="$AUTOMATION_IMAGE"
    case "$image" in *"$image_marker"*) image="$DEFAULT_AUTOMATION_IMAGE" ;; esac
  fi
  case "$image" in
    *@sha256:*) : ;;
    *:latest|"") die_code 4 "Refusing automation image '$image': pin a version, not :latest" ;;
    */*:*) : ;;
    *) die_code 4 "Refusing automation image '$image': it has no tag" ;;
  esac
  printf '%s' "$image"
}

# Install the automation agent INERT: the served RBAC and NetworkPolicy, then a ConfigMap built from
# the exchange's agentEnv with DRY_RUN=true and ENABLE_CONSOLIDATION=false forced, then the
# Deployment. The data agent is not touched.
install_automation() {
  step "Installing the automation agent (simulate mode: DRY_RUN=true, consolidation off)"
  # The sentinels are assembled from pieces so the server's literal marker substitution never
  # rewrites these guards — only the heredoc bodies above carry the bare marker.
  local rbac_marker netpol_marker image
  rbac_marker="__AUTOMATION""_RBAC__"
  netpol_marker="__AUTOMATION""_NETPOL__"
  case "$AUTOMATION_RBAC_MANIFEST" in
    *"$rbac_marker"*) die_code 3 "Automation RBAC was not substituted — run the script served from XamOps, not a bare copy" ;;
  esac
  case "$AUTOMATION_NETPOL_MANIFEST" in
    *"$netpol_marker"*) die_code 3 "Automation NetworkPolicy was not substituted — run the script served from XamOps" ;;
  esac
  image="$(automation_image)" || exit $?

  apply_manifest "xamops-automation-rbac" <<EOF || { run_tail; die_code 4 "Could not apply the automation RBAC"; }
$AUTOMATION_RBAC_MANIFEST
EOF
  apply_manifest "xamops-automation-netpol" <<EOF || { run_tail; die_code 4 "Could not apply the automation NetworkPolicy"; }
$AUTOMATION_NETPOL_MANIFEST
EOF
  if [ "$IDENTITY_MODE" = "IRSA" ]; then
    run kubectl -n xamops-system annotate serviceaccount xamops-automation \
      "eks.amazonaws.com/role-arn=$WRITE_ROLE_ARN" --overwrite \
      || { run_tail; die_code 4 "Could not annotate serviceaccount/xamops-automation for IRSA"; }
  fi

  # agentEnv first, then the cluster facts, then the two values onboarding never lets go.
  local data
  data="$(jq -r --arg c "$CLUSTER_NAME" --arg a "$CLOUD_ACCOUNT_ID" --arg s "$XAMOPS_SERVER_URL" \
                --arg r "$REGION" --arg im "${IDENTITY_MODE:-PodIdentity}" '
    (.agentEnv // {}) + {
      CLUSTER_NAME: $c, CLOUD_ACCOUNT_ID: $a, XAMOPS_SERVER_URL: $s, AWS_REGION: $r, IDENTITY_MODE: $im,
      PROMETHEUS_URL: "http://prometheus-server.monitoring.svc.cluster.local:80",
      ENABLE_LEADER_ELECTION: "true" }
    + { DRY_RUN: "true", ENABLE_CONSOLIDATION: "false" }
    | to_entries[] | select(.key | test("^[A-Z][A-Z0-9_]*$"))
    | "  \(.key): \(.value | tostring | tojson)"' "$EXCHANGE_FILE")" \
    || die_code 4 "Could not read the automation settings from the exchange"
  local revision
  revision="$(printf '%s|%s|%s' "$data" "$image" "$STACK_VERSION" | cksum | cut -d' ' -f1)"

  apply_manifest "xamops-automation-config" <<EOF || { run_tail; die_code 4 "Could not apply the automation ConfigMap"; }
apiVersion: v1
kind: ConfigMap
metadata:
  name: xamops-automation-config
  namespace: xamops-system
  labels:
    app: xamops-automation
data:
$data
EOF

  # One replica: leader election still runs, and a small cluster can't strand a second pod that the
  # canonical manifest's required anti-affinity would leave Pending.
  apply_manifest "xamops-automation-deployment" <<EOF || { run_tail; die_code 4 "Could not apply the automation Deployment"; }
apiVersion: apps/v1
kind: Deployment
metadata:
  name: xamops-automation
  namespace: xamops-system
  labels:
    app: xamops-automation
    app.kubernetes.io/component: automation
    xamops.io/stack-version: "$STACK_VERSION"
spec:
  replicas: 1
  selector:
    matchLabels:
      app: xamops-automation
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxUnavailable: 0
      maxSurge: 1
  template:
    metadata:
      labels:
        app: xamops-automation
        app.kubernetes.io/component: automation
      annotations:
        xamops.io/config-revision: "$revision"
    spec:
      serviceAccountName: xamops-automation
      terminationGracePeriodSeconds: 60
      securityContext:
        runAsNonRoot: true
        runAsUser: 65534
        runAsGroup: 65534
        fsGroup: 65534
      containers:
        - name: automation
          image: $image
          imagePullPolicy: IfNotPresent
          ports:
            - name: health
              containerPort: 8081
              protocol: TCP
            - name: metrics
              containerPort: 9090
              protocol: TCP
          livenessProbe:
            httpGet:
              path: /healthz
              port: health
            initialDelaySeconds: 15
            periodSeconds: 30
            failureThreshold: 3
          readinessProbe:
            httpGet:
              path: /readyz
              port: health
            initialDelaySeconds: 10
            periodSeconds: 15
          envFrom:
            - configMapRef:
                name: xamops-automation-config
            - secretRef:
                name: xamops-automation-secret
          env:
            - name: POD_NAMESPACE
              valueFrom:
                fieldRef:
                  fieldPath: metadata.namespace
            - name: POD_NAME
              valueFrom:
                fieldRef:
                  fieldPath: metadata.name
            - name: NODE_NAME
              valueFrom:
                fieldRef:
                  fieldPath: spec.nodeName
          resources:
            requests:
              cpu: 50m
              memory: 512Mi
            limits:
              cpu: 500m
              memory: 1Gi
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities:
              drop: ["ALL"]
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir: {}
      affinity:
        nodeAffinity:
          requiredDuringSchedulingIgnoredDuringExecution:
            nodeSelectorTerms:
              - matchExpressions:
                  - key: xamops.io/capacity
                    operator: NotIn
                    values: ["spot"]
      tolerations:
        - key: CriticalAddonsOnly
          operator: Exists
        - key: node.kubernetes.io/unschedulable
          operator: Exists
          effect: NoSchedule
EOF
  ok "automation agent applied (image $image)"
}

# Tell XamOps the write role, with the automation key. XamOps needs it to check the agent's
# reported identity, so this runs before verify_automation. Best effort.
report_automation() {
  step "Reporting the automation setup to XamOps"
  if [ "$DRY_RUN" = true ]; then dim "dry-run: would POST /api/v1/agent/connect/report"; return 0; fi
  local body="$NOTES_DIR/report.json" code hash
  hash="$(jq -r '.iam.parameters.PermissionManifestHash // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  jq -n --arg c "$CLUSTER_NAME" --arg a "$CLOUD_ACCOUNT_ID" --arg sn "$IAM_STACK_NAME" \
        --arg im "${IDENTITY_MODE:-PodIdentity}" --arg wr "$WRITE_ROLE_ARN" --arg h "$hash" \
    '{clusterName:$c, cloudAccountId:$a, phase:"AUTOMATION", result:"SUCCEEDED", failures:[],
      iam:{stackName:$sn, identityMode:$im, writeRoleArn:$wr, permissionManifestHash:$h}}' > "$body"
  code="$(phase2_http_code POST /api/v1/agent/connect/report "$AUTOMATION_KEY" "$body" /dev/null)"
  case "$code" in
    200) ok "XamOps has the automation role" ;;
    *)   warn "Could not report the automation role to XamOps (HTTP $code). Re-run the same command to retry; until then XamOps can't verify the agent's identity." ;;
  esac
}

# The pod is Ready, still in simulate mode, runs as the write role (not the node role or nothing),
# and the data agent was not changed.
verify_automation() {
  step "Verifying the automation agent"
  if [ "$DRY_RUN" = true ]; then dim "skipped under --dry-run"; return 0; fi
  if [ "$SKIP_VERIFY" = true ]; then dim "skipped (--skip-verify)"; return 0; fi

  if kubectl -n xamops-system rollout status deploy/xamops-automation --timeout=180s >/dev/null 2>&1; then
    ok "automation pod ready"
  else
    fail "automation pod did not become ready — kubectl -n xamops-system describe pod -l app=xamops-automation"
  fi

  local dry
  dry="$(kubectl -n xamops-system get configmap xamops-automation-config -o jsonpath='{.data.DRY_RUN}' 2>/dev/null)"
  if [ "$dry" = "true" ]; then ok "simulate mode (DRY_RUN=true)"; else fail "DRY_RUN is '$dry', expected true"; fi

  local gen
  gen="$(kubectl -n xamops-system get deploy xamops-agent -o jsonpath='{.metadata.generation}' 2>/dev/null)"
  if [ -n "$DATA_AGENT_GENERATION" ] && [ "$gen" != "$DATA_AGENT_GENERATION" ]; then
    fail "the data agent's Deployment changed during this run (generation $DATA_AGENT_GENERATION → $gen)"
  fi

  local waited=0 line="" arn want
  while [ "$waited" -lt 90 ]; do
    line="$(kubectl -n xamops-system logs deploy/xamops-automation --tail=400 2>/dev/null | grep -m1 'aws identity: ')"
    [ -n "$line" ] && break
    sleep 5
    waited=$((waited + 5))
  done
  arn="${line##*aws identity: }"
  want="${WRITE_ROLE_ARN##*/}"
  if [ -z "$line" ]; then
    printf '\n   %sThe automation agent never logged its AWS identity.%s\n' "$C_BOLD" "$C_RESET"
    if [ "$IDENTITY_MODE" = "IRSA" ]; then
      printf '   Check the eks.amazonaws.com/role-arn annotation on serviceaccount/xamops-automation and\n'
      printf '   the cluster'"'"'s IAM OIDC provider, then re-run the same command.\n'
    else
      printf '   Check that the eks-pod-identity-agent add-on is ACTIVE and that NetworkPolicy allows egress\n'
      printf '   to 169.254.170.23:80 (xamops-automation-netpol, or any default-deny policy), then re-run.\n'
    fi
    printf '   Nothing is switched on: without a verified identity XamOps keeps automation closed.\n'
    die_code 4 "Automation identity not seen within 90s"
  fi
  case "$arn" in
    *":assumed-role/$want/"*) ok "automation runs as ${want} ($IDENTITY_MODE)" ;;
    *)
      printf '\n   The agent runs as %s, not the role %s.\n' "$arn" "$want"
      printf '   That usually means the pod fell back to the node role: the association or annotation is\n'
      printf '   missing. XamOps keeps automation closed until they match. Fix it and re-run the same command.\n'
      die_code 4 "Automation identity mismatch" ;;
  esac
}

# --phase automation --rotate-key automation: swap the automation key and restart the agent.
rotate_automation_key() {
  step "Rotating the automation key"
  if [ "$DRY_RUN" != true ] && ! kubectl -n xamops-system get deploy xamops-automation >/dev/null 2>&1; then
    die_code 2 "No XamOps automation agent in this cluster; the rotate token was not used."
  fi
  exchange_automation_token stop
  if [ "$DRY_RUN" = true ]; then dim "dry-run: would replace secret/xamops-automation-secret and restart deploy/xamops-automation"; return 0; fi
  printf '%s\n' "apiVersion: v1
kind: Secret
metadata:
  name: xamops-automation-secret
  namespace: xamops-system
type: Opaque
stringData:
  XAMOPS_API_KEY: \"$AUTOMATION_KEY\"
  XAMOPS_SERVER_URL: \"$XAMOPS_SERVER_URL\"" | kubectl apply -f - >/dev/null 2>&1 \
    || die_code 4 "Could not write the new key to secret/xamops-automation-secret. The old key keeps working until you revoke it in XamOps."
  kubectl -n xamops-system rollout restart deploy/xamops-automation >/dev/null 2>&1 || true
  if kubectl -n xamops-system rollout status deploy/xamops-automation --timeout=180s >/dev/null 2>&1; then
    ok "automation agent restarted with the new key"
  else
    fail "automation agent did not become ready after the key change"
  fi
}

# Disable automation: remove the automation agent's objects and take the write role out of the
# stack. The read role and the data agent stay. Also the token --uninstall path. Only removes.
disable_automation_cluster() {
  step "Removing the automation agent"
  if [ -z "$IAM_STACK_NAME" ]; then
    local state="$HOME/.xamops/onboarding-$CLUSTER_NAME.env" saved=""
    [ -f "$state" ] && saved="$(sed -n 's/^IAM_STACK_NAME=//p' "$state" | head -1)"
    IAM_STACK_NAME="${saved:-xamops-cluster-$CLUSTER_NAME}"
  fi
  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: would delete the xamops-automation objects (keeping configmap/xamops-automation-state)"
    dim "dry-run: would remove the write role from stack $IAM_STACK_NAME, or delete the stack if it has no read role"
    return 0
  fi
  run kubectl -n xamops-system delete \
    deployment/xamops-automation configmap/xamops-automation-config secret/xamops-automation-secret \
    networkpolicy/xamops-automation-netpol poddisruptionbudget/xamops-automation-pdb \
    role/xamops-automation-state rolebinding/xamops-automation-state serviceaccount/xamops-automation \
    "configmap/$AUTOMATION_STATE_CM" --ignore-not-found \
    || { run_tail; fail "could not delete every automation object in xamops-system"; }
  run kubectl delete clusterrole/xamops-automation clusterrolebinding/xamops-automation --ignore-not-found \
    || { run_tail; fail "could not delete the automation ClusterRole/ClusterRoleBinding"; }
  if kubectl -n xamops-system get configmap xamops-automation-state >/dev/null 2>&1; then
    info "kept configmap/xamops-automation-state (the automation ledger, a record of what it did)"
  fi
  ok "automation agent removed; the data agent was not touched"

  check_stack "$IAM_STACK_NAME"
  if [ "$STACK_STATUS" = "NONE" ]; then
    info "no IAM stack $IAM_STACK_NAME to change"
    return 0
  fi
  if [ "$(stack_parameter "$IAM_STACK_NAME" CreateReadRole)" = "true" ]; then
    # Keep everything else, including the read role the data agent uses.
    local -a args=()
    local key
    while IFS= read -r key; do
      [ -n "$key" ] || continue
      case "$key" in
        EnableAutomation|NodeRemoval) args+=("ParameterKey=$key,ParameterValue=false") ;;
        *) args+=("ParameterKey=$key,UsePreviousValue=true") ;;
      esac
    done < <(aws cloudformation describe-stacks --region "$REGION" --stack-name "$IAM_STACK_NAME" \
             --query 'Stacks[0].Parameters[].ParameterKey' --output text 2>/dev/null | tr '\t' '\n')
    [ ${#args[@]} -gt 0 ] || die_code 3 "Could not read the parameters of stack $IAM_STACK_NAME"
    : > "$RUN_LOG"
    if aws cloudformation update-stack --region "$REGION" --stack-name "$IAM_STACK_NAME" \
         --use-previous-template --capabilities CAPABILITY_IAM --parameters "${args[@]}" >"$RUN_LOG" 2>&1; then
      aws cloudformation wait stack-update-complete --region "$REGION" --stack-name "$IAM_STACK_NAME" \
        || die_code 3 "Stack $IAM_STACK_NAME did not finish updating; check its events in CloudFormation"
      ok "write role removed from $IAM_STACK_NAME; the read role stays"
    elif grep -q 'No updates are to be performed' "$RUN_LOG"; then
      ok "stack $IAM_STACK_NAME already has no write role"
    else
      run_tail
      die_code 3 "Could not update stack $IAM_STACK_NAME"
    fi
  else
    # Without the read role the stack would have no resources, which CloudFormation rejects.
    : > "$RUN_LOG"
    aws cloudformation delete-stack --region "$REGION" --stack-name "$IAM_STACK_NAME" >"$RUN_LOG" 2>&1 \
      || { run_tail; die_code 3 "Could not delete stack $IAM_STACK_NAME"; }
    aws cloudformation wait stack-delete-complete --region "$REGION" --stack-name "$IAM_STACK_NAME" \
      || die_code 3 "Stack $IAM_STACK_NAME did not finish deleting; check its events in CloudFormation"
    ok "stack $IAM_STACK_NAME deleted (it held only the write role)"
  fi
}

# The phase-2 entry point, run instead of onboard_cluster for --phase automation.
run_phase2() {
  [ "$PROVIDER" = "eks" ] || die_code 2 "The automation flow is EKS-only (--provider eks)"
  [ -n "$CLUSTER_NAME" ] || die_code 2 "--cluster is required with --connect-token"
  CURRENT_CLUSTER="$CLUSTER_NAME"
  connect_cluster "$CLUSTER_NAME" ""

  if [ "$UNINSTALL_AUTOMATION" = true ]; then
    disable_automation_cluster
    return 0
  fi
  if [ "$ROTATE_KEY" = true ]; then
    rotate_automation_key
    return 0
  fi

  # Checks that change nothing, so a failure leaves the token unused.
  step "Enable automation — checks"
  require_data_agent
  detect_node_scaler
  detect_identity_mode
  IAM_STACK_NAME="xamops-cluster-$CLUSTER_NAME"
  check_stack "$IAM_STACK_NAME"
  if [ "$STACK_STATUS" = "NONE" ]; then
    [ "$DETECTED_IDENTITY_MODE" != "NONE" ] \
      || identity_unavailable "the token wasn't used; it lasts 10 minutes, so get a new command if it has expired" \
           "The automation agent's IAM role"
  elif [ "$STACK_MODE" = "PodIdentity" ] && [ "$DETECTED_IDENTITY_MODE" != "PodIdentity" ]; then
    identity_unavailable "the token wasn't used" "This cluster's XamOps stack uses Pod Identity, and the agent"
  fi

  exchange_automation_token resume
  apply_automation_instructions
  save_automation_state
  deploy_write_role
  install_automation
  report_automation
  verify_automation
  ok "automation installed for $CLUSTER_NAME in simulate mode; nothing acts until you switch features on in XamOps"
}

# --phase read-only with no token and no --api-key: the command Disable automation shows.
run_disable_automation() {
  [ "$PROVIDER" = "eks" ] || die_code 2 "Disable automation is for EKS clusters (--provider eks)"
  [ -n "$CLUSTER_NAME" ] || die_code 2 "--cluster is required"
  CURRENT_CLUSTER="$CLUSTER_NAME"
  connect_cluster "$CLUSTER_NAME" ""
  if [ "$DRY_RUN" != true ] && ! kubectl -n xamops-system get deploy xamops-automation >/dev/null 2>&1 \
     && [ "$(aws cloudformation describe-stacks --region "$REGION" --stack-name "xamops-cluster-$CLUSTER_NAME" \
             --query 'Stacks[0].StackStatus' --output text 2>/dev/null)" = "" ]; then
    ok "nothing to remove: no automation agent and no automation stack on $CLUSTER_NAME"
    return 0
  fi
  disable_automation_cluster
}

# ─── Read-only connect (connect token) ──────────────────────────────────────────────────────
# The same install as --api-key, with the key obtained by exchanging the token and, when the user
# asked for it, a read-only IAM role (eks:ListNodegroups + eks:DescribeNodegroup on this cluster
# only) bound to xamops-agent-sa. Everything that can fail without changing anything runs before
# the exchange, because a token is single-use and lives ten minutes.

# How pods in this cluster can get AWS credentials. Pod Identity when its agent runs, else IRSA
# when the cluster's OIDC issuer is registered in IAM, else NONE. Read-only calls only.
detect_identity_mode() {
  DETECTED_IDENTITY_MODE="NONE"
  OIDC_PROVIDER_ARN=""
  OIDC_ISSUER_HOST_PATH=""
  if [ "$DRY_RUN" = true ]; then
    DETECTED_IDENTITY_MODE="PodIdentity"
    dim "dry-run: assuming the EKS Pod Identity agent is running"
    return 0
  fi

  local addon ready
  addon="$(aws eks describe-addon --region "$REGION" --cluster-name "$CLUSTER_NAME" \
           --addon-name eks-pod-identity-agent --query 'addon.status' --output text 2>/dev/null)"
  ready="$(kubectl -n kube-system get daemonset eks-pod-identity-agent \
           -o jsonpath='{.status.numberReady}' 2>/dev/null)"
  if [ "$addon" = "ACTIVE" ] || [ "${ready:-0}" -gt 0 ] 2>/dev/null; then
    DETECTED_IDENTITY_MODE="PodIdentity"
    ok "pod credentials: EKS Pod Identity agent is running"
    return 0
  fi

  local issuer host arn
  issuer="$(aws eks describe-cluster --region "$REGION" --name "$CLUSTER_NAME" \
            --query 'cluster.identity.oidc.issuer' --output text 2>/dev/null)"
  host="${issuer#https://}"
  if [ -n "$host" ] && [ "$host" != "None" ]; then
    arn="$(aws iam list-open-id-connect-providers \
           --query "OpenIDConnectProviderList[?ends_with(Arn, '/${host}')].Arn | [0]" \
           --output text 2>/dev/null)"
    if [ -n "$arn" ] && [ "$arn" != "None" ]; then
      DETECTED_IDENTITY_MODE="IRSA"
      OIDC_PROVIDER_ARN="$arn"
      OIDC_ISSUER_HOST_PATH="$host"
      ok "pod credentials: IRSA through the cluster's IAM OIDC provider (no Pod Identity agent)"
      return 0
    fi
  fi
  info "pod credentials: neither the EKS Pod Identity agent nor an IAM OIDC provider is set up"
}

# Stops before the read role is attempted on a cluster that couldn't use it.
identity_unavailable() {
  local token_state="$1" what="${2:-The read-only IAM role}"
  printf '\n   %s%s needs a way for the agent pod to get AWS credentials.%s\n' "$C_BOLD" "$what" "$C_RESET"
  printf '   Set up one of these, then re-run the same command (%s):\n\n' "$token_state"
  cat <<EOF
     # EKS Pod Identity agent (an AWS-managed add-on, a DaemonSet in kube-system)
     aws eks create-addon --region $REGION --cluster-name $CLUSTER_NAME --addon-name eks-pod-identity-agent
     aws eks wait addon-active --region $REGION --cluster-name $CLUSTER_NAME --addon-name eks-pod-identity-agent

     # or register the cluster's OIDC issuer in IAM, for IRSA
     eksctl utils associate-iam-oidc-provider --region $REGION --cluster $CLUSTER_NAME --approve

EOF
  if [ -z "${2:-}" ]; then
    printf '   Or connect without the role: in XamOps, open Connect again with "Create the read-only IAM\n'
    printf '   role" unticked. Cost and workload data do not need it; node group details do.\n'
  fi
  die_code 4 "No pod identity mechanism on $CLUSTER_NAME (needed by: $what)"
}

# Keeps the exchanged key and the non-secret instructions in the cluster straight away, so a run
# that fails later (a Helm timeout, CloudFormation) can be finished by re-running the same command:
# the token is spent by then, and this is where the re-run picks the key up.
save_connect_state() {
  if ! apply_manifest "namespace/xamops-system" <<EOF
apiVersion: v1
kind: Namespace
metadata:
  name: xamops-system
  labels:
    app.kubernetes.io/managed-by: xamops-installer
    xamops.io/stack-version: "$STACK_VERSION"
EOF
  then
    run_tail
    die_code 4 "Could not create namespace xamops-system"
  fi
  if [ "$DRY_RUN" = true ]; then
    printf '   %s$ kubectl apply -f -   # xamops-agent-secret (exchanged key redacted)%s\n' "$C_DIM" "$C_RESET"
    return 0
  fi
  printf '%s\n' "apiVersion: v1
kind: Secret
metadata:
  name: xamops-agent-secret
  namespace: xamops-system
type: Opaque
stringData:
  XAMOPS_API_KEY: \"$XAMOPS_API_KEY\"" | kubectl apply -f - >/dev/null 2>&1 \
    || die_code 4 "Could not store the agent key in xamops-system. Check that you can create Secrets there, then re-run."
  local plain="$NOTES_DIR/connect-plain.json"
  jq 'del(.agentKey)' "$EXCHANGE_FILE" > "$plain" 2>/dev/null || printf '{}' > "$plain"
  kubectl -n xamops-system create configmap xamops-onboarding --from-file=exchange.json="$plain" \
      --dry-run=client -o yaml 2>/dev/null | kubectl apply -f - >/dev/null 2>&1 \
    || warn "Could not save the connect details in configmap/xamops-onboarding; a failed run will need a new command"
  ok "agent key stored in secret/xamops-agent-secret (never printed)"
}

# Re-run after the token was spent: carry on with the key this cluster already holds.
resume_read_only() {
  local key cm_cluster
  key="$(kubectl -n xamops-system get secret xamops-agent-secret \
         -o jsonpath='{.data.XAMOPS_API_KEY}' 2>/dev/null | base64 -d 2>/dev/null)"
  cm_cluster="$(kubectl -n xamops-system get configmap xamops-agent-config \
                -o jsonpath='{.data.CLUSTER_NAME}' 2>/dev/null)"
  if [ -z "$key" ] || { [ -n "$cm_cluster" ] && [ "$cm_cluster" != "$CLUSTER_NAME" ]; }; then
    die_code 2 "This connect token was already used. In XamOps, open CloudK8s → Connect cluster for a new command and run that."
  fi
  warn "connect token already used; continuing with the agent key already in this cluster"
  XAMOPS_API_KEY="$key"
  kubectl -n xamops-system get configmap xamops-onboarding \
    -o jsonpath='{.data.exchange\.json}' > "$EXCHANGE_FILE" 2>/dev/null || true
  [ -s "$EXCHANGE_FILE" ] || printf '{}' > "$EXCHANGE_FILE"
}

# POST /connect/exchange with phase READ_ONLY. $1=resume: on TOKEN_USED, continue with the key
# already in the cluster (connect); anything else stops (rotation must not reuse the old key).
exchange_read_only_token() {
  local on_used="$1"
  step "Exchanging the connect token"
  EXCHANGE_FILE="$NOTES_DIR/exchange.json"

  if [ "$DRY_RUN" = true ]; then
    dim "dry-run: would POST /api/v1/agent/connect/exchange with token ${CONNECT_TOKEN:0:12}… (phase READ_ONLY)"
    XAMOPS_API_KEY="<exchanged-key>"
    if [ "$CREATE_IAM" = true ]; then
      printf '{"iam":{"required":true,"stackName":"xamops-cluster-%s","parameters":{"ClusterName":"%s","IdentityMode":"%s","CreateReadRole":"true","PermissionManifestHash":"%s"}},"agentEnv":{"COLLECTOR_CLOUD_NODEGROUPS":"true"}}' \
        "$CLUSTER_NAME" "$CLUSTER_NAME" "$DETECTED_IDENTITY_MODE" "<from-exchange>" > "$EXCHANGE_FILE"
    else
      printf '{"iam":{"required":false},"agentEnv":{"COLLECTOR_CLOUD_NODEGROUPS":"false"}}' > "$EXCHANGE_FILE"
    fi
    return 0
  fi

  local req="$NOTES_DIR/exchange-request.json" code
  jq -n --arg c "$CLUSTER_NAME" --arg a "$CLOUD_ACCOUNT_ID" --arg r "$REGION" \
        --arg v "$STACK_VERSION" --arg im "$DETECTED_IDENTITY_MODE" \
    '{clusterName:$c, cloudAccountId:$a, region:$r, phase:"READ_ONLY", installerVersion:$v,
      detected:{identityMode:(if $im == "NONE" then null else $im end)}}' > "$req"
  code="$(phase2_http_code POST /api/v1/agent/connect/exchange "$CONNECT_TOKEN" "$req" "$EXCHANGE_FILE")"

  local err msg
  err="$(jq -r '.error // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  msg="$(jq -r '.message // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  case "$code:$err" in
    200:*) : ;;
    409:TOKEN_USED)
      if [ "$on_used" = resume ]; then resume_read_only; return 0; fi
      die_code 2 "This connect token was already used. Get a new command from XamOps." ;;
    409:CLUSTER_MISMATCH)
      die_code 2 "This token is for a different cluster than '$CLUSTER_NAME'. Run the command XamOps gave for this cluster." ;;
    409:ACCOUNT_MISMATCH)
      die_code 2 "This token is for a different AWS account than $CLOUD_ACCOUNT_ID (the account your AWS credentials are for). Sign in to the cluster's account and re-run." ;;
    409:PHASE_MISMATCH)
      die_code 2 "This token isn't a read-only connect token. Run the command exactly as XamOps rendered it." ;;
    401:*) die_code 2 "XamOps didn't recognise the connect token. Get a new command from XamOps." ;;
    410:*) die_code 2 "The connect token has expired or was replaced (tokens last 10 minutes). Get a new command from XamOps." ;;
    429:*) die_code 2 "XamOps is rate-limiting connect requests from this address. Wait a minute and re-run; the token was not used." ;;
    000:*) die_code 2 "Could not reach $XAMOPS_SERVER_URL. The token was not used; check the network and re-run." ;;
    *)     die_code 2 "Token exchange failed (HTTP $code${err:+, $err}${msg:+: $msg}). The token was not used unless XamOps says otherwise; re-run, or get a new command." ;;
  esac

  # Not a resume: the answer holds the key.
  if [ "$err" != "TOKEN_USED" ]; then
    XAMOPS_API_KEY="$(jq -r '.agentKey // empty' "$EXCHANGE_FILE")"
    [ -n "$XAMOPS_API_KEY" ] || die_code 2 "The exchange succeeded but returned no agent key. Get a new command from XamOps."
    ok "token exchanged for this cluster's data-agent key (kept out of the output)"
  fi
}

# Reads the non-secret half of the exchange into the variables the install steps use.
apply_connect_instructions() {
  IAM_REQUIRED="$(jq -r '.iam.required // false' "$EXCHANGE_FILE" 2>/dev/null)"
  [ "$IAM_REQUIRED" = true ] || IAM_REQUIRED=false
  COLLECTOR_CLOUD_NODEGROUPS="$(jq -r '.agentEnv.COLLECTOR_CLOUD_NODEGROUPS // "false"' "$EXCHANGE_FILE" 2>/dev/null)"
  [ "$COLLECTOR_CLOUD_NODEGROUPS" = true ] || COLLECTOR_CLOUD_NODEGROUPS=false
  TEMPLATE_SHA256="$(jq -r '.iam.templateSha256 // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  IAM_STACK_NAME="$(jq -r '.iam.stackName // empty' "$EXCHANGE_FILE" 2>/dev/null)"
  [ -n "$IAM_STACK_NAME" ] || IAM_STACK_NAME="xamops-cluster-$CLUSTER_NAME"
  if [ "$IAM_REQUIRED" = true ]; then
    info "XamOps asked for the read-only IAM role (stack $IAM_STACK_NAME)"
  elif [ "$CREATE_IAM" = true ]; then
    warn "The command asked for the IAM role but XamOps issued this token without it; continuing without the role"
  fi
}

# Create the stack with the read role, or add the role to the stack automation already made.
# Only the read role is ever requested here: a new stack takes the template's defaults for
# EnableAutomation/NodeRemoval (false), and an existing one keeps every value it already has
# except CreateReadRole, so re-connecting never changes automation's identity or permissions.
deploy_read_role() {
  step "Read-only IAM role (CloudFormation stack $IAM_STACK_NAME)"
  local want_cluster want_hash want_mode
  want_cluster="$(jq -r '.iam.parameters.ClusterName // empty' "$EXCHANGE_FILE")"
  want_hash="$(jq -r '.iam.parameters.PermissionManifestHash // empty' "$EXCHANGE_FILE")"
  want_mode="$(jq -r '.iam.parameters.IdentityMode // empty' "$EXCHANGE_FILE")"
  if [ -n "$want_cluster" ] && [ "$want_cluster" != "$CLUSTER_NAME" ]; then
    die_code 3 "XamOps returned IAM parameters for '$want_cluster', not '$CLUSTER_NAME'. Nothing was deployed."
  fi

  local status existing_mode
  if [ "$DRY_RUN" = true ]; then
    status="NONE"
  else
    status="$(aws cloudformation describe-stacks --region "$REGION" --stack-name "$IAM_STACK_NAME" \
              --query 'Stacks[0].StackStatus' --output text 2>/dev/null)"
    [ -n "$status" ] && [ "$status" != "None" ] || status="NONE"
  fi
  case "$status" in
    ROLLBACK_COMPLETE)
      printf '\n   An earlier attempt to create %s failed and left an empty stack that\n' "$IAM_STACK_NAME"
      printf '   CloudFormation will not update. Delete it, then re-run the same command:\n\n'
      printf '     aws cloudformation delete-stack --region %s --stack-name %s\n' "$REGION" "$IAM_STACK_NAME"
      printf '     aws cloudformation wait stack-delete-complete --region %s --stack-name %s\n\n' "$REGION" "$IAM_STACK_NAME"
      die_code 3 "Stack $IAM_STACK_NAME is in ROLLBACK_COMPLETE" ;;
    *_IN_PROGRESS)
      die_code 3 "Stack $IAM_STACK_NAME is busy ($status). Wait for it to finish, then re-run." ;;
  esac

  local -a params=("CreateReadRole=true")
  if [ "$status" = "NONE" ]; then
    # What this cluster actually has decides the mode; XamOps only echoes the detection back.
    [ "$DETECTED_IDENTITY_MODE" != "NONE" ] \
      || identity_unavailable "the token is already used, so after the fix get a new command from XamOps"
    IDENTITY_MODE="$DETECTED_IDENTITY_MODE"
    if [ -n "$want_mode" ] && [ "$want_mode" != "$IDENTITY_MODE" ]; then
      warn "XamOps suggested IdentityMode=$want_mode; using $IDENTITY_MODE, which is what this cluster has"
    fi
    [ -n "$want_hash" ] || die_code 3 "XamOps didn't return the permission manifest hash for the IAM stack. Get a new command and re-run."
    params+=("ClusterName=$CLUSTER_NAME" "IdentityMode=$IDENTITY_MODE" "PermissionManifestHash=$want_hash")
    if [ "$IDENTITY_MODE" = "IRSA" ]; then
      [ -n "$OIDC_PROVIDER_ARN" ] || die_code 4 "IRSA was chosen but the cluster's IAM OIDC provider wasn't found"
      params+=("OidcProviderArn=$OIDC_PROVIDER_ARN" "OidcIssuerHostPath=$OIDC_ISSUER_HOST_PATH")
    fi
  else
    # The stack's identity mode wins: switching it would replace automation's role too.
    existing_mode="$(aws cloudformation describe-stacks --region "$REGION" --stack-name "$IAM_STACK_NAME" \
      --query "Stacks[0].Parameters[?ParameterKey=='IdentityMode'].ParameterValue | [0]" --output text 2>/dev/null)"
    IDENTITY_MODE="$existing_mode"
    info "stack exists ($status, $IDENTITY_MODE); adding the read role and keeping its other settings"
  fi

  fetch_iam_template

  if [ "$DRY_RUN" = true ]; then
    printf '   %s$ aws cloudformation deploy --stack-name %s --capabilities CAPABILITY_IAM --parameter-overrides%s' "$C_DIM" "$IAM_STACK_NAME" "$C_RESET"
    printf ' %q' "${params[@]}"
    printf '\n'
    return 0
  fi

  : > "$RUN_LOG"
  if ! aws cloudformation deploy \
      --region "$REGION" \
      --stack-name "$IAM_STACK_NAME" \
      --template-file "$IAM_TEMPLATE_FILE" \
      --capabilities CAPABILITY_IAM \
      --no-fail-on-empty-changeset \
      --parameter-overrides "${params[@]}" \
      --tags "xamops:cluster=$CLUSTER_NAME" "xamops:managed-by=xamops-onboarding" \
      >"$RUN_LOG" 2>&1; then
    run_tail
    aws cloudformation describe-stack-events --region "$REGION" --stack-name "$IAM_STACK_NAME" \
      --query "StackEvents[?ends_with(ResourceStatus, '_FAILED')] | [0:10].[LogicalResourceId,ResourceStatusReason]" \
      --output text 2>/dev/null | sed 's/^/       /'
    die_code 3 "CloudFormation could not deploy $IAM_STACK_NAME. Re-running is safe once the cause above is fixed."
  fi
  READ_ROLE_ARN="$(aws cloudformation describe-stacks --region "$REGION" --stack-name "$IAM_STACK_NAME" \
    --query "Stacks[0].Outputs[?OutputKey=='ReadRoleArn'].OutputValue | [0]" --output text 2>/dev/null)"
  [ "$READ_ROLE_ARN" = "None" ] && READ_ROLE_ARN=""
  [ -n "$READ_ROLE_ARN" ] || die_code 3 "Stack $IAM_STACK_NAME deployed but has no ReadRoleArn output"
  ok "read role ${READ_ROLE_ARN##*/} ($IDENTITY_MODE)"
}

# Everything between the cluster checks and the Helm installs.
connect_read_only() {
  step "Connect token — read-only"
  # Always detected (read-only calls) so XamOps gets it in the exchange. With --create-iam, a
  # cluster that can't use the role stops here, while the token is still unused.
  detect_identity_mode
  if [ "$CREATE_IAM" = true ] && [ "$DETECTED_IDENTITY_MODE" = "NONE" ]; then
    identity_unavailable "the token wasn't used; it lasts 10 minutes, so get a new command if it has expired"
  fi

  exchange_read_only_token resume
  apply_connect_instructions
  save_connect_state

  if [ "$IAM_REQUIRED" = true ]; then
    deploy_read_role
  fi
}

# Tell XamOps how the connect went, with the key the agent will use. Best effort: the agent
# reports in by itself either way.
report_read_only() {
  step "Reporting the connection to XamOps"
  if [ "$DRY_RUN" = true ]; then dim "dry-run: would POST /api/v1/agent/connect/report"; return 0; fi
  local result="SUCCEEDED" failures="[]"
  if [ -s "$FAIL_FILE" ]; then
    result="FAILED"
    failures="$(head -c 2000 "$FAIL_FILE" | jq -Rs '[{step:"install", message:.}]' 2>/dev/null || printf '[]')"
  fi
  local body="$NOTES_DIR/report.json" code
  jq -n --arg c "$CLUSTER_NAME" --arg a "$CLOUD_ACCOUNT_ID" --arg res "$result" \
        --arg sn "$IAM_STACK_NAME" --arg im "$IDENTITY_MODE" --arg rr "$READ_ROLE_ARN" \
        --argjson f "$failures" \
    '{clusterName:$c, cloudAccountId:$a, phase:"READ_ONLY", result:$res, failures:$f}
     + (if $rr == "" then {} else {iam:{stackName:$sn, identityMode:$im, readRoleArn:$rr}} end)' > "$body"
  code="$(phase2_http_code POST /api/v1/agent/connect/report "$XAMOPS_API_KEY" "$body" /dev/null)"
  case "$code" in
    200) ok "XamOps has the result ($result${READ_ROLE_ARN:+, read role recorded})" ;;
    *)   warn "Could not report the result to XamOps (HTTP $code). The agent is installed and reports in by itself." ;;
  esac
}

# --phase read-only --rotate-key data: swap the data agent's key and restart it. No reinstall.
rotate_data_key() {
  [ -n "$CLUSTER_NAME" ] || die_code 2 "--cluster is required with --connect-token"
  CURRENT_CLUSTER="$CLUSTER_NAME"
  connect_cluster "$CLUSTER_NAME" ""
  step "Rotating the data agent key"
  if [ "$DRY_RUN" != true ] && ! kubectl -n xamops-system get deploy xamops-agent >/dev/null 2>&1; then
    die_code 2 "No XamOps data agent in this cluster. Connect it first; the rotate token was not used."
  fi
  exchange_read_only_token stop
  if [ "$DRY_RUN" = true ]; then dim "dry-run: would replace secret/xamops-agent-secret and restart deploy/xamops-agent"; return 0; fi
  printf '%s\n' "apiVersion: v1
kind: Secret
metadata:
  name: xamops-agent-secret
  namespace: xamops-system
type: Opaque
stringData:
  XAMOPS_API_KEY: \"$XAMOPS_API_KEY\"" | kubectl apply -f - >/dev/null 2>&1 \
    || die_code 4 "Could not write the new key to secret/xamops-agent-secret. The old key keeps working until you revoke it in XamOps."
  kubectl -n xamops-system rollout restart deploy/xamops-agent >/dev/null 2>&1 || true
  if kubectl -n xamops-system rollout status deploy/xamops-agent --timeout=180s >/dev/null 2>&1; then
    ok "data agent restarted with the new key"
  else
    fail "data agent did not become ready after the key change — kubectl -n xamops-system describe pod -l app=xamops-agent"
  fi
}

# ─── Per-cluster orchestration ────────────────────────────────────────────────────────────
onboard_cluster() {
  CLUSTER_NAME="$1"
  CURRENT_CLUSTER="$1"

  # The second field of a target carries whatever locates the cluster for this provider: the
  # resource group on AKS, the zone or region on GKE, and nothing on EKS (--region covers it).
  RESOURCE_GROUP=""
  if [ "$PROVIDER" = "gke" ]; then
    LOCATION="$2"
  else
    RESOURCE_GROUP="$2"
  fi

  printf '\n%s══════════════════════════════════════════════════════════════%s\n' "$C_BOLD" "$C_RESET"
  if [ "$PROVIDER" = "gke" ]; then
    printf '%s  %s  (location: %s, project: %s)%s\n' \
      "$C_BOLD" "$CLUSTER_NAME" "$LOCATION" "$PROJECT_ID" "$C_RESET"
  elif [ -n "$RESOURCE_GROUP" ]; then
    printf '%s  %s  (resource group: %s)%s\n' "$C_BOLD" "$CLUSTER_NAME" "$RESOURCE_GROUP" "$C_RESET"
  else
    printf '%s  %s  (region: %s)%s\n' "$C_BOLD" "$CLUSTER_NAME" "$REGION" "$C_RESET"
  fi
  printf '%s══════════════════════════════════════════════════════════════%s\n' "$C_BOLD" "$C_RESET"

  connect_cluster "$CLUSTER_NAME" "${RESOURCE_GROUP:-$LOCATION}"
  # Which components are installable is a property of the cluster, so it is read before anything
  # is installed rather than reacted to afterwards.
  detect_autopilot
  # Before anything is installed: Prometheus cannot start without a bindable volume, and on EKS
  # this may stop the run to ask for IAM consent.
  ensure_storage_class || return 1
  # After every check that can stop the run without changing anything, so a failed check never
  # spends the single-use token.
  if [ -n "$CONNECT_TOKEN" ]; then
    connect_read_only
  fi
  repair_legacy
  install_namespaces
  install_prometheus
  install_metrics_server
  install_falco
  install_opencost
  install_trivy
  install_kubescape
  install_agent_rbac
  install_agent_config
  install_agent
  [ "$SKIP_VERIFY" = true ] || verify
  if [ -n "$CONNECT_TOKEN" ]; then
    report_read_only
  fi
  return 0
}

# ─── Main ─────────────────────────────────────────────────────────────────────────────────
main() {
  printf '%sXamOps Kubernetes onboarding%s  (stack %s, agent %s)\n' "$C_BOLD" "$C_RESET" "$STACK_VERSION" "$AGENT_IMAGE"
  [ "$DRY_RUN" = true ] && printf '%sDRY RUN — nothing will be changed%s\n' "$C_YELLOW" "$C_RESET"

  validate_flags
  preflight

  if [ "$DISABLE_MODE" = true ]; then
    run_disable_automation
    report_context
    [ -s "$FAIL_FILE" ] && exit 1
    printf '\n   %sDone.%s\n\n' "$C_GREEN" "$C_RESET"
    exit 0
  fi

  # Rotating the data key swaps one Secret and restarts one Deployment; nothing else is installed.
  if [ -n "$CONNECT_TOKEN" ] && [ "$PHASE" = "read-only" ] && [ "$ROTATE_KEY" = true ]; then
    rotate_data_key
    report_context
    [ -s "$FAIL_FILE" ] && exit 1
    printf '\n   %sDone.%s\n\n' "$C_GREEN" "$C_RESET"
    exit 0
  fi

  # Phase 2 (automation) is a distinct flow selected by --phase automation: it does not install
  # the phase-1 stack and does not iterate clusters. It exits on its own. A read-only token runs
  # the normal install below, with the key taken from the exchange.
  if [ -n "$CONNECT_TOKEN" ] && [ "$PHASE" = "automation" ]; then
    run_phase2
    report_context
    local n2fail
    n2fail="$(wc -l < "$FAIL_FILE" | tr -d ' ')"
    [ "$n2fail" -gt 0 ] && exit 1
    printf '\n   %sDone.%s\n\n' "$C_GREEN" "$C_RESET"
    exit 0
  fi

  local -a targets=()

  if [ "$ALL_CLUSTERS" = true ] && [ "$PROVIDER" = "aks" ]; then
    step "Discovering AKS clusters in subscription $SUBSCRIPTION_ID"
    local name rg state
    while IFS=$'\t' read -r name rg state; do
      [ -n "${name:-}" ] || continue
      if [ "$state" != "Succeeded" ]; then
        # A cluster that never finished provisioning has no reachable API server; attempting it
        # just hangs on credential fetch.
        warn "skipping $name — provisioningState=$state"
        continue
      fi
      targets+=("$name|$rg")
      info "queued $name ($rg)"
    done < <(az aks list --query "[].[name,resourceGroup,provisioningState]" -o tsv 2>/dev/null)
    [ ${#targets[@]} -gt 0 ] || die "No healthy AKS clusters found in subscription $SUBSCRIPTION_ID"

  elif [ "$ALL_CLUSTERS" = true ] && [ "$PROVIDER" = "gke" ]; then
    # A GKE project spans locations, so --all means every cluster in the project regardless of
    # which zone or region it sits in.
    step "Discovering GKE clusters in project $PROJECT_ID"
    local name loc status
    while IFS=$'\t' read -r name loc status; do
      [ -n "${name:-}" ] || continue
      if [ "$status" != "RUNNING" ]; then
        # A cluster still provisioning, or one that is suspended, has no usable API server;
        # attempting it just hangs on the credential fetch.
        warn "skipping $name — status=$status"
        continue
      fi
      targets+=("$name|$loc")
      info "queued $name ($loc)"
    done < <(gcloud container clusters list --project "$PROJECT_ID" \
             --format="value(name,location,status)" 2>/dev/null)
    [ ${#targets[@]} -gt 0 ] || die "No running GKE clusters found in project $PROJECT_ID"

  elif [ "$ALL_CLUSTERS" = true ]; then
    # EKS is region-scoped: there is no account-wide list, so --all means "this region".
    step "Discovering EKS clusters in $REGION"
    local name status
    while read -r name; do
      [ -n "${name:-}" ] || continue
      status="$(aws eks describe-cluster --region "$REGION" --name "$name" \
                --query 'cluster.status' --output text 2>/dev/null)"
      if [ "$status" != "ACTIVE" ]; then
        warn "skipping $name — status=$status"
        continue
      fi
      targets+=("$name|")
      info "queued $name"
    done < <(aws eks list-clusters --region "$REGION" --query 'clusters[]' --output text 2>/dev/null | tr '\t' '\n')
    [ ${#targets[@]} -gt 0 ] || die "No active EKS clusters found in region $REGION"

  else
    [ -n "$CLUSTER_NAME" ] || die "--cluster is required (or use --all)"
    if [ "$PROVIDER" = "eks" ]; then
      # Nothing to resolve: an EKS cluster is identified by name within a region.
      local st
      st="$(aws eks describe-cluster --region "$REGION" --name "$CLUSTER_NAME" \
            --query 'cluster.status' --output text 2>/dev/null)"
      # `aws --output text` prints "None" for an absent value rather than failing.
      if [ -z "$st" ] || [ "$st" = "None" ]; then
        die "No EKS cluster named '$CLUSTER_NAME' in region $REGION"
      fi
      [ "$st" = "ACTIVE" ] || die "Cluster '$CLUSTER_NAME' is not ACTIVE (status=$st)"
      targets+=("$CLUSTER_NAME|")

    elif [ "$PROVIDER" = "gke" ]; then
      if [ -z "$LOCATION" ]; then
        # Cluster names are unique per location, not per project, so resolve rather than guess.
        # Picking the first match would silently onboard the wrong cluster, and the symptom —
        # data under the right name from the wrong place — is very hard to trace back to here.
        local locs loc_count
        locs="$(gcloud container clusters list --project "$PROJECT_ID" \
                --filter="name=$CLUSTER_NAME" --format="value(location)" 2>/dev/null \
                | tr -d '\r' | sed '/^$/d')"
        loc_count="$(printf '%s\n' "$locs" | sed '/^$/d' | wc -l | tr -d ' ')"
        case "$loc_count" in
          0) die "No GKE cluster named '$CLUSTER_NAME' in project $PROJECT_ID" ;;
          1) LOCATION="$locs"; info "resolved location: $LOCATION" ;;
          *) printf '   %s\n' "$locs" | sed 's/^/     - /'
             die "'$CLUSTER_NAME' exists in $loc_count locations; pass --location to disambiguate" ;;
        esac
      else
        local gst
        gst="$(gcloud container clusters describe "$CLUSTER_NAME" "$(gke_location_flag)" "$LOCATION" \
               --project "$PROJECT_ID" --format='value(status)' 2>/dev/null | tr -d '\r')"
        [ -n "$gst" ] \
          || die "No GKE cluster named '$CLUSTER_NAME' at $LOCATION in project $PROJECT_ID"
        [ "$gst" = "RUNNING" ] || die "Cluster '$CLUSTER_NAME' is not RUNNING (status=$gst)"
      fi
      targets+=("$CLUSTER_NAME|$LOCATION")

    elif [ -z "$RESOURCE_GROUP" ]; then
      # Cluster names are only unique within a resource group, so resolve all matches and
      # refuse to guess. Picking the first would silently onboard the wrong cluster, and the
      # symptom — data under the wrong name — is very hard to trace back to here.
      local matches count
      matches="$(az aks list --query "[?name=='$CLUSTER_NAME'].resourceGroup" -o tsv 2>/dev/null | tr -d '\r' | sed '/^$/d')"
      count="$(printf '%s\n' "$matches" | sed '/^$/d' | wc -l | tr -d ' ')"
      case "$count" in
        0) die "No AKS cluster named '$CLUSTER_NAME' in subscription $SUBSCRIPTION_ID" ;;
        1) RESOURCE_GROUP="$matches"; info "resolved resource group: $RESOURCE_GROUP" ;;
        *) printf '   %s\n' "$matches" | sed 's/^/     - /'
           die "'$CLUSTER_NAME' exists in $count resource groups; pass --resource-group to disambiguate" ;;
      esac
      targets+=("$CLUSTER_NAME|$RESOURCE_GROUP")
    else
      targets+=("$CLUSTER_NAME|$RESOURCE_GROUP")
    fi
  fi

  if [ "$ASSUME_YES" != true ] && [ "$DRY_RUN" != true ] && [ -t 0 ]; then
    printf '\nAbout to onboard %s cluster(s) to %s. Continue? [y/N] ' "${#targets[@]}" "$XAMOPS_SERVER_URL"
    local reply; read -r reply
    case "$reply" in y|Y|yes|YES) ;; *) die "Cancelled." ;; esac
  fi

  # Each cluster runs in a subshell so a fatal error on one — unreachable API server, missing
  # StorageClass — is recorded and the remaining clusters still get processed. Onboarding five
  # clusters and aborting on the second would be worse than the manual guide it replaces.
  local t name rg ok_count=0
  for t in "${targets[@]}"; do
    name="${t%%|*}"; rg="${t##*|}"
    if ( onboard_cluster "$name" "$rg" ); then
      ok_count=$((ok_count + 1))
    else
      printf '   %s✘ %s aborted — continuing with the remaining clusters%s\n' "$C_RED" "$name" "$C_RESET"
    fi
  done

  # ─── Summary ───
  printf '\n%s══════════════════════════════════════════════════════════════%s\n' "$C_BOLD" "$C_RESET"
  printf '%s  Summary%s\n' "$C_BOLD" "$C_RESET"
  printf '%s══════════════════════════════════════════════════════════════%s\n' "$C_BOLD" "$C_RESET"
  printf '   provider           : %s\n' "$PROVIDER"
  printf '   clusters succeeded : %s of %s\n' "$ok_count" "${#targets[@]}"
  printf '   backend            : %s\n' "$XAMOPS_SERVER_URL"
  printf '   agent image        : %s\n' "$AGENT_IMAGE"

  local nwarn nfail
  nwarn="$(wc -l < "$WARN_FILE" | tr -d ' ')"
  nfail="$(wc -l < "$FAIL_FILE" | tr -d ' ')"

  if [ "$nwarn" -gt 0 ]; then
    printf '\n   %s%s warning(s)%s\n' "$C_YELLOW" "$nwarn" "$C_RESET"
    sed 's/^/     - /' "$WARN_FILE"
  fi

  if [ "$nfail" -gt 0 ]; then
    printf '\n   %s%s failure(s)%s\n' "$C_RED" "$nfail" "$C_RESET"
    sed 's/^/     - /' "$FAIL_FILE"
    printf '\n   Re-running this script is safe and is the normal way to retry.\n\n'
    exit 1
  fi

  report_context

  printf '\n   %sDone.%s First data appears in XamOps within ~5 minutes; cost data takes 15–20.\n' "$C_GREEN" "$C_RESET"
  printf '   Re-running this script at any time is safe and idempotent.\n\n'
}

# Onboarding switches kubectl context per cluster, so whatever the user runs next would silently
# hit the last cluster processed. Hand the original context back, and say so either way —
# a follow-up `kubectl get pods` against the wrong cluster is genuinely confusing to debug.
report_context() {
  [ "$DRY_RUN" = true ] && return 0
  local now
  now="$(kubectl config current-context 2>/dev/null || true)"
  if [ -n "$ORIGINAL_CONTEXT" ] && [ "$ORIGINAL_CONTEXT" != "$now" ]; then
    if kubectl config use-context "$ORIGINAL_CONTEXT" >/dev/null 2>&1; then
      printf '\n   kubectl context restored to %s%s%s (was switched per cluster during the run).\n' \
        "$C_BOLD" "$ORIGINAL_CONTEXT" "$C_RESET"
      return 0
    fi
  fi
  if [ -n "$now" ]; then
    printf '\n   kubectl context is now %s%s%s — commands you run next will target that cluster.\n' \
      "$C_BOLD" "$now" "$C_RESET"
  fi
}

main "$@"

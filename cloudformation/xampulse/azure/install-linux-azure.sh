#!/bin/bash
# XamPulse agent installer for Azure VMs (Linux).
# Served at GET /agentinstall/xampulse-azure.sh; XamPulse Setup gives the command that runs it. It contains no secret:
# the agent proves which VM it runs on later, with the VM's signed identity document from Azure.
# The XamOps server fills in the two URLs below (where releases and the desired-state answers come from) as it serves it.
# Every part this script shares with the EC2 installer (cloudformation/xampulse/ssm-snippets/install-linux.sh) is the
# same text, section by section, and AzureInstallScriptTest fails when they drift apart. Only the identity, the
# image check and the re-check sections are Azure's own.
set -eu

RELEASE_BASE_URL="{{ ReleaseBaseUrl }}"
DESIRED_STATE_URL="{{ DesiredStateUrl }}"
STATE_DIR="/var/lib/xampulse"
INSTALL_DIR="/opt/xampulse"
LOG_DIR="/var/log/xampulse"
MARKER="${STATE_DIR}/disabled"
UNIT="/etc/systemd/system/xampulse-agent.service"
# Raised whenever the unit below changes, so an install whose binaries did not change still rewrites it.
UNIT_VERSION="3"

log() { echo "xampulse-install: $*"; }

# --- release signature ---------------------------------------------------------------------------
# The public half of the key XamOps signs releases with (ECDSA P-256; the private half never leaves AWS KMS). A release
# is used only when its checksum list (SHA256SUMS) carries a valid signature from one of these keys, so someone who can
# change the release files still cannot get a file installed here. Two keys are listed while the signing key is rotated.
# Key 1: alias/xamops-xampulse-release (AWS KMS, ap-south-1, account 605134457560), created 2026-12-02.
RELEASE_KEYS='-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAERlyAosMQ2aBI8n6sBfUE5UxBaqDT
vmALVs0VGVv1Vsv2cWCyl3wK9D9xQtsGg56QHd0eqUNukl/303u81mtf7A==
-----END PUBLIC KEY-----'

# 0 when the file $1 carries a valid signature $2 (base64 of the DER signature, as AWS KMS returns it) from a key in
# RELEASE_KEYS. Needs TMP.
verify_release() {
  base64 -d < "$2" > "${TMP}/release.sig" 2>/dev/null || return 1
  rm -f "${TMP}"/release-key-*.pem
  printf '%s\n' "${RELEASE_KEYS}" | awk -v dir="${TMP}" \
    '/-----BEGIN PUBLIC KEY-----/ { n++ } n { print > (dir "/release-key-" n ".pem") }'
  for key in "${TMP}"/release-key-*.pem; do
    [ -f "${key}" ] || continue
    if openssl dgst -sha256 -verify "${key}" -signature "${TMP}/release.sig" "$1" >/dev/null 2>&1; then
      return 0
    fi
  done
  return 1
}

# --- what this run did, for Setup --------------------------------------------------------------
# After each run XamOps is told the release, whether the install worked and why not, and whether application tracing runs
# here and why not, so Setup shows it instead of someone reading this server's logs. Sent with the agent's own access
# token, read from this server's disk and handed to curl on standard input, never on the command line. Before the agent
# has registered there is no token yet and nothing is sent. A report that cannot be sent changes nothing.
TRACER_STATE=""
TRACER_REASON=""
clean() { printf '%s' "$1" | tr -d '"\\' | tr -d '\000-\037' | cut -c1-200; }
report() {
  XP_ACCESS="$(cat "${STATE_DIR}/access-token" 2>/dev/null || true)"
  if [ -z "${XP_ACCESS}" ]; then
    return 0
  fi
  XP_REPORT="$(printf '{"release":"%s","result":"%s","detail":"%s","tracer":"%s","tracerReason":"%s"}' \
    "$(clean "${RELEASE:-}")" "$(clean "$1")" "$(clean "${2:-}")" "$(clean "${TRACER_STATE}")" "$(clean "${TRACER_REASON}")")"
  printf 'header = "X-Xp-Token: %s"\n' "${XP_ACCESS}" | curl -fsS --max-time 10 -K - -X POST -H "Content-Type: application/json" \
    --data "${XP_REPORT}" "${DESIRED_STATE_URL%/desired-state}/install-report" >/dev/null 2>&1 || true
}
tracer() { TRACER_STATE="$1"; TRACER_REASON="${2:-}"; }

# --- application tracing (Grafana Beyla, eBPF) --------------------------------------------------
# Traces every program on this host that listens on a port (HTTP, gRPC, SQL, Redis calls between apps and containers),
# with no change to the apps, and sends the spans to the XamPulse agent on this host (127.0.0.1:4318), which redacts
# query strings and secrets before anything leaves. It sends request metadata (paths, status codes, SQL statements),
# never request or response bodies. eBPF needs root, so it runs in its own unit; the agent itself stays unprivileged.
# An administrator can switch it off in XamPulse Setup: the server then answers OFF for this instance and it is removed.
TRACER_UNIT="/etc/systemd/system/xampulse-beyla.service"
TRACER_UNIT_VERSION="2"
TRACER_SHA_FILE="${STATE_DIR}/tracer.sha256"
TRACER_CONFIG="${INSTALL_DIR}/xampulse-beyla.yml"

remove_tracer() {
  if [ -e "${TRACER_UNIT}" ]; then
    systemctl stop xampulse-beyla.service >/dev/null 2>&1 || true
    systemctl disable xampulse-beyla.service >/dev/null 2>&1 || true
    rm -f "${TRACER_UNIT}"
    systemctl daemon-reload >/dev/null 2>&1 || true
  fi
  rm -f "${INSTALL_DIR}/xampulse-beyla" "${TRACER_CONFIG}" "${INSTALL_DIR}/xampulse-beyla.LICENSE" \
    "${INSTALL_DIR}/xampulse-beyla.NOTICE" "${TRACER_SHA_FILE}"
}

# Connected traces: whether this server's tracer adds a W3C traceparent header to the plain-HTTP requests its programs
# send, so one request is followed across services. Only when the account turned it on (feature=propagation answers ON)
# and the kernel can do it: header injection needs Linux 5.17 or later and no kernel lockdown (Grafana's Beyla docs).
# Sets PROPAGATION to the Beyla mode, "headers" or "disabled", and PROPAGATION_NOTE when the account wants it and this
# kernel cannot. Called directly, never in $(...), so both stay set.
PROPAGATION="disabled"
PROPAGATION_NOTE=""
propagation_mode() {
  PROPAGATION=disabled
  PROPAGATION_NOTE=""
  XP_WANTED="$(curl -fsS --max-time 10 -G "${DESIRED_STATE_URL}" --data-urlencode "accountId=${ACCOUNT_ID}" \
    --data-urlencode "instanceId=${INSTANCE_ID}" --data-urlencode "feature=propagation" 2>/dev/null | tr -d '[:space:]' || true)"
  if [ "${XP_WANTED}" != "ON" ]; then
    return 0
  fi
  XP_KV="$(uname -r | cut -d- -f1)"
  XP_MAJOR="${XP_KV%%.*}"
  XP_MINOR="$(echo "${XP_KV#*.}" | cut -d. -f1)"
  case "${XP_MAJOR}${XP_MINOR}" in
    ''|*[!0-9]*) PROPAGATION_NOTE="connected traces: could not read the kernel version"; return 0 ;;
  esac
  if [ "${XP_MAJOR}" -lt 5 ] || { [ "${XP_MAJOR}" -eq 5 ] && [ "${XP_MINOR}" -lt 17 ]; }; then
    PROPAGATION_NOTE="connected traces need kernel 5.17 or later; this server runs ${XP_KV}"
    return 0
  fi
  if [ -r /sys/kernel/security/lockdown ] && ! grep -q '^\[none\]' /sys/kernel/security/lockdown; then
    PROPAGATION_NOTE="connected traces are not possible while the kernel is locked down"
    return 0
  fi
  PROPAGATION=headers
}

# Needs ARCH, TMP, RELEASE_URL and the verified SHA256SUMS. Never fails the agent install: every problem is logged and skipped.
apply_tracer() {
  TRACING="$(curl -fsS --max-time 10 -G "${DESIRED_STATE_URL}" --data-urlencode "accountId=${ACCOUNT_ID}" \
    --data-urlencode "instanceId=${INSTANCE_ID}" --data-urlencode "feature=ebpf" 2>/dev/null | tr -d '[:space:]' || true)"
  case "${TRACING}" in
    OFF) remove_tracer; tracer off "turned off for this account, or the server collects health only (T0)"; log "application tracing is off for this server"; return 0 ;;
    ON) ;;
    *) tracer unknown "no answer from XamOps"; log "application tracing: no answer from the server; left as it is"; return 0 ;;
  esac
  if [ ! -r /sys/kernel/btf/vmlinux ]; then
    tracer unsupported "kernel $(uname -r) has no BTF; tracing needs 5.8 or later"
    log "application tracing needs a Linux kernel with BTF (5.8 or later); not installed"
    return 0
  fi
  # A Beyla installed outside XamPulse already traces this host: a second one would double every span.
  if pgrep -x beyla >/dev/null 2>&1 || systemctl is-active --quiet beyla.service 2>/dev/null; then
    remove_tracer
    tracer skipped "another Beyla already traces this server"
    log "a Beyla installed outside XamPulse is running; it already traces this host"
    return 0
  fi
  if ! command -v tar >/dev/null 2>&1; then
    tracer failed "tar is not installed"
    log "application tracing needs tar; not installed"
    return 0
  fi
  # Grafana's own release archive, unchanged: its checksum here is the one Grafana publishes, and it carries the
  # Apache-2.0 LICENSE and NOTICE, which are kept next to the binary.
  # The unit's first line records its version and, when connected traces are on, the mode: a change rewrites it.
  propagation_mode
  TRACER_MARK="# xampulse-beyla-unit-version: ${TRACER_UNIT_VERSION}"
  if [ "${PROPAGATION}" != "disabled" ]; then
    TRACER_MARK="${TRACER_MARK} propagation=${PROPAGATION}"
  fi
  TRACER_FILE="xampulse-beyla_linux_${ARCH}.tar.gz"
  TRACER_EXPECTED="$(grep "[[:space:]]${TRACER_FILE}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
  if [ -z "${TRACER_EXPECTED}" ]; then
    tracer unavailable "release ${RELEASE} has no tracer for ${ARCH}"
    log "this release has no ${TRACER_FILE}; application tracing not installed"
    return 0
  fi
  if [ "$(cat "${TRACER_SHA_FILE}" 2>/dev/null)" = "${TRACER_EXPECTED}" ] \
     && grep -qx "${TRACER_MARK}" "${TRACER_UNIT}" 2>/dev/null \
     && [ -r "${TRACER_CONFIG}" ] && systemctl is-active --quiet xampulse-beyla.service; then
    tracer running "${PROPAGATION_NOTE}"
    return 0
  fi
  curl -fsS --max-time 300 -o "${TMP}/${TRACER_FILE}" "${RELEASE_URL}/${TRACER_FILE}" || true
  if [ "$(sha256sum "${TMP}/${TRACER_FILE}" 2>/dev/null | cut -d' ' -f1)" != "${TRACER_EXPECTED}" ]; then
    tracer failed "the tracer download failed its checksum"
    log "checksum mismatch for ${TRACER_FILE}; application tracing not installed"
    return 0
  fi
  mkdir -p "${TMP}/tracer"
  if ! tar -xzf "${TMP}/${TRACER_FILE}" -C "${TMP}/tracer" beyla LICENSE NOTICE >/dev/null 2>&1 \
     || [ ! -f "${TMP}/tracer/beyla" ]; then
    tracer failed "could not unpack the tracer"
    log "could not unpack ${TRACER_FILE}; application tracing not installed"
    return 0
  fi
  mkdir -p "${INSTALL_DIR}" "${STATE_DIR}"
  install -m 0755 "${TMP}/tracer/beyla" "${INSTALL_DIR}/xampulse-beyla.new"
  mv -f "${INSTALL_DIR}/xampulse-beyla.new" "${INSTALL_DIR}/xampulse-beyla"
  install -m 0644 "${TMP}/tracer/LICENSE" "${INSTALL_DIR}/xampulse-beyla.LICENSE"
  install -m 0644 "${TMP}/tracer/NOTICE" "${INSTALL_DIR}/xampulse-beyla.NOTICE"
  # Every program with a listening port, except XamPulse's own (the agent, its collector and this tracer): tracing the
  # collector's receiver would turn each export into new spans. Paths are grouped (/users/123 -> /users/*).
  # Also a program that calls a path ending /v1/traces or /v1/metrics: by default Beyla takes it for one that sends its
  # own OpenTelemetry data and drops its spans, which hid a proxy forwarding agents' data and an app calling such APIs.
  cat > "${TRACER_CONFIG}" <<EOF
# Written by the XamPulse installer (tracer unit version ${TRACER_UNIT_VERSION}); changes here are overwritten.
discovery:
  instrument:
    - open_ports: 1-65535
  exclude_instrument:
    - exe_path: "*xampulse-*"
  exclude_otel_instrumented_services: false
routes:
  unmatched: heuristic
EOF
  chmod 0644 "${TRACER_CONFIG}"
  # Context propagation is off (Grafana's default) unless the account turned connected traces on: then "headers" adds a
  # W3C traceparent header to plain-HTTP requests, never TCP options. Each service is traced either way.
  cat > "${TRACER_UNIT}" <<EOF
${TRACER_MARK}
[Unit]
Description=XamPulse application tracing (Grafana Beyla, eBPF)
After=network-online.target xampulse-agent.service
ConditionPathExists=!${MARKER}
# A kernel Beyla cannot use fails at start: stop retrying after five tries instead of every 10 s forever.
StartLimitIntervalSec=600
StartLimitBurst=5

[Service]
ExecStart=${INSTALL_DIR}/xampulse-beyla
Environment=BEYLA_CONFIG_PATH=${TRACER_CONFIG}
Environment=BEYLA_BPF_CONTEXT_PROPAGATION=${PROPAGATION}
Environment=OTEL_EXPORTER_OTLP_TRACES_ENDPOINT=http://127.0.0.1:4318/v1/traces
Environment=OTEL_EXPORTER_OTLP_TRACES_PROTOCOL=http/protobuf
NoNewPrivileges=true
Restart=on-failure
RestartSec=10
MemoryMax=512M
CPUQuota=50%

[Install]
WantedBy=multi-user.target
EOF
  echo "${TRACER_EXPECTED}" > "${TRACER_SHA_FILE}"
  systemctl daemon-reload
  systemctl enable xampulse-beyla.service >/dev/null 2>&1 || true
  systemctl reset-failed xampulse-beyla.service >/dev/null 2>&1 || true
  systemctl restart xampulse-beyla.service || true
  # A kernel Beyla cannot use fails within seconds of starting.
  sleep 5
  if systemctl is-active --quiet xampulse-beyla.service; then
    tracer running "${PROPAGATION_NOTE}"
  else
    tracer failed "did not start; see journalctl -u xampulse-beyla"
  fi
  log "application tracing installed"
}

# --- a server started from an image of another connected server ----------------------------------
# The agent keeps its login under STATE_DIR, and the login names the server it was issued to (the subject of the access
# token, a JWT). An image made from a connected server carries that login, so every server started from it reports as
# the original one and never appears under its own name. Prints the host ID the stored login belongs to (an Azure VM's
# az-<vmId>, or an EC2 instance ID), or nothing. The token is only read here, never trusted: the server checks every
# token it receives.
login_owner() {
  XP_TOKEN="$(cat "${STATE_DIR}/access-token" 2>/dev/null || true)"
  if [ -z "${XP_TOKEN}" ]; then
    XP_TOKEN="$(sed -n 's/.*"accessToken"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "${STATE_DIR}/agent-token.json" 2>/dev/null | head -n 1)"
  fi
  XP_PAYLOAD="$(printf '%s' "${XP_TOKEN}" | cut -d. -f2 | tr '_-' '/+')"
  while [ $(( ${#XP_PAYLOAD} % 4 )) -ne 0 ]; do
    XP_PAYLOAD="${XP_PAYLOAD}="
  done
  XP_OWNER="$(printf '%s' "${XP_PAYLOAD}" | base64 -d 2>/dev/null | sed -n 's/.*"sub"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1)"
  case "${XP_OWNER}" in
    az-|az-*[!0-9a-f-]*|i-|i-*[!0-9a-f]*) ;;
    az-*|i-*) printf '%s' "${XP_OWNER}" ;;
  esac
}

if [ "$(id -u)" != "0" ]; then
  log "must run as root"
  exit 1
fi
if [ "$(uname -s)" != "Linux" ]; then
  log "this installer supports Linux only"
  exit 0
fi
if ! command -v curl >/dev/null 2>&1 || ! command -v sha256sum >/dev/null 2>&1; then
  log "curl and sha256sum are required"
  exit 1
fi

# --- VM identity from Azure's instance metadata ---------------------------------------------------
# Azure's metadata service answers only requests that carry "Metadata: true", and never through a proxy (Microsoft's
# documentation). These two values are not signed: they only say which VM to ask XamOps about. The agent proves which
# VM it runs on with the signed identity document, which XamOps checks before it accepts any data.
az_meta() {
  curl -fsS --max-time 3 --noproxy '*' -H "Metadata: true" \
    "http://169.254.169.254/metadata/instance/compute/$1?api-version=2021-02-01&format=text" 2>/dev/null || true
}
GUID_RE='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
SUBSCRIPTION_ID="$(az_meta subscriptionId | tr 'A-F' 'a-f')"
VM_ID="$(az_meta vmId | tr 'A-F' 'a-f')"
if ! printf '%s' "${SUBSCRIPTION_ID}" | grep -Eq "${GUID_RE}" || ! printf '%s' "${VM_ID}" | grep -Eq "${GUID_RE}"; then
  log "Azure instance metadata unavailable; not an Azure VM, or the metadata service is blocked. Nothing to do."
  exit 0
fi
# The names the desired-state questions use: an Azure VM is asked about as its subscription and az-<vmId>.
ACCOUNT_ID="${SUBSCRIPTION_ID}"
INSTANCE_ID="az-${VM_ID}"

# --- re-check every 30 minutes (Azure has no Systems Manager) -------------------------------------
# On EC2 a Systems Manager association runs the installer again every 30 minutes: that is how a server gets a new
# release, the tracer switch and removal from the plan. On an Azure VM this script keeps a copy of itself and a systemd
# timer that runs the copy every 30 minutes, the first time 30 minutes after the timer starts (at boot, or when this
# script sets it up). The copy is never downloaded again: it fetches only release files signed by XamOps and the
# INSTALL/SKIP answers, so what runs here is the script that was run here first. Running a newer script by hand (the
# command in Setup) replaces it. Set up before the desired-state question, so a VM that is added to the plan later
# installs the agent within 30 minutes.
#
# One run at a time. Every run writes the same files under INSTALL_DIR, so a re-check that started while the command
# in Setup was still installing made both runs fail (each removed the other's new files). A second run waits for the
# first, up to 15 minutes, and otherwise stops: the next re-check tries again. Everything above only reads.
INSTALL_LOCK="/run/xampulse-install.lock"
if command -v flock >/dev/null 2>&1; then
  exec 9>"${INSTALL_LOCK}"
  if ! flock -w 900 9; then
    log "another XamPulse install has been running for 15 minutes; this run stops and the next re-check tries again"
    exit 0
  fi
else
  log "flock is not installed, so two runs at the same time are not kept apart"
fi
RECHECK_DIR="/usr/local/lib/xampulse"
RECHECK="${RECHECK_DIR}/xampulse-azure-install.sh"
RECHECK_UNIT="/etc/systemd/system/xampulse-recheck.service"
RECHECK_TIMER="/etc/systemd/system/xampulse-recheck.timer"
# 2: the timer no longer fires as soon as it starts (it had OnBootSec=2min, which fires at once on a VM that has been up
# longer than that, so the first re-check raced the run that set it up).
RECHECK_VERSION="2"
SELF="${BASH_SOURCE[0]:-$0}"
if [ ! -f "${SELF}" ] || ! head -n 2 "${SELF}" | grep -qxF '# XamPulse agent installer for Azure VMs (Linux).'; then
  log "the 30-minute re-check is not set up: run this script from a file (the command in Setup), not through a pipe"
elif ! command -v systemctl >/dev/null 2>&1; then
  log "the 30-minute re-check needs systemd; not set up"
else
  if [ "$(readlink -f "${SELF}")" != "${RECHECK}" ]; then
    mkdir -p "${RECHECK_DIR}"
    chmod 0755 "${RECHECK_DIR}"
    install -m 0700 "${SELF}" "${RECHECK}.new"
    mv -f "${RECHECK}.new" "${RECHECK}"
  fi
  RECHECK_CHANGED=""
  if ! grep -qx "# xampulse-recheck-version: ${RECHECK_VERSION}" "${RECHECK_UNIT}" 2>/dev/null \
     || ! grep -qx "# xampulse-recheck-version: ${RECHECK_VERSION}" "${RECHECK_TIMER}" 2>/dev/null; then
    RECHECK_CHANGED="yes"
    cat > "${RECHECK_UNIT}" <<UNIT
# xampulse-recheck-version: ${RECHECK_VERSION}
[Unit]
Description=XamPulse re-check: install, update or remove the agent as XamPulse Setup says
After=network-online.target
Wants=network-online.target

[Service]
Type=oneshot
ExecStart=/bin/bash ${RECHECK}
UNIT
    cat > "${RECHECK_TIMER}" <<UNIT
# xampulse-recheck-version: ${RECHECK_VERSION}
[Unit]
Description=XamPulse re-check every 30 minutes

[Timer]
OnActiveSec=30min
OnUnitActiveSec=30min
RandomizedDelaySec=5min

[Install]
WantedBy=timers.target
UNIT
    systemctl daemon-reload
  fi
  systemctl enable xampulse-recheck.timer >/dev/null 2>&1 || true
  if [ -n "${RECHECK_CHANGED}" ]; then
    # A timer that was already running keeps its old schedule until it is restarted.
    systemctl restart xampulse-recheck.timer >/dev/null 2>&1 || log "could not start the re-check timer"
  else
    systemctl start xampulse-recheck.timer >/dev/null 2>&1 || log "could not start the re-check timer"
  fi
fi

# --- groups that appeared after the agent was installed --------------------------------------------
# The install below adds the agent's user to adm, systemd-journal and docker when those groups exist, but a run that
# finds the agent up to date stops before that. Docker installed after the agent therefore left the agent without the
# Docker socket (no container figures and no container logs) until the next release changed the agent. Every run adds
# what is missing and restarts a running agent, which takes up its groups only when it starts; a stopped agent stays
# stopped.
if id xampulse >/dev/null 2>&1; then
  JOINED=""
  for g in adm systemd-journal docker; do
    if getent group "${g}" >/dev/null 2>&1 && ! id -nG xampulse | tr ' ' '\n' | grep -qx "${g}"; then
      if usermod -a -G "${g}" xampulse; then
        JOINED="${JOINED} ${g}"
      else
        log "could not add the agent's user to the ${g} group"
      fi
    fi
  done
  if [ -n "${JOINED}" ]; then
    log "the agent's user joined${JOINED}; restarting the agent so it can use them"
    systemctl try-restart xampulse-agent.service >/dev/null 2>&1 || log "could not restart the agent"
  fi
fi

# --- ask the server whether this instance should have the agent (desired state) --------------
ANSWER="$(curl -fsS --max-time 10 -G "${DESIRED_STATE_URL}" \
  --data-urlencode "accountId=${ACCOUNT_ID}" --data-urlencode "instanceId=${INSTANCE_ID}" 2>/dev/null | tr -d '[:space:]' || true)"

if [ "${ANSWER}" = "SKIP" ]; then
  mkdir -p "${STATE_DIR}"
  : > "${MARKER}"
  remove_tracer
  if [ -e "${UNIT}" ] || [ -d "${INSTALL_DIR}" ]; then
    systemctl stop xampulse-agent.service >/dev/null 2>&1 || true
    systemctl disable xampulse-agent.service >/dev/null 2>&1 || true
    rm -f "${UNIT}" "${STATE_DIR}/installed.sha256"
    rm -rf "${INSTALL_DIR}"
    systemctl daemon-reload >/dev/null 2>&1 || true
  fi
  log "desired state is SKIP; collection is off for this instance."
  exit 0
fi
if [ "${ANSWER}" != "INSTALL" ]; then
  # Server unreachable or unexpected answer: honour the local marker, never install on a guess.
  if [ -e "${MARKER}" ]; then
    log "desired state unavailable and the disabled marker is present; leaving things as they are."
  else
    log "desired state unavailable; not installing now. An agent that is already running is left alone."
  fi
  exit 0
fi
rm -f "${MARKER}"

# --- platform ------------------------------------------------------------------------------------
case "$(uname -m)" in
  x86_64|amd64) ARCH="amd64" ;;
  aarch64|arm64) ARCH="arm64" ;;
  *) log "unsupported architecture $(uname -m)"; exit 1 ;;
esac
if ! command -v systemctl >/dev/null 2>&1; then
  log "systemd is required"
  exit 1
fi

# A copy of another server's agent login (see login_owner): start this server fresh, so its agent registers as itself
# on the next start. The buffered data goes too: it was collected on the original server.
OWNER="$(login_owner || true)"
if [ -n "${OWNER}" ] && [ "${OWNER}" != "${INSTANCE_ID}" ]; then
  systemctl stop xampulse-agent.service >/dev/null 2>&1 || true
  rm -f "${STATE_DIR}/agent-token.json" "${STATE_DIR}/access-token"
  rm -rf "${STATE_DIR}/queue"
  log "this server carried the agent login of ${OWNER} (it was started from an image of that server); it registers as ${INSTANCE_ID} now"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT
AGENT_FILE="xampulse-agent_linux_${ARCH}"
COLLECTOR_FILE="xampulse-otelcol_linux_${ARCH}"

# --- which release (staged rollout) -----------------------------------------------------------------
# The server names the release for this instance: a new release reaches a few servers first and the rest later, and a
# release that stops servers reporting is halted, which moves them back. A server that predates releases by version
# answers UNKNOWN; anything that is not a plain version name means latest/.
RELEASE="$(curl -fsS --max-time 10 -G "${DESIRED_STATE_URL}" --data-urlencode "accountId=${ACCOUNT_ID}" \
  --data-urlencode "instanceId=${INSTANCE_ID}" --data-urlencode "feature=version" 2>/dev/null | tr -d '[:space:]' || true)"
case "${RELEASE}" in
  ""|UNKNOWN|*[!A-Za-z0-9._-]*|*..*) RELEASE="latest" ;;
esac
if [ "${#RELEASE}" -gt 32 ]; then
  RELEASE="latest"
fi
RELEASE_URL="${RELEASE_BASE_URL}/${RELEASE}"

if ! curl -fsS --max-time 60 -o "${TMP}/SHA256SUMS" "${RELEASE_URL}/SHA256SUMS"; then
  log "could not download release ${RELEASE} (${RELEASE_URL}/SHA256SUMS); nothing installed or changed"
  report failed "could not download release ${RELEASE}"
  exit 1
fi

# Release signature: required. Without a valid one nothing is installed, replaced or removed, and an agent that is
# already running keeps running.
if ! command -v openssl >/dev/null 2>&1 || ! command -v base64 >/dev/null 2>&1; then
  log "openssl and base64 are needed to check the release signature; nothing installed or changed"
  report failed "openssl and base64 are needed to check the release signature"
  exit 1
fi
if ! curl -fsS --max-time 60 -o "${TMP}/SHA256SUMS.sig" "${RELEASE_URL}/SHA256SUMS.sig" \
   || ! verify_release "${TMP}/SHA256SUMS" "${TMP}/SHA256SUMS.sig"; then
  log "release ${RELEASE} is not signed by XamOps (SHA256SUMS.sig missing or invalid); nothing installed or changed"
  report failed "release ${RELEASE} is not signed by XamOps"
  exit 1
fi
log "release ${RELEASE}: signature verified"

AGENT_SHA="$(grep "[[:space:]]${AGENT_FILE}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
COLLECTOR_SHA="$(grep "[[:space:]]${COLLECTOR_FILE}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
if [ -z "${AGENT_SHA}" ] || [ -z "${COLLECTOR_SHA}" ]; then
  log "release ${RELEASE} has no ${AGENT_FILE} or ${COLLECTOR_FILE}; nothing installed or changed"
  report failed "release ${RELEASE} has no agent for ${ARCH}"
  exit 1
fi

apply_tracer || log "application tracing: not applied this time"
# Up to date means the agent and collector on disk are the ones this release lists: a release that changes only other
# files (the tracer) restarts nothing, and a binary changed on disk is put back.
if [ "$(sha256sum "${INSTALL_DIR}/xampulse-agent" 2>/dev/null | cut -d' ' -f1)" = "${AGENT_SHA}" ] \
   && [ "$(sha256sum "${INSTALL_DIR}/xampulse-otelcol" 2>/dev/null | cut -d' ' -f1)" = "${COLLECTOR_SHA}" ] \
   && grep -qx "# xampulse-unit-version: ${UNIT_VERSION}" "${UNIT}" 2>/dev/null \
   && systemctl is-active --quiet xampulse-agent.service; then
  rm -f "${STATE_DIR}/installed.sha256" # written by installers before releases were signed
  log "already up to date (release ${RELEASE})"
  report ok
  exit 0
fi

for f in "${AGENT_FILE}" "${COLLECTOR_FILE}"; do
  curl -fsS --max-time 300 -o "${TMP}/${f}" "${RELEASE_URL}/${f}"
  EXPECTED="$(grep "[[:space:]]${f}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
  ACTUAL="$(sha256sum "${TMP}/${f}" | cut -d' ' -f1)"
  if [ -z "${EXPECTED}" ] || [ "${EXPECTED}" != "${ACTUAL}" ]; then
    log "checksum mismatch for ${f}; aborting"
    report failed "checksum mismatch for ${f}"
    exit 1
  fi
done

# --- install ---------------------------------------------------------------------------------------
if ! id xampulse >/dev/null 2>&1; then
  useradd --system --no-create-home --shell /usr/sbin/nologin xampulse
fi
for g in adm systemd-journal docker; do
  if getent group "${g}" >/dev/null 2>&1; then usermod -a -G "${g}" xampulse || true; fi
done
mkdir -p "${INSTALL_DIR}" "${STATE_DIR}" "${LOG_DIR}"
chown xampulse:xampulse "${STATE_DIR}" "${LOG_DIR}"
chmod 750 "${STATE_DIR}"

install -m 0755 "${TMP}/${AGENT_FILE}" "${INSTALL_DIR}/xampulse-agent.new"
install -m 0755 "${TMP}/${COLLECTOR_FILE}" "${INSTALL_DIR}/xampulse-otelcol.new"
mv -f "${INSTALL_DIR}/xampulse-agent.new" "${INSTALL_DIR}/xampulse-agent"
mv -f "${INSTALL_DIR}/xampulse-otelcol.new" "${INSTALL_DIR}/xampulse-otelcol"

SERVER_URL="$(echo "${DESIRED_STATE_URL}" | sed 's#/api/v1/agent/xampulse/.*##')"

cat > "${UNIT}" <<EOF
# xampulse-unit-version: ${UNIT_VERSION}
[Unit]
Description=XamPulse agent
After=network-online.target
Wants=network-online.target
ConditionPathExists=!${MARKER}

[Service]
User=xampulse
Group=xampulse
ExecStart=${INSTALL_DIR}/xampulse-agent run --server ${SERVER_URL} --state-dir ${STATE_DIR} --otelcol ${INSTALL_DIR}/xampulse-otelcol
Restart=always
RestartSec=5
RestartPreventExitStatus=78
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true
ReadWritePaths=${STATE_DIR} ${LOG_DIR}
# CAP_DAC_READ_SEARCH reads logs and /proc. CAP_SYS_PTRACE reads which process holds each socket and each container's
# network namespace (/proc/<pid>/fd, /proc/<pid>/ns/net) for the connections map; the agent never attaches to,
# reads the memory of, or changes another process.
# CAP_NET_RAW reads DNS answers (UDP from port 53 only, filtered in the kernel) to name the APIs apps call: an
# eBPF tracer often sees only the IP of an HTTPS API. Nothing else is read and nothing is sent or changed.
CapabilityBoundingSet=CAP_DAC_READ_SEARCH CAP_SYS_PTRACE CAP_NET_RAW
AmbientCapabilities=CAP_DAC_READ_SEARCH CAP_SYS_PTRACE CAP_NET_RAW

[Install]
WantedBy=multi-user.target
EOF

rm -f "${STATE_DIR}/installed.sha256" # written by installers before releases were signed
systemctl daemon-reload
systemctl enable xampulse-agent.service >/dev/null 2>&1 || true
systemctl restart xampulse-agent.service
log "installed release ${RELEASE}"
# A new agent registers within seconds; wait briefly for its token so this run is reported too.
for _ in 1 2 3 4 5 6 7 8 9 10; do
  [ -s "${STATE_DIR}/access-token" ] && break
  sleep 2
done
report ok

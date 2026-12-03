#!/bin/bash
# XamPulse agent installer for Linux.
# Source of truth for the SSM document body in xamops-xampulse*.yml and for GET /agentinstall/xampulse.sh.
# It contains no secret: the agent proves its identity later with its own instance-profile credentials.
# {{ ReleaseBaseUrl }} and {{ DesiredStateUrl }} are SSM document parameters (replaced by Systems Manager)
# or replaced by the XamOps server when the script is served directly.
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

# --- application tracing (Grafana Beyla, eBPF) --------------------------------------------------
# Traces every program on this host that listens on a port (HTTP, gRPC, SQL, Redis calls between apps and containers),
# with no change to the apps, and sends the spans to the XamPulse agent on this host (127.0.0.1:4318), which redacts
# query strings and secrets before anything leaves. It sends request metadata (paths, status codes, SQL statements),
# never request or response bodies. eBPF needs root, so it runs in its own unit; the agent itself stays unprivileged.
# An administrator can switch it off in XamPulse Setup: the server then answers OFF for this instance and it is removed.
TRACER_UNIT="/etc/systemd/system/xampulse-beyla.service"
TRACER_UNIT_VERSION="1"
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

# Needs ARCH, TMP, RELEASE_URL and the verified SHA256SUMS. Never fails the agent install: every problem is logged and skipped.
apply_tracer() {
  TRACING="$(curl -fsS --max-time 10 -G "${DESIRED_STATE_URL}" --data-urlencode "accountId=${ACCOUNT_ID}" \
    --data-urlencode "instanceId=${INSTANCE_ID}" --data-urlencode "feature=ebpf" 2>/dev/null | tr -d '[:space:]' || true)"
  case "${TRACING}" in
    OFF) remove_tracer; log "application tracing is off for this server"; return 0 ;;
    ON) ;;
    *) log "application tracing: no answer from the server; left as it is"; return 0 ;;
  esac
  if [ ! -r /sys/kernel/btf/vmlinux ]; then
    log "application tracing needs a Linux kernel with BTF (5.8 or later); not installed"
    return 0
  fi
  # A Beyla installed outside XamPulse already traces this host: a second one would double every span.
  if pgrep -x beyla >/dev/null 2>&1 || systemctl is-active --quiet beyla.service 2>/dev/null; then
    remove_tracer
    log "a Beyla installed outside XamPulse is running; it already traces this host"
    return 0
  fi
  if ! command -v tar >/dev/null 2>&1; then
    log "application tracing needs tar; not installed"
    return 0
  fi
  # Grafana's own release archive, unchanged: its checksum here is the one Grafana publishes, and it carries the
  # Apache-2.0 LICENSE and NOTICE, which are kept next to the binary.
  TRACER_FILE="xampulse-beyla_linux_${ARCH}.tar.gz"
  TRACER_EXPECTED="$(grep "[[:space:]]${TRACER_FILE}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
  if [ -z "${TRACER_EXPECTED}" ]; then
    log "this release has no ${TRACER_FILE}; application tracing not installed"
    return 0
  fi
  if [ "$(cat "${TRACER_SHA_FILE}" 2>/dev/null)" = "${TRACER_EXPECTED}" ] \
     && grep -qx "# xampulse-beyla-unit-version: ${TRACER_UNIT_VERSION}" "${TRACER_UNIT}" 2>/dev/null \
     && [ -r "${TRACER_CONFIG}" ] && systemctl is-active --quiet xampulse-beyla.service; then
    return 0
  fi
  curl -fsS --max-time 300 -o "${TMP}/${TRACER_FILE}" "${RELEASE_URL}/${TRACER_FILE}" || true
  if [ "$(sha256sum "${TMP}/${TRACER_FILE}" 2>/dev/null | cut -d' ' -f1)" != "${TRACER_EXPECTED}" ]; then
    log "checksum mismatch for ${TRACER_FILE}; application tracing not installed"
    return 0
  fi
  mkdir -p "${TMP}/tracer"
  if ! tar -xzf "${TMP}/${TRACER_FILE}" -C "${TMP}/tracer" beyla LICENSE NOTICE >/dev/null 2>&1 \
     || [ ! -f "${TMP}/tracer/beyla" ]; then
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
  cat > "${TRACER_CONFIG}" <<EOF
# Written by the XamPulse installer (tracer unit version ${TRACER_UNIT_VERSION}); changes here are overwritten.
discovery:
  instrument:
    - open_ports: 1-65535
  exclude_instrument:
    - exe_path: "*xampulse-*"
routes:
  unmatched: heuristic
EOF
  chmod 0644 "${TRACER_CONFIG}"
  # Context propagation stays off (Grafana's default): with it Beyla would add headers and TCP options to this
  # server's outgoing traffic. Each service's requests, endpoints, latency and SQL are traced without it.
  cat > "${TRACER_UNIT}" <<EOF
# xampulse-beyla-unit-version: ${TRACER_UNIT_VERSION}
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
Environment=BEYLA_BPF_CONTEXT_PROPAGATION=disabled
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
  log "application tracing installed"
}

# --- a server started from an image of another connected server ----------------------------------
# The agent keeps its login under STATE_DIR, and the login names the server it was issued to (the subject of the access
# token, a JWT). An image made from a connected server carries that login, so every server started from it reports as
# the original one and never appears under its own name. Prints the instance ID the stored login belongs to, or
# nothing. The token is only read here, never trusted: the server checks every token it receives.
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
    i-|i-*[!0-9a-f]*) ;;
    i-*) printf '%s' "${XP_OWNER}" ;;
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

# --- instance identity from IMDSv2 only (no IMDSv1 fallback) ---------------------------------
IMDS_TOKEN="$(curl -fsS --max-time 3 -X PUT "http://169.254.169.254/latest/api/token" \
  -H "X-aws-ec2-metadata-token-ttl-seconds: 60" 2>/dev/null || true)"
if [ -z "${IMDS_TOKEN}" ]; then
  log "IMDSv2 token unavailable; not an EC2 instance or IMDS is disabled. Nothing to do."
  exit 0
fi
IDENTITY="$(curl -fsS --max-time 3 -H "X-aws-ec2-metadata-token: ${IMDS_TOKEN}" \
  "http://169.254.169.254/latest/dynamic/instance-identity/document" 2>/dev/null || true)"
json_field() { echo "${IDENTITY}" | sed -n "s/.*\"$1\"[[:space:]]*:[[:space:]]*\"\([^\"]*\)\".*/\1/p" | head -n 1; }
ACCOUNT_ID="$(json_field accountId)"
INSTANCE_ID="$(json_field instanceId)"
if [ -z "${ACCOUNT_ID}" ] || [ -z "${INSTANCE_ID}" ]; then
  log "could not read the instance identity document. Nothing to do."
  exit 0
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
  exit 1
fi

# Release signature: required. Without a valid one nothing is installed, replaced or removed, and an agent that is
# already running keeps running.
if ! command -v openssl >/dev/null 2>&1 || ! command -v base64 >/dev/null 2>&1; then
  log "openssl and base64 are needed to check the release signature; nothing installed or changed"
  exit 1
fi
if ! curl -fsS --max-time 60 -o "${TMP}/SHA256SUMS.sig" "${RELEASE_URL}/SHA256SUMS.sig" \
   || ! verify_release "${TMP}/SHA256SUMS" "${TMP}/SHA256SUMS.sig"; then
  log "release ${RELEASE} is not signed by XamOps (SHA256SUMS.sig missing or invalid); nothing installed or changed"
  exit 1
fi
log "release ${RELEASE}: signature verified"

AGENT_SHA="$(grep "[[:space:]]${AGENT_FILE}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
COLLECTOR_SHA="$(grep "[[:space:]]${COLLECTOR_FILE}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
if [ -z "${AGENT_SHA}" ] || [ -z "${COLLECTOR_SHA}" ]; then
  log "release ${RELEASE} has no ${AGENT_FILE} or ${COLLECTOR_FILE}; nothing installed or changed"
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
  exit 0
fi

for f in "${AGENT_FILE}" "${COLLECTOR_FILE}"; do
  curl -fsS --max-time 300 -o "${TMP}/${f}" "${RELEASE_URL}/${f}"
  EXPECTED="$(grep "[[:space:]]${f}\$" "${TMP}/SHA256SUMS" | head -n 1 | cut -d' ' -f1)"
  ACTUAL="$(sha256sum "${TMP}/${f}" | cut -d' ' -f1)"
  if [ -z "${EXPECTED}" ] || [ "${EXPECTED}" != "${ACTUAL}" ]; then
    log "checksum mismatch for ${f}; aborting"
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

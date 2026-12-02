#!/usr/bin/env bash
# XamPulse on UAT, part 1 of 2: the XamPulse box (XamOps-UAT-OpenObserve, 10.30.21.229). Runs ClickHouse and the
# OpenTelemetry gateway as containers, listening on the box's private IP only. Part 2 (setup-app-host.sh) points the
# app host's nginx and backend at it.
#
#   sudo bash deploy/xampulse/uat/setup-clickhouse-host.sh        (from a copy of the repo's deploy/xampulse folder)
#
# Safe to run again: the passwords and the data are kept and the two containers are recreated. At the end it prints
# one line to paste on the app host, which carries this box's address and the two ClickHouse passwords.
# The box's security group must admit TCP 8123 (ClickHouse) and 4318 (gateway) from the app host only: the gateway
# trusts the tenant headers nginx stamps after checking the agent's token. See deploy/xampulse/uat/README.md.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
DIR=${XP_DIR:-/etc/xamops-xampulse}   # never /opt/xampulse: the agent's installer deletes that folder
NET=${XP_NETWORK:-xampulse}
# Docker's name lookup between containers failed on UAT's box (the gateway could not resolve "clickhouse", and an
# /etc/hosts entry did not help), so ClickHouse gets a fixed address on a fixed subnet and the gateway's config names
# that address: no name lookup involved.
SUBNET=${XP_SUBNET:-172.29.77.0/24}
CH_IP=${XP_CH_IP:-172.29.77.10}
CH_IMAGE=clickhouse/clickhouse-server:25.8.33.6
GW_IMAGE=otel/opentelemetry-collector-contrib:0.131.0

say() { printf '\n== %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

[ "$DIR" != /etc/xamops-xampulse ] || [ "$(id -u)" = 0 ] || die "run as root (sudo bash $0)"
command -v openssl >/dev/null || die "openssl is not installed"
command -v curl >/dev/null || die "curl is not installed"
[ -f "$HERE/clickhouse/config.d/xampulse-uat.xml" ] && [ -f "$HERE/../otel-gateway.yaml" ] \
  || die "run it from a copy of the repo's deploy/xampulse folder (needs uat/ and otel-gateway.yaml)"

if ! command -v docker >/dev/null; then
  say "Installing Docker"
  if command -v dnf >/dev/null; then dnf install -y docker >/dev/null; else yum install -y docker >/dev/null; fi
fi
systemctl is-active --quiet docker 2>/dev/null || systemctl enable --now docker >/dev/null 2>&1 || true
docker info >/dev/null 2>&1 || die "Docker is not running"

# The private IP to listen on (never the public one).
BIND_IP=${XP_BIND_IP:-}
if [ -z "$BIND_IP" ]; then
  tok=$(curl -s -m 2 -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60' || true)
  BIND_IP=$(curl -s -m 2 -H "X-aws-ec2-metadata-token: $tok" http://169.254.169.254/latest/meta-data/local-ipv4 || true)
fi
[ -n "$BIND_IP" ] || BIND_IP=$(hostname -I 2>/dev/null | awk '{print $1}')
[ -n "$BIND_IP" ] || die "could not find this box's private IP; set XP_BIND_IP"
ADDRESS=${XP_ADVERTISE_IP:-$BIND_IP}   # what the app host connects to (the same IP on UAT)
echo "listening on $BIND_IP"

root=$(docker info -f '{{.DockerRootDir}}' 2>/dev/null || echo /var/lib/docker)
free_gb=$(df -Pk "$root" 2>/dev/null | awk 'NR==2 {print int($4 / 1048576)}' || true)
if [ -n "$free_gb" ] && [ "$free_gb" -lt 10 ]; then
  die "only ${free_gb} GB free under $root; XamPulse needs at least 10 GB"
fi
echo "disk: ${free_gb:-?} GB free under $root"

say "Files in $DIR"
install -d -m 750 "$DIR" "$DIR/clickhouse/config.d" "$DIR/clickhouse/users.d"
install -m 644 "$HERE/clickhouse/config.d/xampulse-uat.xml" "$DIR/clickhouse/config.d/xampulse-uat.xml"
install -m 644 "$HERE/clickhouse/users.d/xampulse-uat.xml" "$DIR/clickhouse/users.d/xampulse-uat.xml"
sed "s#tcp://clickhouse:9000#tcp://$CH_IP:9000#" "$HERE/../otel-gateway.yaml" > "$DIR/otel-gateway.yaml"
chmod 644 "$DIR/otel-gateway.yaml"
grep -q "tcp://$CH_IP:9000" "$DIR/otel-gateway.yaml" || die "could not point the gateway at $CH_IP"
if [ ! -f "$DIR/clickhouse.env" ]; then
  echo "generating the ClickHouse passwords"
  ( umask 077
    printf 'XP_CH_WRITER_PASSWORD=%s\nXP_CH_READER_PASSWORD=%s\n' "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" \
      > "$DIR/clickhouse.env" )
else
  echo "keeping the ClickHouse passwords in $DIR/clickhouse.env"
fi
# shellcheck disable=SC1091
. "$DIR/clickhouse.env"

say "Network $NET ($SUBNET, ClickHouse at $CH_IP)"
current=$(docker network inspect -f '{{range .IPAM.Config}}{{.Subnet}}{{end}}' "$NET" 2>/dev/null || true)
if [ "$current" != "$SUBNET" ]; then
  docker rm -f xampulse-clickhouse xampulse-otel-gateway >/dev/null 2>&1 || true   # only these two use it
  [ -z "$current" ] || docker network rm "$NET" >/dev/null
  docker network create --subnet "$SUBNET" "$NET" >/dev/null
fi

say "ClickHouse (xampulse-clickhouse: 2.5 GiB, data in the xampulse-clickhouse-data volume, $BIND_IP:8123)"
docker volume create xampulse-clickhouse-data >/dev/null
docker rm -f xampulse-clickhouse >/dev/null 2>&1 || true
docker run -d --name xampulse-clickhouse \
  --network "$NET" --ip "$CH_IP" --network-alias clickhouse \
  --restart unless-stopped \
  --memory=2560m --memory-swap=2560m \
  --ulimit nofile=262144:262144 \
  --log-driver json-file --log-opt max-size=20m --log-opt max-file=3 \
  -p "$BIND_IP:8123:8123" \
  -e XP_CH_WRITER_PASSWORD="$XP_CH_WRITER_PASSWORD" \
  -v xampulse-clickhouse-data:/var/lib/clickhouse \
  -v "$DIR/clickhouse/config.d/xampulse-uat.xml:/etc/clickhouse-server/config.d/xampulse-uat.xml:ro" \
  -v "$DIR/clickhouse/users.d/xampulse-uat.xml:/etc/clickhouse-server/users.d/xampulse-uat.xml:ro" \
  "$CH_IMAGE" >/dev/null
ch() { docker exec -i xampulse-clickhouse clickhouse-client --user xp_writer --password "$XP_CH_WRITER_PASSWORD" "$@"; }
# Up means three answers in a row: a server that has just started can still restart once.
ok=0
for i in $(seq 1 90); do
  if ch -q 'SELECT 1' >/dev/null 2>&1; then ok=$((ok + 1)); else ok=0; fi
  [ "$ok" -ge 3 ] && break
  [ "$i" = 90 ] && { docker logs --tail 40 xampulse-clickhouse; die "ClickHouse did not start"; }
  sleep 2
done
version=$(ch -q 'SELECT version()')
cap=$(ch -q "SELECT formatReadableSize(toUInt64(value)) FROM system.server_settings WHERE name = 'max_server_memory_usage'")
echo "ClickHouse $version is up; it stops at $cap"

# The reader: an SQL user whose only role is xp_reader_role (SELECT on xp_* tables, tenant row policies, a bounded
# profile). The backend's migrations (V006, V009) fill in the role when it starts; creating it first is harmless.
ch --multiquery <<SQL
CREATE DATABASE IF NOT EXISTS xampulse;
CREATE ROLE IF NOT EXISTS xp_reader_role;
CREATE USER IF NOT EXISTS xp_reader IDENTIFIED WITH sha256_password BY '$XP_CH_READER_PASSWORD' DEFAULT DATABASE xampulse;
ALTER USER xp_reader IDENTIFIED WITH sha256_password BY '$XP_CH_READER_PASSWORD';
GRANT xp_reader_role TO xp_reader;
SET DEFAULT ROLE xp_reader_role TO xp_reader;
SQL
echo "reader user xp_reader is ready"

say "OTel gateway (xampulse-otel-gateway: 384 MiB, $BIND_IP:4318)"
docker rm -f xampulse-otel-gateway >/dev/null 2>&1 || true
docker run -d --name xampulse-otel-gateway \
  --network "$NET" --add-host "clickhouse:$CH_IP" \
  --restart unless-stopped \
  --memory=384m --memory-swap=384m \
  --log-driver json-file --log-opt max-size=20m --log-opt max-file=3 \
  -p "$BIND_IP:4318:4318" \
  -e GOMEMLIMIT=320MiB \
  -e XP_CH_WRITER_PASSWORD="$XP_CH_WRITER_PASSWORD" \
  -v "$DIR/otel-gateway.yaml:/etc/otelcol/otel-gateway.yaml:ro" \
  "$GW_IMAGE" --config=/etc/otelcol/otel-gateway.yaml >/dev/null
sleep 3
[ "$(docker inspect -f '{{.State.Running}}' xampulse-otel-gateway)" = true ] \
  || { docker logs --tail 40 xampulse-otel-gateway; die "the gateway is not running"; }
echo "gateway is running"
sleep 5
if docker logs --since 10s xampulse-otel-gateway 2>&1 | grep -q 'Exporting failed'; then
  docker logs --since 10s xampulse-otel-gateway 2>&1 | grep 'Exporting failed' | tail -2
  die "the gateway cannot write to ClickHouse"
fi

say "Checks from this box"
[ "$(curl -s -m 5 "http://$ADDRESS:8123/ping")" = "Ok." ] && echo "ClickHouse answers on $ADDRESS:8123" \
  || die "ClickHouse does not answer on $ADDRESS:8123"
code=$(curl -s -o /dev/null -m 5 -w '%{http_code}' "http://$ADDRESS:4318/" || true)
[ "$code" != 000 ] && echo "gateway answers on $ADDRESS:4318" || die "the gateway does not answer on $ADDRESS:4318"

say "Done. Paste this ONE line on the app host (10.30.21.26) as root, then run setup-app-host.sh there:"
line=$(printf 'XP_CH_HOST=%s\nXP_CH_WRITER_PASSWORD=%s\nXP_CH_READER_PASSWORD=%s\n' \
  "$ADDRESS" "$XP_CH_WRITER_PASSWORD" "$XP_CH_READER_PASSWORD" | base64 | tr -d '\n')
echo
echo "mkdir -p -m 750 /etc/xamops-xampulse && echo '$line' | base64 -d > /etc/xamops-xampulse/clickhouse.env && chmod 600 /etc/xamops-xampulse/clickhouse.env && echo saved"
echo
echo "(It carries the two ClickHouse passwords: clear this terminal afterwards with 'clear'.)"

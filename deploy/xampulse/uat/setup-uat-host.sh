#!/usr/bin/env bash
# XamPulse on the UAT app host: ClickHouse and the OpenTelemetry gateway as containers on xamops-network, the secrets
# the backend needs (in an env file the xamops-service deploy passes to `docker run`), and the nginx ingest routes.
#
#   sudo bash deploy/xampulse/uat/setup-uat-host.sh        (run from a copy of the repo's deploy/xampulse folder)
#
# Safe to run again: secrets and data are kept, the two XamPulse containers are recreated, and nginx is only changed
# when it has no XamPulse routes yet (backed up first, rolled back if `nginx -t` fails). Nothing is published on a
# host port. See deploy/xampulse/uat/README.md.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
DIR=${XP_DIR:-/opt/xampulse}
NET=${XP_NETWORK:-xamops-network}
NGINX_CONTAINER=${XP_NGINX_CONTAINER-api-gateway}   # empty: leave nginx alone
DEPLOY_USER=${XP_DEPLOY_USER:-ec2-user}              # the user CI deploys xamops-service as
CH_IMAGE=clickhouse/clickhouse-server:25.8.33.6
GW_IMAGE=otel/opentelemetry-collector-contrib:0.131.0

say() { printf '\n== %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

[ "$DIR" != /opt/xampulse ] || [ "$(id -u)" = 0 ] || die "run as root (sudo bash $0)"
command -v docker >/dev/null || die "docker is not installed"
command -v openssl >/dev/null || die "openssl is not installed"
[ -f "$HERE/clickhouse/config.d/xampulse-uat.xml" ] && [ -f "$HERE/../otel-gateway.yaml" ] \
  || die "run it from a copy of the repo's deploy/xampulse folder (needs uat/ and otel-gateway.yaml)"

# ClickHouse keeps its data in a Docker volume on the host's disk, next to everything else.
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
install -m 644 "$HERE/../otel-gateway.yaml" "$DIR/otel-gateway.yaml"

# Generated once and kept: changing them later means updating ClickHouse, nginx and the backend together.
if [ ! -f "$DIR/secrets.env" ]; then
  say "Generating secrets (ClickHouse passwords, the nginx-to-backend secret, the agent token key pair)"
  ( umask 077
    printf 'XP_CH_WRITER_PASSWORD=%s\nXP_CH_READER_PASSWORD=%s\nXP_INTERNAL_SECRET=%s\n' \
      "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" > "$DIR/secrets.env"
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$DIR/agent-jwt.key" 2>/dev/null
    openssl pkey -in "$DIR/agent-jwt.key" -pubout -out "$DIR/agent-jwt.pub" )
else
  say "Keeping the secrets already in $DIR/secrets.env"
fi
# shellcheck disable=SC1091
. "$DIR/secrets.env"
oneline() { grep -v -- '-----' "$1" | tr -d '\n\r '; }

# The backend's XamPulse settings. The xamops-service deploy adds `--env-file` for this file when it exists, so
# XamPulse is on in UAT exactly when this file is there. Non-secret settings are in application-uat.properties.
( umask 027
  cat > "$DIR/backend.env" <<EOF
XAMPULSE_ENABLED=true
XAMPULSE_CLICKHOUSE_READER_PASSWORD=$XP_CH_READER_PASSWORD
XAMPULSE_CLICKHOUSE_WRITER_PASSWORD=$XP_CH_WRITER_PASSWORD
XAMPULSE_INTERNAL_SECRET=$XP_INTERNAL_SECRET
XAMPULSE_JWT_PRIVATE_KEY_PEM=$(oneline "$DIR/agent-jwt.key")
XAMPULSE_JWT_PUBLIC_KEY_PEM=$(oneline "$DIR/agent-jwt.pub")
EOF
)
if getent group docker >/dev/null 2>&1; then
  chgrp docker "$DIR" "$DIR/backend.env"   # the deploy user is in the docker group; docker run reads the file as it
  if id -nG "$DEPLOY_USER" 2>/dev/null | grep -qw docker; then :; else
    echo "WARNING: $DEPLOY_USER is not in the docker group, so the deploy cannot read $DIR/backend.env"
  fi
fi
chmod 640 "$DIR/backend.env"

say "Network $NET"
docker network inspect "$NET" >/dev/null 2>&1 || docker network create "$NET" >/dev/null

say "ClickHouse (xampulse-clickhouse: 2 GiB, 1 CPU, data in the xampulse-clickhouse-data volume)"
docker volume create xampulse-clickhouse-data >/dev/null
docker rm -f xampulse-clickhouse >/dev/null 2>&1 || true
docker run -d --name xampulse-clickhouse \
  --network "$NET" --network-alias clickhouse \
  --restart unless-stopped \
  --memory=2g --memory-swap=2g --cpus=1 \
  --ulimit nofile=262144:262144 \
  --log-driver json-file --log-opt max-size=20m --log-opt max-file=3 \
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

say "OTel gateway (xampulse-otel-gateway: 384 MiB)"
docker rm -f xampulse-otel-gateway >/dev/null 2>&1 || true
docker run -d --name xampulse-otel-gateway \
  --network "$NET" \
  --restart unless-stopped \
  --memory=384m --memory-swap=384m \
  --log-driver json-file --log-opt max-size=20m --log-opt max-file=3 \
  -e GOMEMLIMIT=320MiB \
  -e XP_CH_WRITER_PASSWORD="$XP_CH_WRITER_PASSWORD" \
  -v "$DIR/otel-gateway.yaml:/etc/otelcol/otel-gateway.yaml:ro" \
  "$GW_IMAGE" --config=/etc/otelcol/otel-gateway.yaml >/dev/null
sleep 3
[ "$(docker inspect -f '{{.State.Running}}' xampulse-otel-gateway)" = true ] \
  || { docker logs --tail 40 xampulse-otel-gateway; die "the gateway is not running"; }
echo "gateway is running"

if [ -z "$NGINX_CONTAINER" ]; then
  say "nginx skipped (XP_NGINX_CONTAINER is empty)"
else
  say "nginx ($NGINX_CONTAINER)"
  docker inspect "$NGINX_CONTAINER" >/dev/null 2>&1 || die "no container named $NGINX_CONTAINER"
  docker inspect -f '{{json .NetworkSettings.Networks}}' "$NGINX_CONTAINER" | grep -q "\"$NET\"" \
    || die "$NGINX_CONTAINER is not on $NET, so it cannot reach the gateway"
  CONF=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/etc/nginx/conf.d/default.conf"}}{{.Source}}{{end}}{{end}}' "$NGINX_CONTAINER")
  [ -n "$CONF" ] && [ -f "$CONF" ] || die "could not find the host file mounted at /etc/nginx/conf.d/default.conf; add uat/nginx-xampulse.conf.template by hand"
  echo "config: $CONF"
  if grep -q 'xampulse-ingest' "$CONF"; then
    echo "it already has XamPulse routes: left as it is (compare with uat/nginx-xampulse.conf.template)"
  else
    BACKUP="$CONF.bak-$(date +%Y%m%d%H%M%S)"
    cp -p "$CONF" "$BACKUP"
    NEW=$(mktemp)
    if ! python3 - "$CONF" "$HERE/nginx-xampulse.conf.template" "$XP_INTERNAL_SECRET" > "$NEW" <<'PY'
import re, sys
conf, snippet, secret = open(sys.argv[1]).read(), open(sys.argv[2]).read(), sys.argv[3]
if not re.search(r'^\s*upstream\s+xamops_service\s*\{', conf, re.M):
    sys.exit("no 'upstream xamops_service' block: the auth route needs it")
spots = [m.start() for m in re.finditer(r'^[ \t]*location\s+/\s*\{', conf, re.M)]
if len(spots) != 1:
    sys.exit("expected exactly one 'location / {' to insert before, found %d" % len(spots))
sys.stdout.write(conf[:spots[0]] + snippet.replace('__XP_INTERNAL_SECRET__', secret) + conf[spots[0]:])
PY
    then
      rm -f "$NEW"; die "nginx left unchanged; add uat/nginx-xampulse.conf.template by hand (backup: $BACKUP)"
    fi
    cat "$NEW" > "$CONF"   # write in place: the file is bind-mounted, a new inode would not reach the container
    rm -f "$NEW"
    if docker exec "$NGINX_CONTAINER" nginx -t >/dev/null 2>&1; then
      docker exec "$NGINX_CONTAINER" nginx -s reload >/dev/null 2>&1
      sleep 2   # the old workers answer for a moment after a reload
      echo "routes added and nginx reloaded (backup: $BACKUP)"
    else
      docker exec "$NGINX_CONTAINER" nginx -t || true
      cat "$BACKUP" > "$CONF"
      die "nginx -t failed: the previous config was restored"
    fi
  fi
  code=$(curl -s -o /dev/null -m 10 -w '%{http_code}' -X POST -H 'Content-Type: application/json' --data '{}' \
    http://127.0.0.1/xampulse-ingest/v1/logs || true)
  case "$code" in
    401) echo "ingest route: 401 without a token, as it should once the backend runs XamPulse" ;;
    500) echo "ingest route: 500 = nginx is ready but the backend does not run XamPulse yet (deploy xamops-service next)" ;;
    *)   echo "ingest route answered $code (expected 401, or 500 before the backend deploy): check the nginx config" ;;
  esac
fi

say "Done"
cat <<EOF
Next:
  1. Deploy xamops-service (re-run the UAT deploy job). It reads $DIR/backend.env, turns XamPulse on and creates
     the ClickHouse tables at startup. Then this should answer 401:
       curl -s -o /dev/null -w '%{http_code}\n' -X POST http://127.0.0.1/xampulse-ingest/v1/logs
  2. In UAT, XamPulse > Setup: connect the AWS account and apply the parameters it shows to the existing stack.
Secrets stay in $DIR (secrets.env, agent-jwt.key: root only; backend.env: root and the docker group).
EOF

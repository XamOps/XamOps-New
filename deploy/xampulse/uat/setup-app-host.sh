#!/usr/bin/env bash
# XamPulse on UAT, part 2 of 2: the app host (XamOps-UAT-Application, 10.30.21.26). Starts no containers here. It
#   - writes /etc/xamops-xampulse/backend.env, which the xamops-service deploy passes to `docker run` (XamPulse is on in UAT
#     exactly when that file exists): the ClickHouse address and passwords, the nginx-to-backend secret and the agent
#     token key pair;
#   - checks this host can reach ClickHouse and the gateway on the XamPulse box;
#   - adds the /xampulse-ingest/, /_xp_auth and /xampulse-ws/ routes to the nginx config mounted into api-gateway
#     (backed up first, rolled back if `nginx -t` fails; left alone once it has them).
#
#   First paste the one line setup-clickhouse-host.sh printed (it writes /etc/xamops-xampulse/clickhouse.env), then:
#   sudo bash deploy/xampulse/uat/setup-app-host.sh
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
DIR=${XP_DIR:-/etc/xamops-xampulse}   # never /opt/xampulse: the agent's installer deletes that folder
NGINX_CONTAINER=${XP_NGINX_CONTAINER-api-gateway}   # empty: leave nginx alone
DEPLOY_USER=${XP_DEPLOY_USER:-ec2-user}              # the user CI deploys xamops-service as

say() { printf '\n== %s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

[ "$DIR" != /etc/xamops-xampulse ] || [ "$(id -u)" = 0 ] || die "run as root (sudo bash $0)"
command -v openssl >/dev/null || die "openssl is not installed"
command -v curl >/dev/null || die "curl is not installed"
[ -f "$HERE/nginx-xampulse.conf.template" ] || die "run it from a copy of the repo's deploy/xampulse folder"
[ -f "$DIR/clickhouse.env" ] || die "$DIR/clickhouse.env is missing: paste the line setup-clickhouse-host.sh printed first"
# shellcheck disable=SC1091
. "$DIR/clickhouse.env"
[ -n "${XP_CH_HOST:-}" ] && [ -n "${XP_CH_WRITER_PASSWORD:-}" ] && [ -n "${XP_CH_READER_PASSWORD:-}" ] \
  || die "$DIR/clickhouse.env is incomplete: paste the line from setup-clickhouse-host.sh again"
GATEWAY="$XP_CH_HOST:4318"

say "Reaching the XamPulse box ($XP_CH_HOST)"
[ "$(curl -s -m 5 "http://$XP_CH_HOST:8123/ping" || true)" = "Ok." ] \
  || die "cannot reach ClickHouse at $XP_CH_HOST:8123: allow TCP 8123 from this host in the XamPulse box's security group"
for u in xp_reader xp_writer; do
  pw=$XP_CH_READER_PASSWORD; [ "$u" = xp_writer ] && pw=$XP_CH_WRITER_PASSWORD
  [ "$(curl -s -m 5 -u "$u:$pw" --data-binary 'SELECT 1' "http://$XP_CH_HOST:8123/" || true)" = 1 ] \
    || die "ClickHouse refused $u: re-run setup-clickhouse-host.sh and paste its line here again"
done
echo "ClickHouse answers and accepts the reader and the writer"
code=$(curl -s -o /dev/null -m 5 -w '%{http_code}' "http://$GATEWAY/" || true)
[ "$code" != 000 ] || die "cannot reach the gateway at $GATEWAY: allow TCP 4318 from this host in the XamPulse box's security group"
echo "the gateway answers"

say "Secrets in $DIR"
install -d -m 750 "$DIR"
if [ ! -f "$DIR/app-secrets.env" ]; then
  echo "generating the nginx-to-backend secret and the agent token key pair"
  ( umask 077
    printf 'XP_INTERNAL_SECRET=%s\n' "$(openssl rand -hex 32)" > "$DIR/app-secrets.env"
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$DIR/agent-jwt.key" 2>/dev/null
    openssl pkey -in "$DIR/agent-jwt.key" -pubout -out "$DIR/agent-jwt.pub" )
else
  echo "keeping the secrets already in $DIR/app-secrets.env"
fi
# shellcheck disable=SC1091
. "$DIR/app-secrets.env"
oneline() { grep -v -- '-----' "$1" | tr -d '\n\r '; }
( umask 027
  cat > "$DIR/backend.env" <<EOF
XAMPULSE_ENABLED=true
XAMPULSE_CLICKHOUSE_URL=jdbc:clickhouse://$XP_CH_HOST:8123/xampulse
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
echo "wrote $DIR/backend.env"

if [ -z "$NGINX_CONTAINER" ]; then
  say "nginx skipped (XP_NGINX_CONTAINER is empty)"
else
  say "nginx ($NGINX_CONTAINER)"
  docker inspect "$NGINX_CONTAINER" >/dev/null 2>&1 || die "no container named $NGINX_CONTAINER"
  CONF=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/etc/nginx/conf.d/default.conf"}}{{.Source}}{{end}}{{end}}' "$NGINX_CONTAINER")
  [ -n "$CONF" ] && [ -f "$CONF" ] || die "could not find the host file mounted at /etc/nginx/conf.d/default.conf; add uat/nginx-xampulse.conf.template by hand"
  echo "config: $CONF"
  if grep -q 'xampulse-ingest' "$CONF"; then
    echo "it already has XamPulse routes: left as it is (compare with uat/nginx-xampulse.conf.template)"
  else
    BACKUP="$CONF.bak-$(date +%Y%m%d%H%M%S)"
    cp -p "$CONF" "$BACKUP"
    NEW=$(mktemp)
    if ! python3 - "$CONF" "$HERE/nginx-xampulse.conf.template" "$XP_INTERNAL_SECRET" "$GATEWAY" > "$NEW" <<'PY'
import re, sys
conf, snippet, secret, gateway = open(sys.argv[1]).read(), open(sys.argv[2]).read(), sys.argv[3], sys.argv[4]
if not re.search(r'^\s*upstream\s+xamops_service\s*\{', conf, re.M):
    sys.exit("no 'upstream xamops_service' block: the auth route needs it")
spots = [m.start() for m in re.finditer(r'^[ \t]*location\s+/\s*\{', conf, re.M)]
if len(spots) != 1:
    sys.exit("expected exactly one 'location / {' to insert before, found %d" % len(spots))
snippet = snippet.replace('__XP_INTERNAL_SECRET__', secret).replace('__XP_GATEWAY__', gateway)
sys.stdout.write(conf[:spots[0]] + snippet + conf[spots[0]:])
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
Next: deploy xamops-service (re-run the UAT deploy job). It reads $DIR/backend.env, turns XamPulse on and creates the
ClickHouse tables at startup. Then this should answer 401:
  curl -s -o /dev/null -w '%{http_code}\n' -X POST http://127.0.0.1/xampulse-ingest/v1/logs
EOF

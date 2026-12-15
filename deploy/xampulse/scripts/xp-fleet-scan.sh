#!/usr/bin/env bash
# XamPulse Phase 0 fleet check: which roles do the hosts XamPulse watches actually play?
#
# READ-ONLY. It runs SELECT statements only:
#   - PostgreSQL: one read of xp_agent (which hosts are enrolled), as the app's own DB user. The credentials come from
#     the Secrets Manager secret the backend uses, read through this host's role; the address is the one the running
#     xamops-service container uses.
#   - ClickHouse: as the reader user xp_reader, one tenant at a time (SQL_xp_tenant, the same row policy the app uses).
# It changes nothing, installs nothing and prints no password, IP address, log line or command line.
#
# Run as root on the XamOps app host (UAT: XamOps-UAT-Application; prod: an app server):
#   bash xp-fleet-scan.sh            # last 72 hours
#   bash xp-fleet-scan.sh 168        # last 7 days
# It writes two files in /tmp and prints the summary. Paste the summary back; the raw file stays on the host.
#
# Overrides (normally not needed): XP_DB_SECRET (secret name), XP_CH_BASE (http://host:8123), XP_CH_USER,
# XP_CH_PASSWORD, XP_AGENTS_FILE (a TSV of agents instead of the Postgres read; used to test this script).
# Tests: fleet-scan/test_xp_fleet_scan.py (the role rules) and fleet-scan/it.sh (end to end on a throwaway ClickHouse).
set -uo pipefail

HOURS="${1:-72}"
case "$HOURS" in '' | *[!0-9]*) echo "usage: $0 [hours]" >&2; exit 2 ;; esac
[ "$HOURS" -ge 1 ] && [ "$HOURS" -le 336 ] || { echo "hours must be 1..336 (raw points are kept 14 days)" >&2; exit 2; }

STAMP=$(date -u +%Y%m%dT%H%MZ)
RAW="${XP_OUT_DIR:-/tmp}/xp-fleet-raw-$STAMP.tsv"
SUM="${XP_OUT_DIR:-/tmp}/xp-fleet-summary-$STAMP.txt"
umask 077
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

die() { echo "xp-fleet-scan: $*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }
have curl || die "curl is not installed"

# ---------------------------------------------------------------------------------------------------------- settings
CENV=""
if [ -z "${XP_CH_BASE:-}" ] || [ -z "${XP_AGENTS_FILE:-}" ]; then
  have docker || die "docker is not installed (this must run on the XamOps app host)"
  CENV=$(docker inspect xamops-service --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null) \
    || die "no xamops-service container on this host"
fi
cenv() { printf '%s\n' "$CENV" | grep -E "^$1=" | tail -1 | cut -d= -f2-; }
fenv() { # a value from the XamPulse env file, when the container does not carry it
  local f
  for f in /etc/xamops-xampulse/backend.env /opt/xampulse/backend.env; do
    [ -r "$f" ] && { grep -E "^$1=" "$f" | tail -1 | cut -d= -f2- | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"; return; }
  done
}
setting() { local v; v=$(cenv "$1"); [ -n "$v" ] || v=$(fenv "$1"); printf '%s' "$v"; }

PROFILE=$(cenv SPRING_PROFILES_ACTIVE)
PROFILE=${PROFILE:-unknown}

# ClickHouse: the reader the backend uses.
if [ -n "${XP_CH_BASE:-}" ]; then
  CH_BASE=$XP_CH_BASE CH_DB=xampulse
else
  jdbc=$(setting XAMPULSE_CLICKHOUSE_URL)
  if [ -z "$jdbc" ]; then
    case "$PROFILE" in
      *prod*) jdbc="jdbc:clickhouse://10.1.11.163:8123/xampulse" ;;
      *uat*) jdbc="jdbc:clickhouse://10.30.21.229:8123/xampulse" ;;
      *) die "XAMPULSE_CLICKHOUSE_URL is not set and the profile ($PROFILE) has no default" ;;
    esac
  fi
  rest=${jdbc#jdbc:}; rest=${rest#clickhouse:}; scheme=http
  case "$rest" in http://*) rest=${rest#http://} ;; https://*) scheme=https; rest=${rest#https://} ;; //*) rest=${rest#//} ;; esac
  case "$jdbc" in *ssl=true*) scheme=https ;; esac
  hostport=${rest%%/*}; dbq=${rest#"$hostport"}; dbq=${dbq#/}; CH_DB=${dbq%%\?*}; CH_DB=${CH_DB:-xampulse}
  CH_BASE="$scheme://$hostport"
fi
CH_USER=${XP_CH_USER:-$(setting XAMPULSE_CLICKHOUSE_READER_USER)}; CH_USER=${CH_USER:-xp_reader}
CH_PASS=${XP_CH_PASSWORD:-$(setting XAMPULSE_CLICKHOUSE_READER_PASSWORD)}
[ -n "$CH_PASS" ] || die "no ClickHouse reader password (XAMPULSE_CLICKHOUSE_READER_PASSWORD) in the container or backend.env"
esc() { local s=${1//\\/\\\\}; printf '%s' "${s//\"/\\\"}"; }
{
  printf 'header = "X-ClickHouse-User: %s"\n' "$(esc "$CH_USER")"
  printf 'header = "X-ClickHouse-Key: %s"\n' "$(esc "$CH_PASS")"
} >"$WORK/ch.cfg"
unset CH_PASS

# Python for the summary (stdlib only): the host's, else a throwaway container.
if have python3; then PY=(python3); else PY=(docker run --rm -i -v "$WORK:$WORK:ro" python:3.12-alpine python3); fi

# --------------------------------------------------------------------------------------------- PostgreSQL: the agents
AGENTS="$WORK/agents.tsv"
if [ -n "${XP_AGENTS_FILE:-}" ]; then
  cp "$XP_AGENTS_FILE" "$AGENTS"
else
  have aws || die "aws CLI is not installed"
  tok=$(curl -s -m 3 -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60')
  REGION=$(curl -s -m 3 -H "X-aws-ec2-metadata-token: $tok" http://169.254.169.254/latest/meta-data/placement/region)
  [ -n "$REGION" ] || REGION=${AWS_REGION:-${AWS_DEFAULT_REGION:-}}
  [ -n "$REGION" ] || die "cannot tell this host's region"
  case "$PROFILE" in *prod*) secret=prod/xamops_db ;; *) secret=uat/xamops_db_uat ;; esac
  secret=${XP_DB_SECRET:-$secret}
  aws secretsmanager get-secret-value --region "$REGION" --secret-id "$secret" --query SecretString --output text \
    >"$WORK/db.json" 2>"$WORK/aws.err" || die "cannot read secret $secret: $(head -c 200 "$WORK/aws.err")"
  "${PY[@]}" - "$WORK/db.json" >"$WORK/db.env" <<'EOF' || die "secret is not the expected JSON"
import json, shlex, sys
d = json.load(open(sys.argv[1]))
for k in ("username", "password", "host", "port", "dbname"):
    print("S_%s=%s" % (k.upper(), shlex.quote(str(d.get(k, "")))))
EOF
  rm -f "$WORK/db.json"
  # shellcheck disable=SC1091
  . "$WORK/db.env"; rm -f "$WORK/db.env"
  url=$(cenv SPRING_DATASOURCE_URL)  # UAT: the container's URL wins over the secret's stale host
  if [ -n "$url" ]; then
    r=${url#jdbc:postgresql://}; hp=${r%%/*}; d=${r#*/}; d=${d%%\?*}
    PGHOST=${hp%%:*}; PGPORT=${hp#*:}; [ "$PGPORT" = "$hp" ] && PGPORT=5432; PGDATABASE=$d
  else
    PGHOST=$S_HOST PGPORT=${S_PORT:-5432} PGDATABASE=$S_DBNAME
  fi
  export PGHOST PGPORT PGDATABASE PGUSER=$S_USERNAME PGPASSWORD=$S_PASSWORD PGCONNECT_TIMEOUT=10
  unset S_PASSWORD
  sql="SELECT a.cloud_account_id, ca.client_id, a.instance_id, a.region, a.state, coalesce(a.agent_version, '-'),
       coalesce(a.collector_version, '-'), coalesce(a.os, '-'), a.collection_level,
       coalesce(to_char(a.last_seen_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI\"Z\"'), '-'),
       CASE WHEN a.last_seen_at > now() - make_interval(hours => $HOURS) THEN 1 ELSE 0 END
       FROM xp_agent a JOIN cloud_account ca ON ca.id = a.cloud_account_id ORDER BY 1, 3"
  if have psql; then
    psql -X -A -t -q -v ON_ERROR_STOP=1 -F "$(printf '\t')" -c "$sql" >"$AGENTS" 2>"$WORK/pg.err"
  else
    docker run --rm -i --network host -e PGHOST -e PGPORT -e PGDATABASE -e PGUSER -e PGPASSWORD -e PGCONNECT_TIMEOUT \
      postgres:16-alpine psql -X -A -t -q -v ON_ERROR_STOP=1 -F "$(printf '\t')" -c "$sql" >"$AGENTS" 2>"$WORK/pg.err"
  fi || die "Postgres read failed: $(head -c 300 "$WORK/pg.err")"
  unset PGPASSWORD
fi

# --------------------------------------------------------------------------------------------- ClickHouse: the signals
# {T} is the tenant (cloud_account id, from Postgres), {H} the window in hours. Demo rows (i-demo*) never count.
declare -a NAMES SQLS
q() { NAMES+=("$1"); SQLS+=("$2"); }
W="tenant_id = {T} AND NOT startsWith(instance_id, 'i-demo')"

q HOST "SELECT instance_id, formatDateTime(max(ts), '%Y-%m-%dT%H:%iZ'), uniqExact(toStartOfHour(ts)),
  round(100 * (1 - avg(value)), 1), round(100 * (1 - quantile(0.05)(value)), 1), round(100 * (1 - min(value)), 1)
FROM xp_metric_points WHERE $W AND metric = 'system.cpu.utilization' AND labels['state'] = 'idle'
  AND ts > now() - INTERVAL {H} HOUR
GROUP BY instance_id ORDER BY instance_id"

q SHAPE "SELECT instance_id, round(stddevPop(b) / nullIf(avg(b), 0), 2), argMax(hr, b), round(100 * max(b), 1),
  round(100 * min(b), 1), round(100 * median(b), 1)
FROM (SELECT instance_id, toHour(ts) AS hr, 1 - avg(value) AS b FROM xp_metric_points
      WHERE $W AND metric = 'system.cpu.utilization' AND labels['state'] = 'idle' AND ts > now() - INTERVAL {H} HOUR
      GROUP BY instance_id, hr)
GROUP BY instance_id ORDER BY instance_id"

q SIZE "SELECT instance_id, maxIf(n, m = 'cores'), round(maxIf(n, m = 'mem') / 1073741824, 1),
  round(maxIf(n, m = 'swap') / 1073741824, 1)
FROM (
  SELECT instance_id, 'cores' AS m, toFloat64(uniqExact(labels['cpu'])) AS n FROM xp_metric_points
  WHERE $W AND metric IN ('xp.cpu.core.utilization', 'system.cpu.time') AND labels['cpu'] != ''
    AND ts > now() - INTERVAL {H} HOUR GROUP BY instance_id, metric
  UNION ALL
  SELECT instance_id, 'mem', sum(v) FROM (SELECT instance_id, labels['kind'] AS k, argMax(value, ts) AS v
    FROM xp_metric_points WHERE $W AND metric = 'xp.memory.usage' AND ts > now() - INTERVAL {H} HOUR
    GROUP BY instance_id, k) GROUP BY instance_id
  UNION ALL
  SELECT instance_id, 'swap', sum(v) FROM (SELECT instance_id, labels['state'] AS k, argMax(value, ts) AS v
    FROM xp_metric_points WHERE $W AND metric = 'xp.memory.swap' AND ts > now() - INTERVAL {H} HOUR
    GROUP BY instance_id, k) GROUP BY instance_id)
GROUP BY instance_id ORDER BY instance_id"

q FAMILIES "SELECT instance_id,
  arrayStringConcat(arraySort(groupUniqArray(arrayStringConcat(arraySlice(splitByChar('.', metric), 1, 2), '.'))), ',')
FROM xp_metric_points WHERE $W AND ts > now() - INTERVAL {H6} HOUR
GROUP BY instance_id ORDER BY instance_id"

# Programs by CPU (share of the host, averaged over the window) and their peak memory. place is the systemd service
# for a host process, or 'container'. Process data exists at T2, or T1 with the filter (programs over ~1%).
q PROC "SELECT p.instance_id, p.name, p.place, round(100 * p.cpu / n.scrapes, 2) AS cpu_pct, p.mem_max, p.pids, p.owner
FROM (
  SELECT instance_id, labels['process.executable.name'] AS name,
    if(match(labels['process.cgroup'], '[0-9a-f]{64}'), 'container',
       arrayElement(extractAll(labels['process.cgroup'], '/([A-Za-z0-9@_.:\\\\-]+\\\\.service)'), -1)) AS place,
    sumIf(value, metric = 'process.cpu.utilization') AS cpu,
    round(maxIf(value, metric = 'process.memory.utilization'), 1) AS mem_max,
    uniqExact(labels['process.pid']) AS pids, any(labels['process.owner']) AS owner
  FROM xp_metric_points
  WHERE $W AND metric IN ('process.cpu.utilization', 'process.memory.utilization') AND ts > now() - INTERVAL {H} HOUR
  GROUP BY instance_id, name, place) AS p
INNER JOIN (
  SELECT instance_id, uniqExact(ts) AS scrapes FROM xp_metric_points
  WHERE $W AND metric = 'system.cpu.utilization' AND labels['state'] = 'idle' AND ts > now() - INTERVAL {H} HOUR
  GROUP BY instance_id) AS n ON p.instance_id = n.instance_id
ORDER BY p.instance_id, cpu_pct DESC, p.mem_max DESC LIMIT 15 BY p.instance_id"

q MEMOWN "SELECT instance_id, labels['owner'] AS owner, labels['owner.type'], round(max(value) / 1048576) AS mx,
  round(avg(value) / 1048576)
FROM xp_metric_points WHERE $W AND metric = 'xp.memory.owner.usage' AND labels['state'] = 'resident'
  AND ts > now() - INTERVAL {H} HOUR
GROUP BY instance_id, owner, labels['owner.type'] ORDER BY instance_id, mx DESC LIMIT 10 BY instance_id"

q LISTEN "SELECT instance_id, labels['protocol'] AS proto, toUInt32OrZero(labels['port']) AS port, labels['bind'] AS bind,
  arrayStringConcat(arraySort(groupUniqArrayIf(labels['process'], labels['process'] != '')), '|')
FROM xp_metric_points WHERE $W AND metric = 'xp.net.listening' AND ts > now() - INTERVAL {H} HOUR
GROUP BY instance_id, proto, port, bind ORDER BY instance_id, proto, port LIMIT 40 BY instance_id"

# Connections: peer is reduced to public / private / local here; no address leaves ClickHouse.
q CONN "SELECT instance_id, labels['direction'] AS dir, labels['process'] AS proc, toUInt32OrZero(labels['port']) AS port,
  multiIf(labels['peer'] = 'public', 'public', labels['peer'] = 'local', 'local', 'private') AS peer_class,
  labels['peer_process'] AS peer_proc, round(sum(value) / uniqExact(ts), 1) AS conns, uniqExact(labels['peer'])
FROM xp_metric_points WHERE $W AND metric = 'xp.net.connections' AND ts > now() - INTERVAL {H} HOUR
GROUP BY instance_id, dir, proc, port, peer_class, peer_proc ORDER BY instance_id, conns DESC LIMIT 25 BY instance_id"

q JVM "SELECT instance_id, labels['jvm'] AS jvm, labels['main'] AS main, labels['container.name'] AS ctr,
  any(labels['version']), any(labels['vm'])
FROM xp_metric_points WHERE $W AND metric = 'xp.jvm.info' AND ts > now() - INTERVAL {H} HOUR
GROUP BY instance_id, jvm, main, ctr ORDER BY instance_id, jvm LIMIT 10 BY instance_id"

# Containers: image without registry or tag; CPU from Docker's counter (percent of one core), as the Containers tab.
q CTR "SELECT c.instance_id, c.cname, c.image, c.mem_mib,
  if(k.span_ms > 0 AND k.last_v >= k.first_v, round((k.last_v - k.first_v) / (k.span_ms / 1000) / 1e7, 1), -1),
  c.restarts
FROM (
  SELECT instance_id, labels['container.id'] AS cid, any(labels['container.name']) AS cname,
    replaceRegexpOne(replaceRegexpOne(any(labels['container.image.name']), '^.*/', ''), '[:@].*\$', '') AS image,
    round(maxIf(value, metric = 'container.memory.usage.total') / 1048576) AS mem_mib,
    maxIf(value, metric = 'container.restarts') - minIf(value, metric = 'container.restarts') AS restarts
  FROM xp_metric_points
  WHERE $W AND metric IN ('container.memory.usage.total', 'container.restarts') AND ts > now() - INTERVAL {H} HOUR
  GROUP BY instance_id, cid) AS c
LEFT JOIN (
  SELECT instance_id, labels['container.id'] AS cid, argMin(value, ts) AS first_v, argMax(value, ts) AS last_v,
    toUnixTimestamp64Milli(max(ts)) - toUnixTimestamp64Milli(min(ts)) AS span_ms
  FROM xp_metric_points WHERE $W AND metric = 'container.cpu.usage.total' AND ts > now() - INTERVAL {H} HOUR
  GROUP BY instance_id, cid) AS k ON c.instance_id = k.instance_id AND c.cid = k.cid
ORDER BY c.instance_id, c.mem_mib DESC LIMIT 25 BY c.instance_id"

q LOGS "SELECT instance_id, service, sum(rows) AS n, sumIf(rows, severity IN ('ERROR', 'FATAL'))
FROM xp_log_volume_1m WHERE $W AND minute > now() - INTERVAL {H} HOUR
GROUP BY instance_id, service ORDER BY instance_id, n DESC LIMIT 12 BY instance_id"

q LOGSRC "SELECT instance_id, source, count() AS n, countIf(container_id != ''), countIf(k8s_ns != '')
FROM xp_logs WHERE $W AND ts > now() - INTERVAL {H6} HOUR
GROUP BY instance_id, source ORDER BY instance_id, n DESC LIMIT 6 BY instance_id"

q SPANS "SELECT instance_id, service, count() AS n, countIf(entry = 1),
  arrayStringConcat(arraySort(groupUniqArrayIf(6)(db_system, db_system != '')), '|'),
  arrayStringConcat(arraySort(groupUniqArrayIf(6)(messaging_system, messaging_system != '')), '|'),
  any(resource['telemetry.sdk.language']), any(resource['telemetry.sdk.name'])
FROM xp_spans WHERE $W AND ts > now() - INTERVAL {H24} HOUR
GROUP BY instance_id, service ORDER BY instance_id, n DESC LIMIT 10 BY instance_id"

q DISK "SELECT instance_id, mp, fstype, round(sum(v) / 1073741824, 1) AS gib,
  round(100 * sumIf(v, st = 'used') / nullIf(sum(v), 0), 1)
FROM (SELECT instance_id, labels['mountpoint'] AS mp, labels['type'] AS fstype, labels['device'] AS dev,
        labels['state'] AS st, argMax(value, ts) AS v
      FROM xp_metric_points WHERE $W AND metric = 'system.filesystem.usage' AND ts > now() - INTERVAL {H} HOUR
        AND labels['type'] NOT IN ('tmpfs', 'devtmpfs', 'overlay', 'squashfs', 'proc', 'sysfs', 'nsfs', 'tracefs',
                                   'autofs', 'ramfs', 'efivarfs', 'fuse.lxcfs', 'cgroup', 'cgroup2')
      GROUP BY instance_id, mp, fstype, dev, st)
GROUP BY instance_id, mp, fstype ORDER BY instance_id, gib DESC LIMIT 6 BY instance_id"

# What XamPulse already raised in the last 14 days: kind and title with numbers masked.
q EVENTS "SELECT resource, kind, replaceRegexpAll(substring(title, 1, 80), '[0-9]+([.][0-9]+)?', '#') AS t, count() AS n
FROM xp_events WHERE tenant_id = {T} AND NOT startsWith(resource, 'i-demo') AND ts > now() - INTERVAL 14 DAY
GROUP BY resource, kind, t ORDER BY resource, n DESC LIMIT 8 BY resource"

chq() { # tenant, sql: TSV on stdout, or the server's error (one line) on stderr and status 1
  local code
  code=$(curl -sS -m 90 -K "$WORK/ch.cfg" -o "$WORK/out" -w '%{http_code}' \
    "$CH_BASE/?database=$CH_DB&SQL_xp_tenant=$1" --data-binary "$2 FORMAT TSV" 2>"$WORK/curl.err") || code=000
  if [ "$code" = 200 ]; then cat "$WORK/out"; return 0; fi
  { head -c 400 "$WORK/out" 2>/dev/null; head -c 200 "$WORK/curl.err"; } | tr '\n\t' '  ' >&2
  return 1
}

{
  printf '#\tscan\t%s\tprofile=%s\thours=%s\n' "$STAMP" "$PROFILE" "$HOURS"
  awk -F'\t' 'NF >= 11 { print "AGENT\t" $0 }' "$AGENTS"
} >"$RAW"
if ! chq 0 "SELECT 1" >/dev/null 2>"$WORK/ping.err"; then die "ClickHouse reader login failed: $(cat "$WORK/ping.err")"; fi

TENANTS=$(awk -F'\t' '$11 == 1 { print $1 }' "$AGENTS" | sort -un)
[ -n "$TENANTS" ] || echo "xp-fleet-scan: no agent was seen in the last $HOURS hours" >&2
H6=$(( HOURS < 6 ? HOURS : 6 )); H24=$(( HOURS < 24 ? HOURS : 24 ))
nt=0
for t in $TENANTS; do
  case "$t" in *[!0-9]*) continue ;; esac
  nt=$((nt + 1))
  printf 'tenant %s:' "$t" >&2
  for i in "${!NAMES[@]}"; do
    s=${SQLS[$i]//\{T\}/$t}; s=${s//\{H6\}/$H6}; s=${s//\{H24\}/$H24}; s=${s//\{H\}/$HOURS}
    if chq "$t" "$s" >"$WORK/rows" 2>"$WORK/err"; then
      awk -v n="${NAMES[$i]}" -v t="$t" 'NF { print n "\t" t "\t" $0 }' "$WORK/rows" >>"$RAW"
      printf ' %s' "${NAMES[$i]}" >&2
    else
      printf 'ERR\t%s\t%s\t%s\n' "$t" "${NAMES[$i]}" "$(head -c 300 "$WORK/err")" >>"$RAW"
      printf ' %s(error)' "${NAMES[$i]}" >&2
    fi
  done
  echo >&2
done

# ------------------------------------------------------------------------------------------------------------ summary
cat >"$WORK/classify.py" <<'PYEOF'
"""XamPulse Phase 0: turn the fleet scan's raw signals (stdin) into a short role summary (stdout).

Standard library only. Roles follow the plan doc's 16, plus what does not fit them, so the scan also tests the taxonomy.
Every role carries the evidence that put it there. Nothing here guesses a role from a hostname or a tag.
"""
import collections
import re
import sys

ROLES = [
    ("web", "Web server or reverse proxy"), ("java", "Java app"), ("node", "Node.js app"),
    ("script", "Python, PHP or Ruby workers"), ("godotnet", "Go or .NET service"), ("rdb", "Relational database"),
    ("search", "Search or document store"), ("cache", "Cache"), ("queue", "Queue or stream"),
    ("batch", "Batch, cron or ETL"), ("media", "Media encoding"), ("gpu", "ML or GPU"),
    ("ci", "CI runner or build agent"), ("containers", "Container host"), ("storage", "File or object storage"),
    ("edge", "Network edge"),
    # Outside the 16: kept apart so the taxonomy can be corrected.
    ("k8s", "Kubernetes node (not in the 16; agent does not support K8s)"),
    ("otherdb", "Other datastore (not in the 16)"),
    ("unknown_svc", "Unidentified listening service (not in the 16)"),
]
LABEL = dict(ROLES)

PROC_ROLE = {
    "web": ["nginx", "httpd", "apache2", "haproxy", "envoy", "caddy", "traefik", "openresty", "lighttpd", "varnishd"],
    "node": ["node", "nodejs", "bun", "deno"],
    "script": ["gunicorn", "uwsgi", "celery", "php-fpm", "puma", "unicorn", "sidekiq", "uvicorn", "daphne",
               "hypercorn", "passenger", "ruby", "php"],
    "godotnet": ["dotnet"],
    "rdb": ["postgres", "postmaster", "mysqld", "mariadbd", "sqlservr", "tnslsnr", "pgbouncer", "pgpool", "proxysql"],
    "search": ["mongod", "mongos", "meilisearch", "typesense-server", "solr"],
    "cache": ["redis-server", "memcached", "valkey-server", "keydb-server", "redis-stack-server", "dragonfly"],
    "queue": ["nats-server", "mosquitto", "emqx", "rabbitmq-server", "redpanda"],
    "media": ["ffmpeg", "ffprobe", "x264", "x265", "gst-launch-1.0", "handbrakecli", "srs", "mediamtx"],
    "gpu": ["nvidia-persistenced", "nv-hostengine", "nvidia-smi", "tritonserver", "ollama", "dcgm-exporter"],
    "ci": ["gitlab-runner", "runner.listener", "runner.worker", "buildkitd", "buildkite-agent", "act_runner"],
    "containers": ["dockerd"],
    "storage": ["smbd", "minio", "glusterfsd", "ceph-osd", "weed", "nfsd", "rpc.mountd"],
    "edge": ["openvpn", "squid", "charon", "pritunl", "tailscaled", "cloudflared", "frps", "frpc", "xl2tpd", "wg-quick",
             "strongswan", "ipsec"],
    "k8s": ["kubelet", "k3s", "k3s-server", "k3s-agent", "kube-proxy", "rke2", "kube-apiserver"],
    "otherdb": ["clickhouse-server", "clickhouse", "influxd", "etcd", "consul", "prometheus", "victoria-metrics",
                "questdb", "cockroach", "tidb-server", "scylla", "couchdb", "neo4j", "arangod", "qdrant", "milvus",
                "weaviate", "openobserve", "loki", "tempo", "mimir"],
}
NAME_TO_ROLE = {n: r for r, names in PROC_ROLE.items() for n in names}

# Image substrings (registry and tag already stripped by the scan). Order matters: first match wins.
IMAGE_ROLE = [
    ("postgres", "rdb"), ("postgis", "rdb"), ("timescale", "rdb"), ("mysql", "rdb"), ("mariadb", "rdb"),
    ("mssql", "rdb"), ("pgbouncer", "rdb"), ("mongo", "search"), ("elasticsearch", "search"),
    ("opensearch", "search"), ("meilisearch", "search"), ("solr", "search"), ("redis", "cache"), ("valkey", "cache"),
    ("memcached", "cache"), ("dragonfly", "cache"), ("rabbitmq", "queue"), ("kafka", "queue"), ("zookeeper", "queue"),
    ("nats", "queue"), ("mosquitto", "queue"), ("emqx", "queue"), ("redpanda", "queue"), ("nginx", "web"),
    ("httpd", "web"), ("haproxy", "web"), ("traefik", "web"), ("envoy", "web"), ("caddy", "web"), ("openresty", "web"),
    ("minio", "storage"), ("jenkins", "ci"), ("gitlab-runner", "ci"), ("actions-runner", "ci"), ("buildkit", "ci"),
    ("ffmpeg", "media"), ("clickhouse", "otherdb"), ("cassandra", "otherdb"), ("influxdb", "otherdb"),
    ("prometheus", "otherdb"), ("victoria", "otherdb"), ("openobserve", "otherdb"), ("loki", "otherdb"),
    ("qdrant", "otherdb"), ("milvus", "otherdb"), ("neo4j", "otherdb"), ("etcd", "otherdb"), ("airflow", "batch"),
    ("spark", "batch"), ("flink", "batch"), ("triton", "gpu"), ("cuda", "gpu"), ("ollama", "gpu"), ("vllm", "gpu"),
]

JVM_MAIN_ROLE = [
    ("kafka.kafka", "queue", "Kafka"), ("zookeeper", "queue", "ZooKeeper"), ("activemq", "queue", "ActiveMQ"),
    ("org.elasticsearch", "search", "Elasticsearch"), ("org.opensearch", "search", "OpenSearch"),
    ("solr", "search", "Solr"), ("cassandra", "otherdb", "Cassandra"), ("neo4j", "otherdb", "Neo4j"),
    ("jenkins", "ci", "Jenkins"), ("hudson.remoting", "ci", "Jenkins agent"), ("remoting.jar", "ci", "Jenkins agent"),
    ("agent.jar", "ci", "Jenkins agent"), ("org.apache.spark", "batch", "Spark"), ("flink", "batch", "Flink"),
    ("hadoop", "batch", "Hadoop"), ("wowza", "media", "Wowza"),
]

PORT_ROLE = {
    80: ("web", "http"), 443: ("web", "https"), 5432: ("rdb", "postgres"), 3306: ("rdb", "mysql"),
    1433: ("rdb", "sqlserver"), 1521: ("rdb", "oracle"), 6432: ("rdb", "pgbouncer"), 27017: ("search", "mongodb"),
    9200: ("search", "elasticsearch"), 9300: ("search", "elasticsearch-transport"), 6379: ("cache", "redis"),
    11211: ("cache", "memcached"), 9092: ("queue", "kafka"), 5672: ("queue", "amqp"), 4222: ("queue", "nats"),
    1883: ("queue", "mqtt"), 2181: ("queue", "zookeeper"), 2049: ("storage", "nfs"), 445: ("storage", "smb"),
    1194: ("edge", "openvpn"), 51820: ("edge", "wireguard"), 3128: ("edge", "squid"), 500: ("edge", "ipsec"),
    4500: ("edge", "ipsec-nat"), 8123: ("otherdb", "clickhouse-http"), 9042: ("otherdb", "cassandra"),
    8086: ("otherdb", "influxdb"), 2379: ("otherdb", "etcd"),
}
DEP_PORT = {5432: "postgres", 3306: "mysql", 1433: "sqlserver", 6432: "pgbouncer", 6379: "redis", 11211: "memcached",
            27017: "mongodb", 9200: "elasticsearch", 9092: "kafka", 5672: "amqp", 4222: "nats", 2049: "nfs",
            443: "https", 80: "http", 8123: "clickhouse", 9000: "9000", 25: "smtp", 587: "smtp", 465: "smtp",
            53: "dns", 123: "ntp", 389: "ldap", 636: "ldaps", 8080: "8080", 4317: "otlp", 4318: "otlp"}

MONITORING = {"xampulse-agent", "xampulse-otelcol", "otelcol", "otelcol-contrib", "beyla", "amazon-ssm-agent",
              "ssm-agent-worker", "ssm-session-worker", "amazon-cloudwatch-agent", "cwagent", "datadog-agent",
              "agent", "trace-agent", "process-agent", "system-probe", "security-agent", "newrelic-infra",
              "node_exporter", "filebeat", "metricbeat", "heartbeat", "auditbeat", "fluent-bit", "td-agent-bit",
              "fluentd", "promtail", "vector", "telegraf", "upwind-agent", "upwind", "falco", "wazuh-agentd",
              "wazuh-modulesd", "ossec-agentd", "falcon-sensor", "qualys-cloud-agent", "nessus-agent",
              "zabbix_agentd", "zabbix_agent2", "grafana-agent", "alloy", "elastic-agent", "splunkd", "osqueryd",
              "s1-agent", "sentinelone-agent", "dynatrace", "oneagent", "oneagentwatchdog", "appdynamics",
              "nr-otel-collector", "cadvisor", "dcgm-exporter", "ecs-agent", "aws-otel-collector", "otel-collector",
              "awsagent", "amazon-inspector", "codedeploy-agent", "snap-store"}
COMPETITORS = {"datadog-agent": "Datadog", "trace-agent": "Datadog", "process-agent": "Datadog",
               "newrelic-infra": "New Relic", "nr-otel-collector": "New Relic", "oneagent": "Dynatrace",
               "oneagentwatchdog": "Dynatrace", "dynatrace": "Dynatrace", "appdynamics": "AppDynamics",
               "zabbix_agentd": "Zabbix", "zabbix_agent2": "Zabbix", "grafana-agent": "Grafana", "alloy": "Grafana",
               "promtail": "Grafana", "node_exporter": "Prometheus", "elastic-agent": "Elastic",
               "filebeat": "Elastic", "metricbeat": "Elastic", "amazon-cloudwatch-agent": "CloudWatch agent",
               "cwagent": "CloudWatch agent", "telegraf": "Telegraf", "splunkd": "Splunk",
               "falcon-sensor": "CrowdStrike", "wazuh-agentd": "Wazuh"}

SYSTEM = {"systemd", "systemd-journal", "systemd-journald", "systemd-logind", "systemd-udevd", "systemd-resolved",
          "systemd-networkd", "systemd-timesyncd", "systemd-userdbd", "systemd-oomd", "(sd-pam)", "sshd",
          "sshd-session", "chronyd", "ntpd", "rsyslogd", "syslog-ng", "dbus-daemon", "dbus-broker",
          "dbus-broker-launch", "polkitd", "agetty", "irqbalance", "cron", "crond", "atd", "snapd", "multipathd",
          "udisksd", "networkd-dispatcher", "networkd-dispat", "unattended-upgr", "unattended-upgrade", "packagekitd",
          "containerd-shim", "containerd-shim-runc-v2", "docker-proxy", "containerd", "runc", "tini", "dumb-init",
          "sh", "bash", "dash", "zsh", "sudo", "su", "login", "ps", "top", "htop", "kthreadd", "gssproxy", "rpcbind",
          "auditd", "lvmetad", "acpid", "dhclient", "dhcpcd", "networkmanager", "wpa_supplicant", "modemmanager",
          "accounts-daemon", "getty", "sleep", "tail", "less", "vi", "vim", "nano", "journalctl", "tmux", "screen",
          "update-motd", "apt", "apt-get", "dnf", "yum", "rpm", "dpkg", "ec2-instance-connect", "amazon-efs-utils",
          "rngd", "nscd", "sssd", "postfix", "master", "qmgr", "pickup", "exim4", "sendmail", "systemd-hostnamed",
          "fwupd", "thermald", "upowerd", "colord", "cupsd", "avahi-daemon", "dockerd-rootless", "containerd-stargz",
          "nfsdcld", "rpc.statd", "rpc.idmapd", "lsmd", "smartd", "mdadm", "iscsid", "uuidd", "haveged",
          "gpg-agent", "ssh-agent", "kubectl", "aws", "python-aws", "cloud-init", "amazon-ssm-agen"}

SCRIPT_LANGS = ("python", "pypy", "php-fpm", "php", "ruby", "node", "perl")


def norm(name):
    n = (name or "").strip().lower()
    for p in SCRIPT_LANGS:
        if n.startswith(p) and re.fullmatch(r"[\d.]*", n[len(p):] or ""):
            return p
    return n


def num(s, default=0.0):
    try:
        return float(s)
    except (TypeError, ValueError):
        return default


class Host:
    def __init__(self, tenant, inst):
        self.t, self.i = tenant, inst
        self.agent = None
        self.host = self.shape = self.size = None
        self.families = set()
        self.procs, self.memown, self.listen, self.conn = [], [], [], []
        self.jvm, self.ctr, self.logs, self.logsrc, self.spans, self.disk = [], [], [], [], [], []
        self.roles = collections.OrderedDict()  # role -> [evidence]

    def add(self, role, ev):
        lst = self.roles.setdefault(role, [])
        if ev and ev not in lst and len(lst) < 4:
            lst.append(ev)


def main():
    hosts = {}
    agents = []
    events = []
    errors = []
    meta = {}

    def h(t, i):
        k = (t, i)
        if k not in hosts:
            hosts[k] = Host(t, i)
        return hosts[k]

    for line in sys.stdin:
        f = line.rstrip("\n").split("\t")
        sec = f[0]
        if sec == "#":
            meta = {"stamp": f[2] if len(f) > 2 else "?"}
            for kv in f[3:]:
                if "=" in kv:
                    k, v = kv.split("=", 1)
                    meta[k] = v
            continue
        if sec == "AGENT" and len(f) >= 12:
            agents.append(f[1:12])
            continue
        if sec == "ERR":
            errors.append(f[1:])
            continue
        if sec == "EVENTS" and len(f) >= 6:
            events.append(f[1:6])
            continue
        if len(f) < 3:
            continue
        t, i, r = f[1], f[2], f[3:]
        x = h(t, i)
        if sec == "HOST":
            x.host = r
        elif sec == "SHAPE":
            x.shape = r
        elif sec == "SIZE":
            x.size = r
        elif sec == "FAMILIES" and r:
            x.families = set(r[0].split(","))
        elif sec == "PROC":
            x.procs.append(r)
        elif sec == "MEMOWN":
            x.memown.append(r)
        elif sec == "LISTEN":
            x.listen.append(r)
        elif sec == "CONN":
            x.conn.append(r)
        elif sec == "JVM":
            x.jvm.append(r)
        elif sec == "CTR":
            x.ctr.append(r)
        elif sec == "LOGS":
            x.logs.append(r)
        elif sec == "LOGSRC":
            x.logsrc.append(r)
        elif sec == "SPANS":
            x.spans.append(r)
        elif sec == "DISK":
            x.disk.append(r)

    agent_by = {(a[0], a[2]): a for a in agents}
    for (t, i), x in hosts.items():
        x.agent = agent_by.get((t, i))

    competitors = collections.Counter()
    deps = collections.Counter()
    for x in hosts.values():
        classify(x, competitors, deps)

    out = []
    w = out.append
    w("XamPulse fleet scan  %s  window %sh  profile %s" % (meta.get("stamp", "?"), meta.get("hours", "?"),
                                                           meta.get("profile", "?")))
    seen = [a for a in agents if a[10] == "1"]
    states = collections.Counter(a[4] for a in agents)
    w("Agents enrolled: %d (%s); seen in the window: %d on %d tenants; hosts with data: %d" % (
        len(agents), ", ".join("%s %d" % kv for kv in sorted(states.items())), len(seen),
        len({a[0] for a in seen}), len(hosts)))
    lv = collections.Counter(a[8] for a in seen)
    ver = collections.Counter(a[5] for a in seen)
    os_ = collections.Counter(a[7] for a in seen)
    w("Levels: %s | agent versions: %s | os: %s" % (
        ", ".join("%s %d" % kv for kv in sorted(lv.items())),
        ", ".join("%s x%d" % kv for kv in ver.most_common(6)), ", ".join("%s %d" % kv for kv in os_.most_common())))
    n = len(hosts) or 1
    cov = [("process data", lambda x: bool(x.procs) or "process.cpu" in x.families),
           ("memory owners", lambda x: bool(x.memown)), ("listening ports", lambda x: bool(x.listen)),
           ("connections", lambda x: bool(x.conn)), ("docker", lambda x: bool(x.ctr) or "container.memory" in x.families),
           ("jvm", lambda x: bool(x.jvm)), ("traces", lambda x: bool(x.spans)), ("logs", lambda x: bool(x.logs)),
           ("psi", lambda x: "xp.pressure" in x.families), ("ena", lambda x: "xp.ena" in x.families),
           ("per-core cpu", lambda x: "xp.cpu" in x.families)]
    w("Signals present (hosts): " + ", ".join("%s %d/%d" % (k, sum(1 for x in hosts.values() if f(x)), len(hosts))
                                                for k, f in cov))
    w("")
    w("Roles (hosts with the role; a host can have several):")
    counts = collections.Counter()
    tenants_by = collections.defaultdict(set)
    for x in hosts.values():
        for r in x.roles:
            counts[r] += 1
            tenants_by[r].add(x.t)
    for r, label in ROLES:
        if counts[r]:
            w("  %-62s %3d hosts, %d tenants" % (label, counts[r], len(tenants_by[r])))
    none = [x for x in hosts.values() if not x.roles]
    w("  %-62s %3d hosts" % ("No role found", len(none)))
    pairs = collections.Counter()
    for x in hosts.values():
        rs = sorted(x.roles)
        for a in range(len(rs)):
            for b in range(a + 1, len(rs)):
                pairs[(rs[a], rs[b])] += 1
    if pairs:
        w("")
        w("Roles that share a host (top 12):")
        for (a, b), c in pairs.most_common(12):
            w("  %3d  %s + %s" % (c, short(a), short(b)))
    if deps:
        w("")
        w("Outbound dependencies (hosts that hold connections to it):")
        w("  " + ", ".join("%s %d" % kv for kv in deps.most_common(16)))
    if competitors:
        w("")
        w("Other monitoring agents running beside ours (hosts): " +
          ", ".join("%s %d" % kv for kv in competitors.most_common()))
    w("")
    w("Hosts:")
    for (t, i), x in sorted(hosts.items()):
        w("  " + host_line(x))
    unk = [x for x in hosts.values() if not x.roles or "unknown_svc" in x.roles]
    if unk:
        w("")
        w("Hosts to look at by hand (no role, or an unidentified service): top signals")
        for x in sorted(unk, key=lambda x: (x.t, x.i)):
            w("  t%s %s" % (x.t, x.i))
            w("     procs: " + (", ".join("%s%s %s%%" % (p[0], "@" + p[1] if p[1] else "", p[2]) for p in x.procs[:8])
                                or "-"))
            w("     memory: " + (", ".join("%s(%s) %sMiB" % (m[0], m[1][:4], m[2]) for m in x.memown[:6]) or "-"))
            w("     listen: " + (", ".join("%s/%s %s %s" % (l[0], l[1], l[2], l[3] or "?") for l in x.listen[:12])
                                 or "-"))
            w("     images: " + (", ".join(sorted({c[1] for c in x.ctr if c[1]}))[:200] or "-"))
            w("     logs: " + (", ".join("%s %s" % (g[0] or "?", g[1]) for g in x.logs[:6]) or "-"))
    if events:
        w("")
        w("What XamPulse raised in the last 14 days (kind: count, top titles):")
        by_kind = collections.Counter()
        titles = collections.Counter()
        for t, res, kind, title, c in events:
            by_kind[kind] += int(num(c))
            titles[(kind, title)] += int(num(c))
        w("  " + ", ".join("%s %d" % kv for kv in by_kind.most_common()))
        for (k, ti), c in titles.most_common(10):
            w("  %5d  %s  %s" % (c, k, ti))
    no_data = [a for a in seen if (a[0], a[2]) not in hosts]
    if no_data:
        w("")
        w("Agents seen in the window but no host CPU data in ClickHouse (heartbeats only?): " +
          ", ".join("t%s %s (%s %s)" % (a[0], a[2], a[8], a[5]) for a in no_data[:20]))
    if errors:
        w("")
        w("Query errors:")
        for e in errors[:20]:
            w("  t%s %s: %s" % (e[0], e[1], (e[2] if len(e) > 2 else "")[:220]))
    print("\n".join(out))


def short(role):
    return LABEL[role].split(" (")[0]


def classify(x, competitors, deps):
    names = {}
    for p in x.procs:
        nm = norm(p[0])
        names[nm] = max(names.get(nm, 0.0), num(p[2]))
    for m in x.memown:
        if m[1] == "process":
            names.setdefault(norm(m[0]), 0.0)
    seen_comp = set()
    for nm in names:
        if nm in COMPETITORS and COMPETITORS[nm] not in seen_comp:
            seen_comp.add(COMPETITORS[nm])
            competitors[COMPETITORS[nm]] += 1

    for nm, cpu in names.items():
        role = NAME_TO_ROLE.get(nm)
        if role:
            x.add(role, "%s %.1f%% cpu" % (nm, cpu) if cpu else nm)
        elif nm == "python" and (cpu >= 1.0 or any(nm in norm(l[3]) for l in x.listen)):
            x.add("script", "python %.1f%% cpu" % cpu)
        elif nm == "beam.smp":
            if any(num(l[1]) in (5672, 15672) for l in x.listen):
                x.add("queue", "beam.smp (RabbitMQ)")
            elif any(num(l[1]) == 5984 for l in x.listen):
                x.add("otherdb", "beam.smp (CouchDB)")
        elif nm == "java" and not x.jvm:
            x.add("java", "java process %.1f%% cpu" % cpu)

    for p in x.procs:  # systemd units name what a host process is
        unit = (p[1] or "").lower()
        for key, role in (("airflow", "batch"), ("celery", "script"), ("sidekiq", "script"), ("kafka", "queue"),
                          ("zookeeper", "queue"), ("elasticsearch", "search"), ("opensearch", "search"),
                          ("rabbitmq", "queue"), ("jenkins", "ci"), ("gitlab-runner", "ci"), ("actions.runner", "ci")):
            if key in unit:
                x.add(role, "service %s" % p[1])

    for j in x.jvm:
        main = (j[1] or j[0] or "").lower()
        for key, role, what in JVM_MAIN_ROLE:
            if key in main:
                x.add(role, "JVM %s" % what)
                break
        else:
            x.add("java", "JVM %s" % (j[0] or j[1] or "?")[:40])

    images = collections.Counter()
    for c in x.ctr:
        img = (c[1] or "").lower()
        if img:
            images[img] += 1
        for key, role in IMAGE_ROLE:
            if key in img:
                x.add(role, "container image %s" % img)
                break
    if x.ctr or "dockerd" in names:
        x.add("containers", "%d containers%s" % (len(x.ctr), (": " + ", ".join(sorted(images)[:5])) if images else ""))
    if any(num(s[3]) > 0 for s in x.logsrc) or "kubelet" in names:
        x.add("k8s", "kubelet or pod logs")

    public_ports = []
    for l in x.listen:
        proto, port, bind, procs = l[0], int(num(l[1])), l[2], [norm(p) for p in (l[3].split("|") if l[3] else [])]
        hint = PORT_ROLE.get(port)
        if hint and not (port in (80, 443) and procs and not any(NAME_TO_ROLE.get(p) == "web" or p == "docker-proxy"
                                                                  for p in procs)):
            x.add(hint[0], "port %s/%d %s" % (proto, port, hint[1]))
        if bind != "loopback" and port != 22:
            real = [p for p in procs if p not in MONITORING and p not in SYSTEM and p != "docker-proxy"]
            known = [p for p in real if p in NAME_TO_ROLE or p in ("java", "python", "beam.smp")]
            if real and not known and not hint and port >= 1024:
                x.add("unknown_svc", "%s on %s/%d" % (real[0], proto, port))
            public_ports.append(port)
    if x.listen and not [l for l in x.listen if l[2] != "loopback" and int(num(l[1])) != 22] \
            and any(int(num(l[1])) == 22 for l in x.listen) and not x.roles:
        x.add("edge", "only sshd listens (bastion?)")

    if x.shape and x.host:
        cv, peak_hr, peak, low, med = num(x.shape[0]), x.shape[1], num(x.shape[2]), num(x.shape[3]), num(x.shape[4])
        if cv >= 0.5 and peak >= 20 and peak >= 3 * max(med, 1):
            x.add("batch", "load peaks at %s:00 UTC (%.0f%% vs median %.0f%%)" % (peak_hr, peak, med))

    dset = set()
    for c in x.conn:
        if c[0] == "out" and c[3] != "local":
            port = int(num(c[2]))
            name = DEP_PORT.get(port)
            if name:
                dset.add("%s(%s)" % (name, c[3]))
    for d in dset:
        deps[d] += 1


def host_line(x):
    a = x.agent
    lvl = (a[8] + " " + a[5]) if a else "not enrolled now"
    size = ""
    if x.size:
        size = "%s vCPU %s GiB" % (x.size[0].split(".")[0] if x.size[0] not in ("", "0") else "?",
                                   x.size[1] if x.size[1] not in ("", "0") else "?")
    cpu = ""
    if x.host:
        cpu = "cpu avg %s%% p95 %s%%" % (x.host[2], x.host[3])
    roles = "; ".join("%s (%s)" % (short(r), ", ".join(ev)) for r, ev in x.roles.items()) or "no role found"
    return "t%s %s  %s  %s  %s | %s" % (x.t, x.i, lvl, size, cpu, roles)


if __name__ == "__main__":
    main()
PYEOF
"${PY[@]}" "$WORK/classify.py" <"$RAW" >"$SUM" || die "summary failed; the raw file is $RAW"
cat "$SUM"
echo
echo "raw signals (stay on this host): $RAW"
echo "summary (paste this back):      $SUM"

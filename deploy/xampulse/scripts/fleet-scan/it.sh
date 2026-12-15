#!/usr/bin/env bash
# End-to-end check of ../xp-fleet-scan.sh on this machine: a throwaway ClickHouse (the pinned version) with every XamPulse
# ClickHouse migration, the reader user set up as on UAT, and the synthetic fleet from gen_fleet.py loaded through the
# landing tables, so the materialized views build labels exactly as real ingest does. Then the scan runs as xp_reader
# and the summary is checked, along with what must never leak (addresses, command lines, the ECR account, demo rows),
# a query the reader may not run, and a wrong password. Needs Docker and python3. Removes its container when done.
#
#   bash deploy/xampulse/scripts/fleet-scan/it.sh                   # check
#   bash deploy/xampulse/scripts/fleet-scan/it.sh --update-fixture  # also refresh fixture-raw.tsv for the unit tests
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../../../.." && pwd)
IMAGE=clickhouse/clickhouse-server:25.8.33.6
PORT=${XP_IT_PORT:-18123}
NAME=xp-fleet-scan-it-$$
TMP=$(mktemp -d)
WRITER_PW=it-writer-$$
READER_PW='it-reader-"q\x'  # a quote and a backslash: the scan's curl config must escape both
trap 'docker rm -f "$NAME" >/dev/null 2>&1 || true; rm -rf "$TMP"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ch() { docker exec -i "$NAME" clickhouse-client --user xp_writer --password "$WRITER_PW" "$@"; }

docker run -d --name "$NAME" -p "127.0.0.1:$PORT:8123" -e XP_CH_WRITER_PASSWORD="$WRITER_PW" \
  -v "$REPO/deploy/xampulse/clickhouse/config.d/xampulse.xml:/etc/clickhouse-server/config.d/xampulse.xml:ro" \
  -v "$REPO/deploy/xampulse/clickhouse/users.d/xampulse.xml:/etc/clickhouse-server/users.d/xampulse.xml:ro" \
  "$IMAGE" >/dev/null
for _ in $(seq 1 60); do ch -q 'SELECT 1' >/dev/null 2>&1 && break; sleep 2; done
ch -q 'SELECT 1' >/dev/null || fail "ClickHouse did not start"

ch --multiquery <<SQL
CREATE DATABASE IF NOT EXISTS xampulse;
CREATE ROLE IF NOT EXISTS xp_reader_role;
CREATE USER IF NOT EXISTS xp_reader IDENTIFIED WITH sha256_password BY 'it-reader-"q\\\\x' DEFAULT DATABASE xampulse;
GRANT xp_reader_role TO xp_reader;
SET DEFAULT ROLE xp_reader_role TO xp_reader;
SQL
for f in "$REPO"/xamops-service/src/main/resources/xampulse/clickhouse/V0*.sql; do
  sed 's/{{REPLICATED}}//g' "$f" | ch -d xampulse --multiquery || fail "migration $(basename "$f")"
done

python3 "$HERE/gen_fleet.py" "$TMP" >/dev/null
for t in gauge:xp_land_metrics_gauge sum:xp_land_metrics_sum logs:xp_land_logs spans:xp_spans events:xp_events; do
  ch -d xampulse -q "INSERT INTO ${t#*:} FORMAT JSONEachRow" <"$TMP/${t%%:*}.jsonl"
done

scan() { XP_CH_BASE="http://127.0.0.1:$PORT" XP_CH_USER=xp_reader XP_CH_PASSWORD="$1" XP_AGENTS_FILE="$TMP/agents.tsv" \
  XP_OUT_DIR="$TMP/out" bash "$HERE/../xp-fleet-scan.sh" 72; }
mkdir -p "$TMP/out"
scan "$READER_PW" >"$TMP/stdout" 2>"$TMP/stderr" || { cat "$TMP/stderr"; fail "scan exited non-zero"; }
SUMF=$(ls "$TMP"/out/xp-fleet-summary-*.txt)
RAWF=$(ls "$TMP"/out/xp-fleet-raw-*.tsv)

expect() { grep -qF -- "$1" "$SUMF" || { cat "$SUMF"; fail "summary lacks: $1"; }; }
expect "seen in the window: 6 on 2 tenants; hosts with data: 5"
expect "Web server or reverse proxy (nginx 3.0% cpu"
expect "2 containers: api, redis"
expect "Relational database (postgres 18.0% cpu, port tcp/5432 postgres)"
expect "Media encoding (ffmpeg 8.8% cpu)"
expect "Batch, cron or ETL (load peaks at 3:00 UTC (75% vs median 5%))"
expect "Unidentified listening service (acme-worker on tcp/7000)"
expect "Queue or stream (JVM Kafka, JVM ZooKeeper"
expect "Network edge (only sshd listens (bastion?))"
expect "4 vCPU 16 GiB  cpu avg 30% p95 30%"
expect "16 vCPU 32 GiB  cpu avg 13.8% p95 75%"
expect "t502 i-0bbb03 (T1 1.6.2)"
expect "Other monitoring agents running beside ours (hosts): Datadog 1"
grep -qx "$(printf 'CTR\t501\ti-0aaa01\tapi\tapi\t2900\t90\t2')" "$RAWF" || fail "container api: expected 2900 MiB, 90% of a core, 2 restarts"
grep -qx "$(printf 'DISK\t501\ti-0aaa02\t/data\text4\t500\t82')" "$RAWF" || fail "disk /data: expected 500 GiB at 82%"
if grep -n -E 'i-demo|10\.0\.|hunter2|SECRET|123456789012|dkr\.ecr|it-reader|it-writer' "$RAWF" "$SUMF" "$TMP/stdout" "$TMP/stderr"; then
  fail "something that must stay inside ClickHouse reached the output"
fi
grep -q '^ERR' "$RAWF" && fail "unexpected query error: $(grep '^ERR' "$RAWF" | head -1)"

# A query the reader may not run is recorded and the scan carries on.
ch -q "REVOKE SELECT ON xampulse.xp_spans FROM xp_reader_role"
rm -f "$TMP"/out/*
scan "$READER_PW" >/dev/null 2>"$TMP/stderr" || fail "scan stopped on one failed query"
grep -q 'SPANS(error)' "$TMP/stderr" || fail "the failed query was not reported"
grep -q '^Query errors:' "$TMP"/out/xp-fleet-summary-*.txt || fail "the summary does not list the failed query"
ch -q "GRANT SELECT ON xampulse.xp_spans TO xp_reader_role"

# A wrong password stops the scan and is never echoed.
if scan 'wrong-pass-zz9' >"$TMP/stdout" 2>"$TMP/stderr"; then fail "a wrong password did not stop the scan"; fi
grep -q AUTHENTICATION_FAILED "$TMP/stderr" || fail "no login error shown"
grep -q 'wrong-pass-zz9' "$TMP/stdout" "$TMP/stderr" && fail "the password was echoed"

if [ "${1:-}" = "--update-fixture" ]; then cp "$RAWF" "$HERE/fixture-raw.tsv"; echo "fixture-raw.tsv refreshed"; fi
echo "PASS: xp-fleet-scan.sh end to end on $IMAGE"

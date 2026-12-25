#!/usr/bin/env bash
# Scripted stdio session: initialize, notifications/initialized, tools/list.
# Needs no real gateway or cookie (tools/list makes no gateway call).
set -euo pipefail
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
go build -o "$tmp/xamops-mcp" ./cmd/xamops-mcp

export XAMOPS_BASE_URL="${XAMOPS_BASE_URL:-http://127.0.0.1:9}"
export XAMOPS_SESSION_COOKIE="${XAMOPS_SESSION_COOKIE:-smoke-test}"

out="$( { printf '%s\n' \
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"smoke","version":"1"}}}' \
  '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
  '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
  sleep 1
} | "$tmp/xamops-mcp" 2>"$tmp/stderr" )" || true

names="$(printf '%s\n' "$out" | python3 -c '
import json, sys
for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    msg = json.loads(line)
    if msg.get("id") == 2:
        for t in msg.get("result", {}).get("tools", []):
            print(t["name"])
')"

if [ -z "$names" ]; then
  echo "smoke: no tools returned" >&2
  sed 's/^/  stderr: /' "$tmp/stderr" >&2
  exit 1
fi
printf '%s\n' "$names"
echo "smoke: $(printf '%s\n' "$names" | wc -l | tr -d ' ') tools listed"

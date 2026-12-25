# xamops-mcp

A read-only [Model Context Protocol](https://modelcontextprotocol.io) server for XamOps, written in Go. It lets DevOps, SRE, FinOps and SecOps users query their own XamOps data (accounts, Kubernetes, incidents, costs, security posture) from an MCP client such as Kiro, Claude Desktop or Cursor. It talks to the XamOps web gateway over HTTPS with the user's own session, so XamOps enforces the same per-user visibility as the web app.

## Read-only guarantee

- The gateway client in `internal/gateway` exposes `Get` only. It has no method parameter and holds the only `http.NewRequest` call in the module.
- Every tool is a single GET endpoint. Every tool is registered with the MCP `readOnlyHint` annotation.
- `forceRefresh` is never sent. Unknown tool arguments are rejected before any request.
- Tests that enforce this (`internal/tools`):
  - `readonly_test.go` calls every tool against an httptest gateway and fails on any non-GET request or a `forceRefresh` query key. It also scans all non-test `.go` files and fails on `MethodPost|MethodPut|MethodDelete|MethodPatch`, the quoted `"POST"`, `"PUT"`, `"DELETE"`, `"PATCH"`, or more than one `http.NewRequest` call site.
  - `stdio_test.go` builds the binary, runs it over stdio and checks `tools/list` returns every registered tool with `readOnlyHint` true.

## Install

Requires Go 1.25 or newer.

```sh
cd xamops-mcp
go build -o bin/xamops-mcp ./cmd/xamops-mcp
# or: go install ./cmd/xamops-mcp
```

Check it works without a gateway: `bash scripts/smoke-stdio.sh` builds the binary, sends `initialize`, `notifications/initialized` and `tools/list`, prints the tool names and exits non-zero if none come back.

## Configuration

| Variable / flag | Default | Purpose |
|---|---|---|
| `XAMOPS_BASE_URL` / `--base-url` | `https://live.xamops.com` | Gateway base URL. `http://` is accepted only for loopback hosts (for example `http://localhost:5173` Vite proxy or `http://localhost:8080` xamops-service). |
| `XAMOPS_COOKIE_FILE` | none | File holding the cookie. Re-read on every request, so you can refresh it without restarting the client. |
| `XAMOPS_COOKIE` | none | Full `Cookie` header value (for example `JSESSIONID=...; remember-me=...`). |
| `XAMOPS_SESSION_COOKIE` | none | Bare `JSESSIONID` value. |
| `XAMOPS_TENANT_ID` | none | Sent as `X-Tenant-ID` only when set. |
| `XAMOPS_MCP_GROUPS` / `--groups` | `shared,ops,finops,secops` | Tool groups to enable. An unknown group is a startup error. |
| `XAMOPS_MCP_DISABLE_TOOLS` | none | Comma-separated tool names to turn off. An unknown name is a startup error. |
| `XAMOPS_MCP_AUDIT_FILE` / `--audit-file` | stderr | Audit log path (created with mode 0600, append). |
| `XAMOPS_MCP_USER_LABEL` | none | Free-text label written to each audit line. |
| `XAMOPS_MCP_TIMEOUT` | `30s` | Per-request timeout (Go duration). |
| `XAMOPS_MCP_MAX_ITEMS` | `50` | Default cap on array items per result. |
| `XAMOPS_MCP_MAX_RESPONSE_BYTES` | `16384` | Cap on JSON text per result (ceiling 262144). |

Cookie precedence: `XAMOPS_COOKIE_FILE`, then `XAMOPS_COOKIE`, then `XAMOPS_SESSION_COOKIE`.

## Authentication

XamOps has no personal access token. The web app uses a Spring session (`JSESSIONID`, optional remember-me cookie), and login is password plus OTP or Google/Microsoft OAuth, which a stdio server cannot perform.

1. Log in to XamOps in your browser.
2. Open DevTools, Application (Chrome) or Storage (Firefox), Cookies, and copy the `JSESSIONID` value.
3. Provide it with `XAMOPS_SESSION_COOKIE`, or put it in a file (`JSESSIONID=<value>`, `chmod 600`) and set `XAMOPS_COOKIE_FILE`.

Sessions last 1 day. When it expires the tools return "session expired or missing, refresh the cookie". Update the cookie file (or env value and restart the client) and retry.

`Authorization: Bearer` is not used. The gateway accepts Bearer tokens only for billops "Login As" impersonation JWTs, which are not user tokens and must not be used here. A server-side API-token filter would remove the copy-paste step; it does not exist yet.

The cookie is held in a `Secret` type that prints as `[redacted]`. It is never logged, audited or included in error messages.

## Tool groups and tools

All tools are GET only. `*` marks a required argument. Every tool also accepts an optional `maxItems` (1 to 200).

| Tool | Group | Endpoint | Arguments |
|---|---|---|---|
| `list_cloud_accounts` | shared | `/api/xamops/account-manager/accounts` |  |
| `get_account_permission_status` | shared | `/api/xamops/account-health/permissions` | accountIds, feature |
| `list_resources` | shared | `/api/xamops/cloudlist/all` | accountId*, page, size |
| `get_resource` | shared | `/api/xamops/cloudlist/resource/{service}/{resourceId}` | accountId*, service*, resourceId* |
| `list_registered_services` | shared | `/eureka/apps` |  |
| `get_unified_health` | ops | `/api/xamops/dashboard/unified/health` |  |
| `list_cloudguard_alerts` | ops | `/api/xamops/cloudguard/alerts` | accountId* |
| `list_xampulse_accounts` | ops | `/api/xamops/xampulse/accounts` |  |
| `get_xampulse_health_score` | ops | `/api/xamops/xampulse/health-score` | accountId* |
| `list_incidents` | ops | `/api/xamops/xampulse/alerts/incidents` | accountIds*, state, page, size |
| `get_incident` | ops | `/api/xamops/xampulse/alerts/incidents/{id}` | id* |
| `list_alert_rules` | ops | `/api/xamops/xampulse/alerts/rules` | accountIds* |
| `list_k8s_clusters` | ops | `/api/xamops/k8s/clusters` | accountIds* |
| `get_k8s_cluster` | ops | `/api/xamops/k8s/{cluster}/details` | cluster*, accountId* |
| `list_k8s_nodes` | ops | `/api/xamops/k8s/clusters/{cluster}/nodes` | cluster*, accountId* |
| `get_k8s_nodegroup_scaling` | ops | `/api/xamops/k8s/clusters/{cluster}/nodegroup-scaling` | cluster*, accountId* |
| `get_eks_dashboard` | ops | `/api/xamops/eks/{cluster}/dashboard` | cluster*, accountId*, region* |
| `get_autoscaler_dashboard` | ops | `/api/eks/autoscaling/{cluster}` | cluster*, accountId* |
| `get_workload_rightsizing` | ops | `/api/eks/autoscaling/{cluster}/rightsizing` | cluster*, accountId* |
| `get_consolidation_plan` | ops | `/api/eks/autoscaling/{cluster}/consolidation-plan` | cluster*, accountId* |
| `get_consolidation_runs` | ops | `/api/eks/autoscaling/{cluster}/consolidation-runs` | cluster*, accountId* |
| `get_node_fleet` | ops | `/api/eks/autoscaling/{cluster}/node-fleet` | cluster*, accountId* |
| `get_spot_interruptions` | ops | `/api/eks/autoscaling/{cluster}/spot-interruptions` | cluster*, accountId*, days, limit |
| `get_scaling_activity` | ops | `/api/eks/automation/activity/{cluster}` | cluster*, accountId*, region*, feature, result, q, namespace, kind, name, from, to, limit, cursor |
| `get_hpa_history` | ops | `/api/eks/automation/hpa/{cluster}/history` | cluster*, accountId*, region*, window, hpas |
| `get_vertical_recommendations` | ops | `/api/eks/automation/vertical/{cluster}` | cluster*, accountId*, region* |
| `get_cost_summary` | finops | `/api/xamops/costs/summary` | accountId*, days, startDate, endDate |
| `get_cost_breakdown` | finops | `/api/xamops/costs/breakdown` | accountId*, groupBy*, startDate*, endDate*, tag |
| `get_cost_trend` | finops | `/api/xamops/costs/historical-trend` | accountId*, serviceName, regionName, days |
| `get_cost_forecast` | finops | `/api/xamops/forecast/cost` | accountId*, serviceName, regionName, periods |
| `get_forecast_accuracy` | finops | `/api/xamops/forecast/accuracy` | accountId*, serviceName, provider, days |
| `list_budgets` | finops | `/api/xamops/finops/budgets` | accountId* |
| `list_cost_anomalies` | finops | `/api/xamops/finops/cost-anomalies` | accountId* |
| `list_wasted_resources` | finops | `/api/xamops/finops/wasted-resources` | accountId* |
| `get_tagging_compliance` | finops | `/api/xamops/finops/tagging-compliance` | accountId* |
| `get_cost_by_region` | finops | `/api/xamops/finops/cost-by-region` | accountId*, startDate, endDate |
| `get_rightsizing_recommendations` | finops | `/api/xamops/optimization/rightsizing/live` | accountId* |
| `get_reservation_recommendations` | finops | `/api/xamops/reservations/recommendations` | accountId*, term, paymentOption, lookback, offeringClass |
| `get_savings_plan_recommendations` | finops | `/api/xamops/reservations/sp-recommendations` | accountId*, spType, term, paymentOption, lookback |
| `get_security_summary` | secops | `/api/xamsecure/summary` | accountId |
| `list_security_issues` | secops | `/api/xamsecure/issues` | accountId, severity |
| `get_security_issue_detail` | secops | `/api/xamsecure/issues/detail` | accountId, check* |
| `list_posture_findings` | secops | `/api/xamsecure/posture` | accountId, severity, page, size |
| `list_vulnerabilities` | secops | `/api/xamsecure/vulnerabilities` | accountId, severity, page, size |
| `get_vulnerability_dashboard` | secops | `/api/xamsecure/vulnerabilities/dashboard` | accountId |
| `list_threats` | secops | `/api/xamsecure/threats` | accountId, severity, page, size |
| `get_threat_overview` | secops | `/api/xamsecure/threats/overview` | accountId, days |
| `get_compliance_overview` | secops | `/api/xamsecure/compliance` | accountId |
| `get_attack_surface` | secops | `/api/xamsecure/attack-surface` | accountId |
| `list_identity_risks` | secops | `/api/xamsecure/identities` | accountId |
| `get_security_sync_status` | secops | `/api/xamsecure/sync-status` |  |
| `list_aws_security_findings` | secops | `/api/xamops/security/findings` | accountId* |
| `get_compliance_report` | secops | `/api/xamops/compliance/report` | accountId*, trendDays |
| `get_kubescape_findings` | secops | `/api/xamops/k8s/security/kubescape` | accountId*, clusterName* |

## Response limits

- Arrays are capped at 50 items (`XAMOPS_MCP_MAX_ITEMS`; per call `maxItems` up to 200).
- Each result is capped at 16 KiB (about 4k tokens) of JSON text (`XAMOPS_MCP_MAX_RESPONSE_BYTES`, ceiling 256 KiB). The gateway body read cap is 8 MiB and `size` is capped at 100.
- Truncation is explicit: the result carries `_mcp: {truncated, totalItems, returnedItems, hint}`.
- Keys matching `externalId|secret|password|token|apiKey|accessKey|privateKey|credential|masterKey` (case-insensitive) are dropped from every response.

## Audit log

One JSON line per tool call, to stderr or `XAMOPS_MCP_AUDIT_FILE`. stdout carries MCP protocol frames only.

```json
{"time":"...","level":"INFO","msg":"tool_call","tool":"list_budgets","group":"finops","user_label":"alice","endpoint":"/api/xamops/finops/budgets?accountId=123456789012","http_status":200,"duration_ms":182,"bytes":2310,"truncated":false,"error_class":"","args":{"accountId":"123456789012"}}
```

Cookies, headers and response bodies are never written.

## Not included

- Credit requests (FinOps): deferred. The only endpoints live in the separate billops service, which the XamOps session does not authenticate against.
- GCP and Azure cost and security tools: deferred to v2 (response shapes differ per provider). v1 covers AWS plus the cross-cloud account and unified-health tools.
- k8opt, opensre and far as separate services: dropped. No such API exists; the Kubernetes optimization recommendations are served by xamops-service and exposed here as `get_workload_rightsizing`, `get_consolidation_plan` and related ops tools.
- Excluded on purpose: the binary `/security/export` endpoint, master-key and API-key endpoints, and every non-GET endpoint.
- `list_registered_services` (Eureka) is best effort. A deployment may block `/eureka/`.

## Client registration

Build the binary first, then use its absolute path.

Kiro (`.kiro/settings/mcp.json`, workspace or `~/.kiro/settings/mcp.json`, user level):

```json
{
  "mcpServers": {
    "xamops": {
      "command": "/absolute/path/to/xamops-mcp/bin/xamops-mcp",
      "args": ["--groups", "shared,ops,finops,secops"],
      "env": {
        "XAMOPS_BASE_URL": "https://live.xamops.com",
        "XAMOPS_COOKIE_FILE": "/Users/you/.xamops/cookie",
        "XAMOPS_MCP_USER_LABEL": "you"
      },
      "disabled": false
    }
  }
}
```

Claude Desktop (`claude_desktop_config.json`) and Cursor (`.cursor/mcp.json`) use the same `mcpServers` shape:

```json
{
  "mcpServers": {
    "xamops": {
      "command": "/absolute/path/to/xamops-mcp/bin/xamops-mcp",
      "env": {
        "XAMOPS_COOKIE_FILE": "/Users/you/.xamops/cookie"
      }
    }
  }
}
```

To give a team member only a subset, set `--groups` (for example `finops`) or `XAMOPS_MCP_DISABLE_TOOLS`.

## Troubleshooting

- **401 or "session expired or missing"**: the `JSESSIONID` is older than 1 day or was invalidated by logging out. Log in again and replace the cookie.
- **Redirect to `/login`**: the gateway sends unauthenticated requests to the login page. The server does not follow redirects and reports it as an expired session.
- **404 or 400 on `get_resource`**: resource ids containing `/` are sent as `%2F`, which Spring's firewall likely rejects. Use ids without slashes.
- **403**: your XamOps user lacks access to that account or feature. The server message is passed through.
- **Refusing http:// base URL**: plain HTTP is allowed only for loopback hosts, so the cookie never travels in cleartext.
- **Nothing in the client but no error**: logs and the audit log go to stderr. Set `XAMOPS_MCP_AUDIT_FILE` and check the client's MCP log.
- **Result marked `truncated`**: raise `maxItems`, narrow the query (`accountId`, `severity`, dates) or raise `XAMOPS_MCP_MAX_RESPONSE_BYTES`.

## Development

```sh
go build ./... && go vet ./... && go test ./...
bash scripts/smoke-stdio.sh
```

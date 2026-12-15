# 07 — XamPulse Architecture and Connectivity Workflow

This document describes XamPulse as the repository currently implements it. XamPulse is not a
standalone backend service. It combines code in `xamops-service`, the React application, an EC2
host agent, a bundled OpenTelemetry Collector, an optional eBPF tracer, an edge proxy, ClickHouse,
PostgreSQL, Redis, and optional customer-owned S3 archive storage.

The diagrams distinguish the **XamPulse host agent** from the older **XamOps agent**. They are
separate binaries, use different authentication and ingestion paths, and store different data.

---

## 7.1 Executive summary

1. An AWS account is first connected to XamOps with a customer IAM role, role ARN and External ID.
   XamOps assumes that role with STS for read-only EC2, SSM, CloudFormation and related API calls.
2. XamPulse Setup records account, region, target and retention settings in PostgreSQL and gives the
   administrator a CloudFormation create/update link.
3. The customer-approved XamPulse stack creates optional archive resources plus SSM documents and
   associations. Regional add-on stacks create only SSM installation resources.
4. AWS Systems Manager runs the signed installer on selected Linux EC2 instances.
5. The host agent proves its EC2 identity with IMDSv2 credentials and a nonce-bound signed
   `sts:GetCallerIdentity` request. XamOps checks that the instance is inside the configured target.
6. The agent receives short-lived access credentials and a desired collector configuration. It
   supervises `xampulse-otelcol`, sends heartbeats, and processes reload, upgrade and uninstall commands.
7. The local collector gathers host/container metrics, logs and traces, applies redaction, queues data
   on disk, and sends OTLP/HTTP to the public XamOps ingest URL.
8. nginx authenticates the token through `xamops-service`, replaces client tenant headers with trusted
   values, and forwards the body to the private OpenTelemetry gateway.
9. The gateway strips tenant attributes supplied by the client, stamps the trusted account/instance/
   retention values, normalizes log severity and writes landing tables in ClickHouse. Materialized
   views convert landing rows into tenant-scoped logs, metrics, traces and rollups; backend jobs write
   platform events and other derived data.
10. The React UI calls tenant-authorized REST APIs in `xamops-service`. Query services read ClickHouse;
    control-plane services read PostgreSQL; selected pages also read AWS APIs through the account role.

Backing sources include `service/AwsClientProvider.java`, `xampulse/service/setup/XamPulseSetupService.java`,
`cloudformation/xamops-xampulse.yml`, `xamops-agent/internal/xampulse/`,
`deploy/xampulse/uat/nginx-xampulse.conf.template`, `deploy/xampulse/otel-gateway.yaml`, and
`frontend-app/src/api/xampulseApi.ts`.

---

## 7.2 Full system connectivity

```mermaid
flowchart LR
    U[User browser]

    subgraph AWS[Customer AWS account]
        ROLE[XamOps connection role\nRole ARN + External ID]
        API[AWS APIs\nEC2 / SSM / CloudFormation\nAuto Scaling / CloudWatch]
        CFN[XamPulse CloudFormation stacks]
        SSM[AWS SSM Agent\nand State Manager association]
        EC2[Selected Linux EC2 host]
        XPA[XamPulse host agent]
        OTC[Bundled xampulse-otelcol]
        BEYLA[Optional Grafana Beyla\neBPF tracer]
        S3[Customer S3 log archive\noptional]

        CFN --> SSM
        SSM -->|install / update / remove| XPA
        XPA -->|supervises| OTC
        BEYLA -->|local OTLP spans| OTC
        EC2 --- XPA
    end

    subgraph Edge[XamOps public edge]
        ALB[ALB / HTTPS]
        NGX[nginx / API gateway]
        ALB --> NGX
    end

    subgraph Platform[XamOps platform]
        SPA[React frontend]
        APP[xamops-service\nXamPulse controllers and services]
        PG[(PostgreSQL\ncontrol plane)]
        REDIS[(Redis\nsessions, tickets, gates)]
        OTGW[Private OpenTelemetry gateway]
        CH[(ClickHouse\ntelemetry and rollups)]

        SPA --> APP
        APP --> PG
        APP --> REDIS
        APP -->|tenant-scoped reads / platform writes| CH
        OTGW -->|ClickHouse exporter| CH
    end

    U -->|load SPA and call REST/WebSocket| ALB
    NGX --> SPA
    NGX --> APP

    APP -->|STS AssumeRole| ROLE
    ROLE --> API
    APP -->|inventory, setup checks, facts, explicit refresh| API
    APP -->|CloudFormation create/update URL| U
    U -->|approve stack in AWS console| CFN

    XPA -->|enrol, config, heartbeat| NGX
    OTC -->|OTLP/HTTP + bearer token| NGX
    NGX -. auth_request .-> APP
    NGX -->|trusted tenant headers| OTGW

    APP -->|hourly Parquet archive via archive role| S3
```

The production/UAT topology keeps the OpenTelemetry gateway and ClickHouse on a private telemetry
host. The application host's nginx and backend reach that host over private addresses. Agents reach
the same public ALB as users. See `deploy/xampulse/uat/README.md`.

---

## 7.3 AWS account connection and XamPulse setup

### 7.3.1 Existing XamOps account connection

XamPulse reuses the normal XamOps AWS account connection. `CloudAccount` stores the AWS account ID,
role ARN and External ID. `AwsClientProvider` uses STS `AssumeRole` and caches regional AWS SDK clients.
The browser never receives AWS credentials.

The existing onboarding path is described in [03-application-flow.md](03-application-flow.md#32-cloud-account-onboarding).
XamPulse does **not** replace or modify that connection role.

### 7.3.2 XamPulse-specific setup

```mermaid
sequenceDiagram
    actor A as Account admin
    participant UI as XamPulse Setup UI
    participant API as xamops-service
    participant PG as PostgreSQL
    participant AWS as AWS via connection role
    participant CFN as Customer CloudFormation
    participant SSM as Systems Manager
    participant HOST as Selected EC2 host

    A->>UI: Open Setup for connected AWS account
    UI->>API: GET /xampulse/accounts/{id}/setup and /instances
    API->>PG: Read xp_account_config, regions and agents
    API->>AWS: Read inventory / EC2 / SSM eligibility when needed
    API-->>UI: Discovered, SSM-managed, in-scope, enrolled and reporting status

    A->>UI: Choose region, targets, retention and archive settings
    UI->>API: POST setup-plan or region plan
    API->>PG: Save planned config and target state
    API-->>UI: CloudFormation create/update URL and parameters
    UI-->>A: Open AWS approval page
    A->>CFN: Review and create/update stack

    CFN->>SSM: Create install document and association
    SSM->>HOST: Run installer now and every 30 minutes
    loop every 30 seconds
        API->>AWS: Stack watcher reads stack status
        HOST->>API: Agent heartbeat
    end
    API->>PG: PLANNED → DEPLOYING → VERIFYING
    API->>API: Verify heartbeat and telemetry landed
    API->>PG: VERIFYING → CONNECTED
    UI->>API: Refresh setup overview
    API-->>UI: Connected / degraded status and coverage counts
```

Main implementation files:

- `xampulse/controller/XamPulseSetupController.java`
- `xampulse/service/setup/XamPulseSetupService.java`
- `xampulse/service/setup/InstanceCandidateService.java`
- `xampulse/service/setup/XamPulseStackWatcher.java`
- `cloudformation/xamops-xampulse.yml`
- `cloudformation/xamops-xampulse-region.yml`

### 7.3.3 What the XamPulse stacks create

The **global/home-region stack** can create:

- a narrowly trusted archive IAM role;
- an optional encrypted S3 archive bucket and KMS key;
- an SSM installation document;
- SSM associations targeting explicit instance IDs, one tag, or all SSM-managed instances.

A **regional add-on stack** creates only the SSM document and associations in that region. It creates
no IAM role, S3 bucket or KMS key. Associations run every 30 minutes and also run immediately after
creation (`ApplyOnlyAtCronInterval: false`).

Target modes are:

- `InstanceIds`: only the named instances;
- `Tag`: instances matching the configured tag, plus explicitly added IDs;
- `AllManaged`: every eligible SSM-managed instance.

---

## 7.4 Agent and component responsibilities

| Component | Runs where | Purpose | Authentication / destination |
|---|---|---|---|
| **AWS SSM Agent** | Customer EC2 | Executes the XamPulse install document. It is a deployment mechanism, not the telemetry agent. | Uses the instance's SSM role and AWS Systems Manager. |
| **XamPulse host agent** (`cmd/xampulse-agent`) | Selected Linux EC2 | Enrolment, token refresh, desired config, collector supervision, DNS observation, heartbeat, upgrade and uninstall commands. | Proves EC2 identity with IMDSv2 + signed STS request; calls `/api/v1/agent/xampulse/*`. |
| **xampulse-otelcol** | Same EC2, supervised by host agent | Collects host/process/container metrics, files/journald/Docker logs and local OTLP traces; redacts, batches and queues telemetry. | Reads the access token from a file and sends OTLP/HTTP to `/xampulse-ingest`. |
| **`xampulse_ec2` collector receiver** | Inside xampulse-otelcol | Adds Linux pressure stall information, ENA allowance counters and IMDS Spot/maintenance notices when supported. | Local collection only; output joins the metric pipeline. |
| **Grafana Beyla** | Same EC2, optional root service | eBPF application tracing for listening HTTP/gRPC/database workloads without changing application code. | Sends spans to the host's local OTLP receiver; never sends directly to XamOps. |
| **Application OTel SDKs** | Customer applications, optional | Produce explicit application traces with richer service/route context. | Send to `127.0.0.1:4317/4318` on the host agent collector. |
| **OpenTelemetry gateway** | Private XamOps telemetry host | Removes client tenant attributes, stamps trusted headers, normalizes logs and exports telemetry to ClickHouse. | Only nginx/application-host network access; ClickHouse writer credentials. |
| **Legacy XamOps agent** (`cmd/agent`) | Kubernetes cluster or standalone VM/DB host | K8s resources, Trivy, Kubescape, OpenCost, Karpenter, Prometheus/autoscaling, DB diagnostics, legacy disk and SRE batches. | API key; JSON to `/api/v1/agent/ingest`. This is a separate path and does not use XamPulse OTLP ingestion. |

The explicit separation is stated in `xamops-agent/cmd/xampulse-agent/main.go`: the XamPulse host agent
does not share code with the legacy `cmd/agent`.

---

## 7.5 Host installation, identity proof and control loop

```mermaid
sequenceDiagram
    participant SSM as SSM install document
    participant INST as Signed release endpoint
    participant AG as XamPulse host agent
    participant IMDS as EC2 IMDSv2
    participant API as xamops-service agent API
    participant STS as AWS regional STS
    participant PG as PostgreSQL
    participant COL as xampulse-otelcol

    SSM->>API: GET desired-state(accountId, instanceId, feature)
    API-->>SSM: INSTALL / SKIP / OFF and desired release
    SSM->>INST: Download signed checksums and binaries
    SSM->>SSM: Verify signature and SHA-256
    SSM->>AG: Install and start systemd service

    AG->>IMDS: Read instance identity document with IMDSv2
    AG->>API: POST /enroll/challenge(region)
    API-->>AG: Single-use nonce
    AG->>IMDS: Read temporary instance-profile credentials
    AG->>AG: Sign regional STS GetCallerIdentity + nonce
    AG->>API: POST /enroll(signed request, host metadata)
    API->>STS: Replay/verify signed identity request
    STS-->>API: AWS account and role identity
    API->>PG: Confirm account, region and target scope
    API->>PG: Save agent and hashed refresh credential
    API-->>AG: Access token, refresh token and initial config

    AG->>COL: Render config and start collector
    loop every 30 seconds
        AG->>API: heartbeat(queue, sources, errors, DNS names)
        API->>PG: last seen and health
        API-->>AG: NONE / RELOAD_CONFIG / UPGRADE / UNINSTALL
    end
    AG->>API: refresh token when access token expires
```

Important properties:

- Instance-profile credentials are held in memory and are not sent as raw credentials.
- The nonce is signed, single-use and region-bound.
- Enrolment is accepted only if the account is active and the instance matches the configured target.
- Revoked or out-of-scope agents stop collection and uninstall.
- Release files are accepted only after signature and checksum verification.
- The host agent stores state under `/var/lib/xampulse`; installed binaries live under `/opt/xampulse`.

Sources: `internal/xampulse/enroll.go`, `identity.go`, `agent.go`, `heartbeat.go`,
`service/agent/AgentEnrollmentService.java`, and the SSM body in `cloudformation/xamops-xampulse*.yml`.

---

## 7.6 What the XamPulse collector collects

The server sends an `AgentConfig`; the host agent validates it and renders collector YAML from
`xamops-agent/xampulse/templates/linux.yaml.tmpl`.

### Collection levels

| Level | Main behavior |
|---|---|
| `T0` | Host metrics every 60 seconds. Logs, process detail and traces are off. |
| `T1` | Metrics every 30 seconds, configured logs, per-core CPU, traces and significant-process samples when the collector supports filtering. |
| `T2` | T1 data plus all enabled process CPU/memory samples rather than only significant processes. |

### Metrics

- CPU, load, memory, paging, filesystem, disk, network, process count;
- optional process CPU/memory and cgroup identity;
- per-core CPU idle/busy;
- Docker CPU, memory, network, restart, uptime, PID and throttling data;
- EC2 pressure, ENA allowance and Spot/maintenance signals from `xampulse_ec2`;
- connection-tracking counters when the kernel exposes them.

### Logs and changes

- system log files and journald;
- Docker JSON logs;
- administrator-configured custom paths;
- package install/upgrade/removal logs used by Change Intelligence;
- stack-trace recombination and severity parsing;
- account redaction rules plus built-in redaction defaults.

### Traces and service connectivity

- application OTel SDK spans sent to local OTLP;
- optional Beyla eBPF spans for services, HTTP/gRPC calls and database calls;
- URL query strings, process command lines and configured secrets are removed/redacted locally;
- DNS observations are sent in heartbeats so private IP peers can be given useful names.

The collector uses a persistent file-backed sending queue. If the XamOps gateway is unavailable,
data waits on the host and retries instead of being discarded immediately.

---

## 7.7 Telemetry ingestion and tenant stamping

```mermaid
sequenceDiagram
    participant COL as EC2 xampulse-otelcol
    participant NGX as XamOps nginx
    participant AUTH as xamops-service ingest auth
    participant GW as Private OTel gateway
    participant LAND as ClickHouse landing tables
    participant MV as Materialized views
    participant HOT as Tenant telemetry tables

    COL->>NGX: OTLP/HTTP gzip /xampulse-ingest + bearer token
    NGX->>AUTH: internal auth_request(token, internal secret)
    AUTH->>AUTH: Verify signed token, ACTIVE agent and daily quota
    AUTH-->>NGX: tenant ID, instance ID and retention days
    NGX->>NGX: Remove client X-Xp-* and Authorization headers
    NGX->>GW: OTLP body + trusted X-Xp-Tenant/Instance/Retain headers
    GW->>GW: Delete client xp.* resource attributes
    GW->>GW: Stamp trusted tenant, instance and retention
    GW->>GW: Normalize log severity and batch
    GW->>LAND: ClickHouse exporter inserts logs/metrics/traces
    LAND->>MV: Insert-time transformation
    MV->>HOT: xp_logs / xp_metric_points / xp_spans
    HOT->>HOT: 1m/5m/1h rollups, span stats and volume summaries
```

The backend is in the ingest **authorization** path but not in the large telemetry-body path. nginx
forwards the body directly to the private gateway after authorization.

Tenant controls are layered:

1. the agent cannot choose its tenant during enrolment;
2. nginx overwrites all trusted headers;
3. the gateway deletes any client-provided `xp.tenant_id`, `xp.instance_id`, retention or demo flag;
4. ClickHouse materialized views drop rows with tenant `0`;
5. UI reads use a reader account and a tenant row policy;
6. `ClickHouseExecutor` accepts only `ScopedSql`, requires a tenant predicate, forbids `SET`, `SETTINGS`, semicolons and non-SELECT statements, and sets `SQL_xp_tenant` itself.

Sources: `deploy/xampulse/uat/nginx-xampulse.conf.template`, `deploy/xampulse/otel-gateway.yaml`,
`service/agent/IngestAuthorizer.java`, `service/query/ClickHouseExecutor.java`, and ClickHouse migrations
under `xamops-service/src/main/resources/xampulse/clickhouse/`.

---

## 7.8 Data stores and what goes into each

| Store | XamPulse data | Writer | Reader |
|---|---|---|---|
| **PostgreSQL** | account/region setup, target state, agent identities and credentials, log-source config, rules, alert state, incidents/timeline, silences, encrypted notification channels, saved views, audit and usage metadata | `xamops-service` JPA services | `xamops-service` control-plane APIs and jobs |
| **ClickHouse** | logs, raw metric points, metric rollups, spans, APM rollups, events, DNS names, process/cgroup data, stored CloudWatch points, baselines and usage rollups | OTel gateway plus restricted backend platform writer | Tenant-scoped query services through the reader pool |
| **Redis** | application sessions, single-use live-tail tickets, shared CloudWatch refresh gates and related short-lived coordination | backend | backend / WebSocket handlers |
| **Customer S3** | optional hourly Parquet log archive and manifests under the XamPulse prefix | archive job using the narrowly trusted archive role | optional archive-search path |
| **AWS APIs** | current inventory, stack status, EC2 facts and explicit CloudWatch refresh results | AWS itself | backend through STS-assumed customer role |

PostgreSQL tables start in `V20261124_1__xampulse_account_config_and_agents.sql` and
`V20261124_2__xampulse_alerting.sql`. ClickHouse schemas are `V001__logs.sql`, `V002__metrics.sql`,
`V004__events.sql`, `V005__rollups.sql`, `V010__cloudwatch_points.sql`, `V012__process_cgroup.sql`,
`V013__traces.sql` and `V014__dns_names.sql`.

### Hot and archive retention

- Per-account retention days are stamped onto telemetry at ingest.
- Landing tables have a short two-hour TTL; normalized tables hold the useful rows.
- Metric rollups retain progressively coarser history.
- When archive is enabled, `ArchiveWriterJob` exports closed log hours per tenant/region to Parquet,
  writes deterministic S3 keys and advances a PostgreSQL watermark only after all regions succeed.
- Repeated archive failures can mark the account `DEGRADED` and temporarily extend hot retention.

---

## 7.9 Data that comes from AWS without the host agent

XamPulse does not rely only on host telemetry.

```mermaid
flowchart LR
    UI[Host / Infrastructure / Setup pages] --> APP[xamops-service]
    APP --> INV[Existing XamOps inventory projection]
    APP -->|fallback or fresh detail| ROLE[Customer connection role]
    ROLE --> EC2[EC2 Describe APIs]
    ROLE --> SSM[SSM managed-node APIs]
    ROLE --> CFN[CloudFormation Describe APIs]
    ROLE --> ASG[Auto Scaling APIs]
    ROLE --> CW[CloudWatch GetMetricData\nonly on user Refresh]
    CW --> CHP[(xp_cloudwatch_points)]
```

- Setup discovery reads the existing inventory projection first and falls back to live EC2/SSM calls
  when inventory is stale.
- Host 360 reads EC2 facts, status checks, volumes, AMI, instance type, security groups and Auto Scaling
  membership through the account role. These calls do not require the XamPulse agent.
- CloudWatch is **not** polled in the background. A user explicitly presses Refresh; the result is converted
  to operator units and stored in ClickHouse for later free reads.
- CloudFormation status is polled by the stack watcher; XamOps does not silently create or update the customer's
  stack without the administrator approving the AWS console action.

Sources: `InstanceCandidateService.java`, `Ec2FactsService.java`, `CloudWatchViewService.java`,
`AwsStackReader.java` and `XamPulseStackWatcher.java`.

---

## 7.10 Backend query path and XamOps UI rendering

```mermaid
sequenceDiagram
    actor U as User
    participant SPA as React XamPulse page
    participant RQ as TanStack Query
    participant API as XamPulse REST controller
    participant AUTH as AccessGuard + QueryScopeFactory
    participant SVC as Query / insight service
    participant CH as ClickHouse reader
    participant PG as PostgreSQL
    participant AWS as Customer AWS APIs

    U->>SPA: Select account, time range and filters
    SPA->>RQ: Build query key and typed request
    RQ->>API: /api/xamops/xampulse/...
    API->>AUTH: Authorize every cloud_account_id and bound range
    alt telemetry page
        AUTH->>SVC: Authorized QueryScope
        SVC->>CH: Tenant-scoped SELECT
        CH-->>SVC: Logs / metrics / traces / events / rollups
    else setup or alert control data
        API->>PG: Config, agents, rules, incidents or channels
    else AWS detail or explicit refresh
        API->>AWS: Assume customer role and call scoped API
    end
    SVC-->>API: DTO
    API-->>RQ: JSON
    RQ-->>SPA: Cache and refresh result
    SPA-->>U: Cards, tables, charts and timelines
```

The SPA route is `frontend-app/src/pages/XamPulsePage.tsx`. It lazy-loads these views:

- **Overview** — fleet health and attention summary;
- **Infrastructure** — discovered AWS estate and observability coverage;
- **Hosts / Host 360** — host metrics, processes, changes, AWS facts and CloudWatch;
- **Containers / Container 360** — Docker inventory and performance;
- **APM** — services, call map, endpoints and traces;
- **Logs** — search, histogram, facets, patterns and live tail;
- **Metrics** — typed metric catalog and chart builder;
- **Alerts** — incidents, custom/predefined rules, silences and channels;
- **Insights** — health, forecasts, anomalies and evidence-backed findings;
- **Setup & Storage** — account connection, target scope, agents, sources, retention and trust.

`frontend-app/src/api/xampulseApi.ts`, `xampulseSetupApi.ts` and `xampulseAlertsApi.ts` are typed
clients. `hooks/xampulse/useXamPulseQueries.ts` uses TanStack Query for caching, polling and sliding
windows. The browser talks only to `xamops-service`; it does not connect directly to ClickHouse or AWS.

### Live log tail

The Logs page first requests a 30-second single-use ticket. It then opens `/xampulse-ws/tail`.
The backend consumes the ticket, revalidates account access every 30 seconds, polls ClickHouse by
`ingest_ts` once per second, and sends bounded row batches over the WebSocket. Ticket storage is shared
through Redis. See `useLogTail.ts`, `XamPulseTailWebSocketHandler.java` and `TailTicketService.java`.

---

## 7.11 Alerts, incidents, email and insights

```mermaid
flowchart LR
    CH[(ClickHouse telemetry)] --> EVAL[Leader-elected alert evaluator\nevery minute]
    PG[(PostgreSQL rules and state)] --> EVAL
    EVAL --> CUSTOM[Custom rule state machine]
    EVAL --> PREDEF[Predefined infrastructure state machine]
    CUSTOM --> INC[Incident service]
    PREDEF --> INC
    INC --> PG
    INC --> ROUTER[Notification router]
    ROUTER --> EMAIL[Email]
    ROUTER --> SLACK[Slack]
    ROUTER --> TEAMS[Teams]
    ROUTER --> WEBHOOK[Webhook]
    CH --> BASE[Baseline / forecast / health jobs]
    BASE --> UI[Insights, charts and explanations]
    PG --> UI
```

- `AlertEvaluator` evaluates enabled custom rules every minute and keeps state in PostgreSQL.
- `PredefinedAlertEvaluator` evaluates the closed infrastructure catalog and account-specific settings.
- Firings open or join incidents; incident actions and timeline events remain in PostgreSQL.
- Silences suppress delivery but do not erase incidents.
- Custom rules use their routing channel IDs and dedupe window.
- Predefined incidents claim one email attempt for each OPEN phase; acknowledgement blocks later claims,
  and unacknowledgement permits the next qualifying trigger rather than sending immediately.
- Channels support email, Slack, Teams and webhook senders. Channel configuration is encrypted at rest.
- `BaselineJob`, anomaly, forecast, health, topology and investigation services read tenant telemetry and
  produce the Insights/Explain experience. Only one backend replica runs scheduled XamPulse jobs through
  the XamPulse leader lease.

---

## 7.12 Failure and recovery behavior

- **Gateway unavailable:** the collector retries indefinitely using its disk-backed queue.
- **Invalid/revoked token:** nginx refuses ingest; the agent refreshes or re-enrols. A confirmed out-of-scope
  decision uninstalls the host agent.
- **ClickHouse unavailable:** pages return a store-unavailable error; PostgreSQL setup/control state remains.
- **AWS permission missing:** the SDK permission interceptor records the missing action; Setup shows incomplete
  eligibility instead of treating unknown as healthy/offline.
- **Stack deploying or failed:** Setup shows wait/repair guidance. It does not use a create link for an existing stack.
- **No heartbeat:** a connected account eventually becomes `DEGRADED`; it can recover when heartbeats and data return.
- **Archive failures:** the watermark does not advance, retries overwrite deterministic keys, and repeated failures
  degrade the account while protecting unarchived hot data.
- **Multi-replica backend:** scheduled jobs use a leader lease; shared Redis gates protect ticket and refresh behavior.

---

## 7.13 Current implementation constraints

1. A Linux server runs one XamPulse agent pointed at one XamOps environment. If two environment stacks target the
   same host, the most recent installer wins (`deploy/xampulse/uat/README.md`).
2. Windows installation is a placeholder; no Windows association is created by default.
3. CloudWatch refresh is user-triggered because the customer's AWS account is billed for requested metrics.
4. Archive search is feature-flagged off by default and requires a trusted ClickHouse-to-S3 network path.
5. ClickHouse reader isolation combines application-enforced scoped SQL with a row policy keyed by
   `SQL_xp_tenant`; per-tenant ClickHouse users remain a documented go-live improvement.
6. As of the current Add EC2 implementation, semantic review recorded two open edge cases: an explicit-ID addition
   can lose its resumable CloudFormation approval action after a reload, and one blocked region can globally disable
   Add for otherwise healthy regions. These do not change the core ingestion architecture but should be corrected.

---

## 7.14 Source map

| Area | Primary sources |
|---|---|
| Account connection | `domain/CloudAccount.java`, `service/AwsClientProvider.java`, `controller/AccountManagerController.java` |
| XamPulse setup | `xampulse/controller/XamPulseSetupController.java`, `service/setup/*`, `cloudformation/xamops-xampulse*.yml` |
| Host agent | `xamops-agent/cmd/xampulse-agent/main.go`, `internal/xampulse/*` |
| Collector configuration | `xamops-agent/internal/xampulse/config_render.go`, `xampulse/templates/linux.yaml.tmpl` |
| Optional eBPF APM | installer section in `cloudformation/xamops-xampulse*.yml`, `deploy/xampulse/DEPENDENCIES.md` |
| Legacy XamOps agent | `xamops-agent/cmd/agent/main.go`, `internal/collector/*`, `internal/pusher/pusher.go` |
| Edge and gateway | `deploy/xampulse/uat/nginx-xampulse.conf.template`, `deploy/xampulse/otel-gateway.yaml` |
| ClickHouse schemas | `xamops-service/src/main/resources/xampulse/clickhouse/` |
| PostgreSQL control plane | `db/migration/V20261124_1__...sql`, `V20261124_2__...sql`, `xampulse/domain/*` |
| Query isolation | `service/query/QueryScopeFactory.java`, `TenantScopedQueryBuilder.java`, `ClickHouseExecutor.java` |
| AWS enrichment | `service/aws/Ec2FactsService.java`, `CloudWatchViewService.java` |
| Alerts and incidents | `service/alert/*`, `controller/XamPulseAlertsController.java`, `XamPulseIncidentsController.java` |
| Insights | `service/insight/*` |
| Archive | `service/archive/*`, `cloudformation/xamops-xampulse.yml` |
| Frontend | `frontend-app/src/pages/XamPulsePage.tsx`, `pages/xampulse/*`, `api/xampulse*.ts`, `hooks/xampulse/*` |

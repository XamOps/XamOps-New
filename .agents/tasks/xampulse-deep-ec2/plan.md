# XamPulse: reaching Datadog / Dynatrace / New Relic level for EC2 (plan)

First written 2026-11-10; rewritten 2026-11-23 after comparing how the three leaders present EC2 data.
Direction (Aditya): deep EC2 monitoring, far beyond the old Observability (Beta) page; every step is engineering
**and** UI/UX, judged by how useful it is to the person looking at it.

## 1. How we work (applies to every step)

**Start from the question, not the data.** Each screen, section and widget names the question it answers. If no
real operator question needs it, it is cut. Order of every page: *status -> what is wrong -> why -> what to do ->
evidence*. A chart without an interpretation next to it is unfinished work.

**Three users, three jobs:**

| Who | Job | Their first question |
|---|---|---|
| On-call engineer | Fix the problem now | "What is broken, since when, and what do I do?" |
| Platform / DevOps lead | Keep the fleet healthy, plan capacity | "Which hosts are at risk, by team / service / ASG?" |
| Manager / FinOps | Spend well, report up | "Are we paying for capacity we do not use, and is it safe to cut?" |

**Definition of done for any UI change:** answers its named question with real data from a live instance;
correct units and time context; honest no-data; one click from every number to its evidence; light + dark,
1440 / 1024 / 390 px, keyboard; screenshot attached; the benchmark question it serves gets faster (section 4).

## 2. What we borrow from each leader (UI patterns, not features)

| Leader | Their core idea | Pattern we adopt | Where in XamPulse |
|---|---|---|---|
| Datadog | **Tags everywhere** | Group / filter / colour any list or map by any AWS tag, type, AZ, ASG; host map coloured by any metric | Hosts, Overview, Metrics |
| Datadog | **Quick look without losing your place** | Side panel from any list; full page for depth | Hosts list -> panel -> Host 360 |
| Datadog | **Everything linked by host + time** | Brush a chart -> same window in Logs / Changes / Processes | All drilldowns |
| Dynatrace | **One problem, one root cause** | Related alerts across hosts merge into one problem with the likely cause first | Alerts / Incidents, Overview |
| Dynatrace | **Notifications bar on the entity** | Host 360 header shows open problems + changes before any chart | Host 360 |
| Dynatrace | **Top contributors** | Every saturation chart shows "top 5 processes / mounts / peers causing it" | CPU, Memory, Storage, Network |
| Dynatrace | **Topology** | Per-host "talks to" table first, map later (eBPF decision pending) | Host 360 Network |
| New Relic | **Golden signals per entity** | Every entity (host, container, integration) has the same 4-signal header | Host / Container / Integration pages |
| New Relic | **Every page is a query you can edit** | "Open this chart in Metrics" and saved views, before a full query language | Metrics, Hosts |

## 2b. Visual language: XamOps identity (references: login page + AWS cost page, read from code)

Sources: `pages/LoginPage.tsx` + `styles/login.css`; `pages/CostPage.tsx` + `components/Cost/*`.

| Element | XamOps reference | XamPulse token / class |
|---|---|---|
| Accent | Login brand `#1be68b`, ink `#04231a` | `--xp-accent #1be68b`, `--xp-on-accent #04231a` (10.1:1) |
| Accent as text | Login `#0b8f5a` fails 4.5:1 on white (4.13) | `--xp-accent-text #087a4c` light (>= 4.9:1), `#1be68b` dark |
| Page titles | Instrument Serif, italic as emphasis (no bold) | `.xp-title` (`--xp-display`), `<em>` for the accent word |
| Numbers, card headings | Space Grotesk 600/700 | `--xp-num` on `.xp-kpi__v`, card h2/h3 |
| Reading text | Inter | `--xp-font` |
| Monospace | Not used for labels | Only ids, logs, code |
| KPI row | Cost page: one card, hairline-split columns, tinted icon tile, 10 px uppercase label, 26 px bold value, 11 px context | `xp-grid--kpi` + `KpiTile icon tone` |
| Cards | White, 7 to 8 % hairline, 10 px radius; hero cards 20 px with long soft shadow | `.xp-card`, `--xp-radius` |
| Proof chips | Login "EC2 Rightsizing -$178/mo" floating chip | Use for findings with a saving or risk figure |

Contrast and CSS/JS token parity are enforced by `components/XamPulse/ui/contrast.test.ts`.

## 3. UX rules (non-negotiable, already partly enforced by the Nov 17 review)

1. Never show Healthy without a measurement; no-data is its own state with a reason.
2. Units are correct (load is not %, rates say /s, sizes are binary), every number has its time range and freshness.
3. One threshold definition per signal, shared by list and detail.
4. Every finding = verdict + evidence + next step + link. Never a bare "Warning".
5. Account and instance identity survive every click (multi-account safe).
6. Cost is never invented: a missing price is said in words, never $0.
7. Billed AWS calls are explicit (CloudWatch Refresh shows count + cost before and after).
8. Fixed pages are opinionated defaults; anything the user narrows (filters, grouping, range) is shareable by URL.

## 4. Benchmark: how we measure "their level"

Run a Datadog trial on the same UAT instances and time each question in both tools after every step.
"Reached" = XamPulse answers each in the same or less time with the same or better confidence.

| # | Question | User |
|---|---|---|
| 1 | Which instances are unhealthy right now, and why (one line each)? | On-call |
| 2 | Why was host X slow at 03:00 yesterday? | On-call |
| 3 | What changed on host X before the error spike? | On-call |
| 4 | Which process is eating CPU / memory on host X, and since when? | On-call |
| 5 | Is host X being throttled by AWS (credits, EBS, network allowance)? | On-call |
| 6 | Is the disk going to fill, and when? | On-call |
| 7 | Did nginx / postgres / my service stop or restart anywhere? | On-call |
| 8 | Show me errors in logs for service Y across all hosts in the last hour | On-call |
| 9 | Which hosts in ASG / team / environment Z are at risk? | Lead |
| 10 | Which instances have no agent / no data? | Lead |
| 11 | Which hosts are near their EBS IOPS or throughput limit? | Lead |
| 12 | Is this host an outlier compared to its peers? | Lead |
| 13 | Which instances are idle or oversized, and what would I save? | FinOps |
| 14 | What does this host cost per unit of work it actually does? | FinOps |
| 15 | Which hosts expose ports to the internet they should not? | Lead |
| 16 | Is AWS planning maintenance / retirement on any of my instances? | Lead |
| 17 | One incident across 5 hosts: is it one problem or five? | On-call |
| 18 | Alert me when a host is about to run out of something, not after | Lead |

## 5. Roadmap (each step = engineering + UX + done-when)

### Step 1. Trust (now)
* Engineering: fill the three host-list fields still blank in production (EC2 state, tags, network rates); commit
  and push the uncommitted XamPulse work; UAT deployment with real ClickHouse, nginx, release pipeline
  (`scripts/xampulse/build-release.sh` + CI, signed agent); 20 to 50 real instances for two weeks.
* UX: Nov 17 review issues (units, no-data, thresholds, navigation, log paging, first-seen) are fixed in the tree;
  keep them pinned by tests.
* Done when: benchmark Q1, Q2, Q4, Q5, Q6 answered from real UAT data with no wrong number.

### Step 2. Fleet level (Datadog strength)
* Engineering: every EC2 instance in Hosts from the inventory (agent / no agent column); tags, type, AZ, ASG, state
  per row; group-by and filter by any of them; host map coloured by any metric; saved views; multi-account.
* UX: quick-look side panel from the list; grouped list with per-group health ("ASG web-prod: 2 of 12 at risk");
  coverage gaps shown as a work queue ("14 instances without agent, 3 in prod").
* Done when: Q9, Q10, Q11, Q16 in under 30 seconds.

### Step 3. Discovery and integrations (Dynatrace / Datadog strength)
* Engineering: process / service discovery on by default; "process missing" and "service restarting" alerts;
  auto-enabled nginx, Apache, MySQL, Postgres, Redis, MongoDB, JVM, systemd; log pipelines per integration; EKS.
* UX: Host 360 "What runs here" section; one page per integration with the same golden-signal header; top
  contributors on every saturation chart.
* Done when: Q7, Q8 answered; a new host shows its software with zero configuration.

### Step 4. Intelligence across hosts (Dynatrace Davis strength)
* Engineering: correlate alerts into one problem across hosts / ASG with likely root cause; baselines and anomaly
  detection for every key metric (today 4); per-host connections table; forecasts on every exhaustible resource.
* UX: Problems view (one card per problem, affected hosts, cause first, timeline); Host 360 header shows open
  problems and recent changes before charts.
* Done when: Q3, Q12, Q17, Q18.

### Step 5. Platform (ongoing)
* Boards (pin any chart), saved queries, PagerDuty / Opsgenie / Jira, API or Terraform for rules; load test at
  thousands of hosts per tenant; HA ClickHouse with backups; per-tenant ClickHouse users (V009 honest limit).

Not planned unless decided: APM / traces (first candidate; collector already speaks OTel), RUM, synthetics, SIEM.

## 6. Decisions

Made (2026-11-10): CloudWatch on demand only (Refresh, stored, no background polling); top-20 processes on by default.

Pending (Aditya): SSM runbooks on (needs `ssm:SendCommand` on the connection role); LLM for plain-English search
(Groq key = third-party data sharing); privileged eBPF agent for service map and profiling.

## 7. Original layer design (still valid)

* **A. AWS view (no agent):** status checks, scheduled events, facts, credits, EBS limits, ENA allowances, cost.
  Built: facts + findings + on-demand CloudWatch (V010 `xp_cloudwatch_points`), exposure and cost/use cards.
* **B. Deep OS view:** per-core CPU + steal/iowait, PSI, top processes, OOM / kernel / systemd / reboot / SSH events,
  ports, forecasts. Largely built in Host 360 (pressure, limits radar, processes, changes).
* **C. Workloads:** auto-discovery + integrations (Step 3). Container 360 v2 built 2026-11-23: verdict (findings,
  restarts, errors in its logs), "no limit" detection (Docker reports the host's memory as the limit), the
  container's own logs (severity with counts, phrase search, volume by severity, paging, live tail), Errors 15m
  column on Containers. Gateway `transform/log_level` raises severity from the line text (Docker sends all as INFO).
* **D. Answers:** Investigate (supported / ruled out / not measurable), scenario playbooks, merged timeline (Step 4).

## 7b. Working order agreed 2026-11-24 (after the external review)

1. Honesty fixes: no "create a ticket" option until ticketing exists; no rightsizing insight until real data
   produces one. **Done 2026-11-24** (pinned by `components/XamPulse/alerts/honesty.test.tsx`).
2. Baseline bands and compare (previous period / yesterday / last week) on Host 360 and Metrics. **Done 2026-11-24.**
   Found and fixed on the way: baselines averaged a metric's label series (CPU learned a constant 12.5% on an
   83%-busy host, memory 18.8% for 68%), and the 14-day window could never give an hour of the week the 3 samples
   it needs, so no baseline was ever written. Now one definition (`BaselineSignal`) for the baseline job, anomaly
   rules, Metrics bands and Host 360; daily rhythm after 3 days, weekly after 3 weeks (28-day window).
3. Cheap Throttle Radar checks from the instance: file descriptors, ephemeral ports, inodes, TCP retransmits,
   listen-queue overflow. **Built 2026-11-24**: radar has 12 checks (inodes from hostmetrics on every agent; the
   other four from the xampulse_ec2 receiver in agent 1.3.0: `xp.fs.file_handles`, `xp.process.open_files`,
   `xp.net.local_ports`, `xp.tcp.segments`, `xp.tcp.listen_queue`), and Investigate has two more causes (OS limit,
   network loss). Release 1.3.0 built in `~/Desktop/xampulse-release-1.3.0`; live once uploaded to S3 `latest/`.
4. "What's different" on a dragged range, built on Investigate (supported / ruled out / cannot tell).
5. Fault-injection lab: ~15 scenarios on a dedicated lab instance (not the shared UAT box), time to correct
   diagnosis in XamPulse vs Datadog / New Relic.
6. Group-by in lists (tag, ASG, account), then a minimal dashboard as a grid of saved Metrics views.

## 7c. Infrastructure layers and observed dependencies (2026-11-25, Smartscape-style)

* **Layers view** (Infrastructure → Layers): Services, Processes, Containers, Hosts, Zones, each with how many
  items have an open incident; selecting an item shows what it runs on (down to its zone), what runs on it, its
  incidents, what it talks to and what uses it. Not a whole-estate graph (users found that unreadable).
  Data: zones from the cached DescribeInstances lookup; process groups per host from `xp_metric_points`
  (`processLatestAll`, latest scrape only, busiest 15, T1 filters under ~1%); incidents from `IncidentService`.
* **Agent 1.4.0** (`xpec2receiver/connections.go`): `xp.net.connections` per direction, process, peer, port
  (and `peer_process` for a peer on the same host), every network namespace (containers too), public addresses
  counted as "public" and never stored, at most 300 series. `xp.net.listening` gains `process`.
  Release built in `~/Desktop/xampulse-release-1.4.0` (end to end checked into the dev ClickHouse).
* **Server** (`ObservedConnections`): peers named from the same account only: inventory private IPs (instances,
  network interfaces), then DescribeNetworkInterfaces descriptions (ELB app/name/id, RDSNetworkInterface,
  ElastiCache, Lambda, EKS), else the address as an "Unknown peer" (DEPENDENCY). Client to server, one entry per
  flow when both agents see it. Managed resources something connects to become OBSERVED; instances stay DISCOVERED.
  Active = seen in 15 min, idle = within 72 h.
* Not built: request rates, errors and latency per connection (needs OpenTelemetry traces or eBPF; parked
  decision, ask first).
* **1.4.0 live on UAT (2026-11-25)**, but almost no process names: the agent runs as user `xampulse` with only
  CAP_DAC_READ_SEARCH, and reading /proc/<pid>/fd links or /proc/<pid>/ns/net needs CAP_SYS_PTRACE (ptrace READ
  mode). User chose "both": **agent 1.4.1** names containers through the Docker API (`docker.go`, already allowed via
  the docker group; `container` / `peer_container` labels) and the installer unit adds CAP_SYS_PTRACE. The unit is
  written by the SSM document embedded in the CloudFormation templates, so it needs the templates uploaded and the
  stack updated; `UNIT_VERSION` makes an install with unchanged binaries still rewrite an older unit.
* **Views** (Infrastructure → Layers): Map (cytoscape fcose per tier, items plus the other ends of their
  connections, selection fades all but the neighbourhood, "hide items with no connections" on above 30), List, and
  Stack (SVG bands like Smartscape's host view).

## 8. Known bugs outside the steps

* Setup wizard does not keep the existing bucket/KMS settings when changing monitoring.
* Update-stack "before" values come from XamOps' last plan, not the stack's real parameters.
* Old XamOps cluster agent on the UAT app box posts to the ngrok domain every few seconds (unrelated, noisy).

## 7d. Logs (2026-11-25)

UAT's real day (≈250k lines) showed: 71% of lines (Docker) had no container name, Java stack traces arrived one
line per frame (8,476 frame lines for 187 exceptions), and a Kafka reconnect loop was ~20% of all lines.
* **Container names on log lines**: `ContainerNameService` maps container_id to name from the container metrics
  (docker_stats labels, 1h rollup, 30 days, cached 1 min per tenant) for search, context, live tail, the new
  Container facet and the noise view. `container:<name>` filters through a parameterised lookup in the WHERE (log SQL
  stays free of literals: the generated-DSL test forbids quotes); a hex value matches the id by prefix.
* **Stack traces joined** in the agent (1.4.2): filelog `recombine` per file; continuations are indented lines,
  "Caused by:", "Suppressed:", Java exception class lines, Python "Traceback"/"XxxError:", Go "goroutine N [".
  Checked end to end: 9 Docker lines became 3, the ERROR line carrying its whole trace.
* **Noise view** (`/logs/noise`): LOOP = steady (in ≥90% of the 10-minute windows that had any logs over ≥30 min:
  ingest gaps are not pauses) and a warning, a hidden failure or ≥1% of lines; HIDDEN_FAILURE = failure words in a
  line at INFO or lower (descriptive "timeout"/"can't" removed after real help text matched); HEAVY = ≥5% of lines.
* Fixed on the way: a pattern's "show lines" searched for literal '#' (server templates) and stripped quotes; it now
  searches the template's two longest literal parts.

## 7e. CPU and memory spikes: the exact cause (2026-11-26)

UAT's real spike (2026-11-25 05:48 UTC, CPU to 100%) showed where XamPulse fell short: container CPU read Docker's
`container.cpu.utilization` gauge, which stays at its first value on real hosts (0.099 for xamops-service all day), a
process named "java" could not be told apart from the other javas or joined to its container, and Top processes had
no "usually" to compare with.
* **Container CPU from Docker's counter**: `container.cpu.usage.total` (ns, cumulative) as a rate, per container id;
  `ContainerCpu` turns ns/s into % of one CPU (a reset is no value, never a spike). Containers list, Container 360,
  Change Intelligence's container_cpu effect and the metric catalog all read it.
* **Process → container**: agent 1.4.3 sends `process.cgroup` (hostmetrics resource attribute); V012 keeps it in the
  landing views' identity keys. `Cgroups.parse` reads the Docker/containerd/CRI-O id (cgroup v1 and v2, systemd and
  cgroupfs drivers, and the relative `/../<id>` form inside a cgroup namespace) or the systemd service of a host process.
  Checked on the 1.4.3 collector: every process resource carried it.
* **Top processes**: "Runs in" (container link, or the service) and "Usually" (median of the hour before, same name in
  the same place). Layers groups processes by name and place; connections find their process by host, name and
  container (older agents: by name).
* **Explain the peak** (`GET /hosts/{id}/explain?signal=CPU|MEMORY`): the worst minute in the range, the spike window
  [peak−2m, peak+3m) against the 60 minutes before, ranked processes (% of host) and containers (% of one CPU, MB),
  then Investigate's supported leads in those minutes. On the real spike it named java in xamops-service, 8.7% → 41.3%
  of the host, and the xamops-service container 16.5% → 61.4% of one CPU. Notes say when the hour before is thin.

## 7f. APM: traces (started 2026-11-26)

Goal: follow a request through the services (Datadog APM, Dynatrace PurePath, New Relic APM), and say which endpoint
or job was busy when a host spiked.
* **Path**: app (OpenTelemetry SDK or Java agent) → the XamPulse agent on the same host (OTLP on 127.0.0.1:4317/4318;
  containers reach it on the Docker bridge addresses, :4318 HTTP, through a small forwarder in the agent, so a bridge
  that is missing never stops the collector) → span-attribute redaction with the account's rules → existing edge
  (token) → gateway (strips client xp.*, stamps tenant/instance/retain) → ClickHouse. On by default, like Datadog's
  agent: nothing is collected unless an app sends spans. Agent 1.5.0.
* **Storage** (V013): `xp_land_traces` (the exporter's exact columns, probed from otelcol-contrib 0.131.0 with
  create_schema), `xp_spans` (tenant, the useful attributes as columns, first exception, retain_days), and
  `xp_span_stats_1m` (calls, errors, time, latency quantiles per service/operation/host/minute). Row policies and grants
  like every other table.
* **Access**: the APM tab uses the `xp-logs` key (traces carry application data like logs do); no new grant migration.
* **UI**: APM tab (services, service map from client→server spans, uninstrumented databases and external hosts),
  service page (requests, errors, latency, endpoints, calls out, slow and failed traces), trace waterfall with span
  details and the trace's logs; log lines link to their trace; Explain names the operations that grew on the host.
* **Built (2026-11-26)**: V013 (also pulls trace_id/span_id out of log text when OTLP gave none, so file logs link to
  traces), gateway traces pipeline, `ApmQueryService` + `/apm/services`, `/apm/services/{s}`, `/apm/traces`,
  `/apm/traces/{id}`, agent 1.5.0 (OTLP receiver on loopback only when 4317/4318 are free, `TraceBridge` on docker0/br-*
  :4318 forwarding POST /v1/traces only, span transform: command lines and URL query strings dropped, redaction rules on
  span and event attributes), APM tab (map with a text fallback, services, service page, trace waterfall, where the time
  went, span details), "Open the trace" from a log line, Setup → Sources help, Explain names requests that grew
  (OPERATION contributors), Exposure names 4317/4318.
* **Verified end to end** with the OpenTelemetry Java agent 2.34.0 (checksum matched Maven Central) on two real
  Tomcat services and Postgres, through the 1.5.0 collector config and the gateway: 60 requests, web→api joined 60/60,
  the token in the query string nowhere, the customer e-mail in the exception masked, SQL literals replaced by `?`,
  container id present, command line dropped on the host and again in ClickHouse. The real `ApmQueryService` on that
  data gave the right services, map, endpoints, failed traces and trace tree.
* **Not verified here**: the Docker bridge path on a real Linux host (unit-tested forwarding only; Docker Desktop has
  no bridge on the Mac), and real UAT apps (needs the user to add the Java agent to their containers).
* **User actions**: upload agent 1.5.0 and apply the association; redeploy the production gateway with
  `deploy/xampulse/otel-gateway.yaml` (traces pipeline); restart the backend (V013 applies at start); add
  `-javaagent` + the OTEL_* settings to xamops-service and billops-service on UAT.
* **Real traces on UAT (2026-11-26, 10:35 UTC on)**: Grafana Beyla (eBPF, telemetry.sdk.name=beyla) traces every
  process on the host into agent 1.5.0, so the map showed 18 services and ~460 remote hosts. Now: host daemons and
  agents are system processes (`ApmPeers.isSystem`), hidden with what only they call unless switched on; every AWS
  endpoint is one "AWS APIs" node broken down by AWS service and region (`ApmPeers.awsApi`); loopback calls are not
  drawn; remote hosts past the 8 busiest fold into "N other hosts"; the map is layered left to right from what nothing
  calls; a selected node gets a panel (called by, calls, members, Open service); services say what traced them.
  On UAT's real hour: about 500 nodes became 16. Seen in that data: api-gateway p95 about 25 s (long-held requests or
  upstream timeouts) and xamops-service failing about 6% of requests.
* **Counting fixed (2026-11-26, from the UAT screenshots)**: a root client/producer span (a background job's SQL or
  AWS call, as Beyla sees it) is a call out, not a request; `held` marks SockJS polling/streaming and WebSocket
  upgrades (counted, out of response times and "slowest"); wildcard server names (`POST /*/*/*/*`) are named from the
  path with ids as {id}. V013 changed (not shipped anywhere yet; local DB migrated by hand and its stored spans
  rewritten). xamops-service on UAT went from "319/min, 6.0% errors, p95 224 ms" to 14/min, 0.24%, p95 159 ms;
  api-gateway p95 from 25 s to 140 ms. Real slow endpoints now visible: finops/wasted-resources 29 s,
  cloudguard/alerts 15 s, label-spend 13 s, auth/initiate-login 4.7 s; the Pricing API fails 22% of calls.
* **Service map redrawn (2026-11-26)**: `ServiceFlowMap` replaces the cytoscape map. Four columns (entry points,
  services, databases and queues, outside services; `utils/xampulse/serviceMapLayout.ts`, barycentre ordering), HTML
  cards with icon, language and their own numbers, health stripe, SVG curves whose thickness and moving dots follow
  traffic (red at 1%+ failed; no motion under prefers-reduced-motion), hover/select lights up neighbours with short
  labels beside the other card, fit and zoom, legend, a text list for screen readers. Checked by screenshot in light,
  dark and focused states (Playwright on a temporary preview page, removed).
* **Map questions from UAT (2026-11-26)**: (1) "3 Postgres": one Postgres runs on the host (10.30.21.26:5432; the
  agent sees one listener); 3,777 SQL calls on pooled connections came from Beyla with their ends reversed (the
  caller's own container address and an ephemeral port as "server"). Ingest now leaves a client span's peer empty when
  its server port is ephemeral (32768-60999); the map puts such calls with the caller's busiest connection to the same
  database system. (2) media-ops and the forecast service in "Entry points": media-ops took no requests (only
  heartbeats out) and the forecast service only its own health checks in that hour (xamops-service calls it about once
  an hour, correctly joined). Ingest now marks a server span from loopback as held = 2 ("from itself": listed, out of
  requests and latency), and an entry point must take requests nothing traced sent. (3) AWS only from xamops-service:
  true; billops and media-ops made no AWS calls since tracing began (only service-registry heartbeats and Postgres).
* **2026-11-27**: billops does call AWS (STS, the three accounts' CUR buckets, instance metadata), in a batch at
  19:13 IST, so it shows on 24 h, not 1 h; media-ops took no requests in 24 h (only heartbeats and Postgres). The
  "192.168.176.5 · 100% failed" node was xamops-service's container address: api-gateway's refused connections while
  it restarted (11:20-11:25 IST); joins now carry the server port and an unanswered call is put on the line to the one
  service the caller reaches on that port (`apmPeerPorts`). Fixed a NullPointerException that broke the map on 24 h
  (Double/double conditional in `max`). The instance's link-local endpoints (metadata, time sync, VPC DNS) are AWS.
* **"An IP and 100% failed" (2026-11-27)**: 4.150.240.10 was Azure Resource Manager (xamops-service reading
  subscription 904f8213-…: Microsoft.Security, CostManagement, Web, AKS). 28 of its 34 calls had no response the tracer
  could read (status 0, Azure answers over HTTP/2) while the app logged results: ingest now marks such a call
  `UNSET` with attrs['xp.outcome'] = 'no response seen' instead of failed (refused connects and 499 timeouts stay
  failed). Selecting an outside node now lists what was called (`/apm/peer-calls`: caller, request with ids as {id},
  calls, failed with status codes, no response seen, p50/p95, last, an example trace, the caller's logs then), and a
  bare IP whose paths are Azure's is named "Azure Resource Manager". Literal '?' is never in APM SQL (char(63)): the
  executor counts every '?' as a parameter.
* **Every API by name, not only Azure (2026-11-27, agent 1.6.0, V014)**: an eBPF tracer sees an HTTPS call's address
  but not the host name (it travels encrypted). Agent 1.6.0 reads DNS answers on the host and in its containers
  (AF_PACKET, cooked; a kernel BPF filter keeps only UDP from port 53, unfragmented IPv4 or IPv6 without extension
  headers; needs CAP_NET_RAW: unit version 3 in both install scripts and all 4 stacks) and sends the name/IP pairs
  with the heartbeat (`dnsNames`, at most 500 a beat, new or changed at once, still-in-use ones every 10 minutes;
  5,000 remembered). The backend checks them (literal IPs, never resolved; host names of two or more labels, no
  .arpa; times clamped to the last day) and writes `xp_dns_names` (ReplacingMergeTree(last_seen), 30 days, row
  policy) for the tenant and host the agent's token names; a failed write never fails the heartbeat. The map draws an
  IP the callers' hosts looked up as its name: one card per name with the addresses as members ("2 addresses", or
  the one address), an IP that was an AWS endpoint joins AWS APIs, a database reached by IP shows its host name, a
  shared address that answered to two names says "(or other.name)". The calls panel of a name also reads the calls
  made at each of its addresses (`apmDnsAddresses`); calls out on the service page and span peers read
  "name (ip)". Names are looked up 7 days back from the range (a pooled connection outlives its lookup). Not
  covered: DNS over HTTPS or TCP, apps that hard-code an IP, and lookups before the agent started (a name appears
  after the next lookup; Java caches about 30 s). Without names (older agent, nothing seen) the map is unchanged and
  the Azure path recognition still applies. New files under `service/agent/` are swallowed by `.gitignore`
  (`**/agent`): add `DnsNameRecorder.java` and `DnsNameRecorderTest.java` with `git add -f`.
  Live on UAT 2026-11-27 15:22 IST (agent 1.6.0 and the stack updated from the repo's xamops-xampulse.yml, which
  differed from S3 only by the unit version and CAP_SYS_PTRACE/CAP_NET_RAW): 145 pairs in the first minutes;
  xamops-service's IPs became api.upwind.io (3 addresses), integration.upwind.io (8) and public-api.cloudidr.com.
  Names that only restate the address (EC2's ip-10-30-21-26.ap-south-1.compute.internal) are ignored; `isIp` takes
  IPv6 too. Hosts only system processes call (the agent's localhost:13133/8888, ngrok, the runner broker, Upwind's
  oauth) no longer take any of the 8 places before the "N other hosts" fold: they are hidden with their callers by
  default, and took 5 of the 8 on UAT. An IP still unnamed was not looked up since the agent started (a pooled
  connection); it gets its name at the next lookup.

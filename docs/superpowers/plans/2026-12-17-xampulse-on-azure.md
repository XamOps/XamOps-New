# XamPulse on Azure: plan

Date: 2026-12-17. Status: P1a, P1b and P1c are on `main` behind `xampulse.azure.enabled`, which is off in prod and
on in UAT since 2026-12-18. Agent 1.9.0 is published (`releases/1.9.0`, not `latest`) and only Azure VMs install it.
P1d is under way on two UAT test VMs. Based on `main` at `2524e28be`.

## Goal

Azure Linux VMs get the same XamPulse experience EC2 servers have today: hosts, processes, containers, JVM, logs and
live tail, APM and the flow map, alerts and emails, baselines and insights. Then come the Azure versions of the
AWS-only cards. Verify everything on real Azure VMs connected to UAT before prod, as for AWS.

## Why most of XamPulse needs no change

- **Storage is cloud-neutral.** Telemetry is labelled with its tenant and server by nginx, from the agent's own token
  (`IngestAuthorizer` → `X-Xp-Tenant` / `X-Xp-Instance`). ClickHouse, the gateway, rollups, alerts and every query
  already work for any server that holds a valid token.
- **The agent's collection is cloud-neutral.** It covers host metrics, processes, containers, JVM, logs, the Beyla
  tracer and DNS names. It has only three AWS-only parts: enrolment (`internal/xampulse/identity.go`, `enroll.go`), the
  network-card counters (`xpec2receiver/ena*.go`), and the interruption and maintenance notices
  (`xpec2receiver/imds.go`).
- **XamOps already has Azure accounts.** `CloudAccount` has `azureTenantId`, `azureSubscriptionId`, the service
  principal fields and `provider`. `AzureClientProvider` returns a client per subscription. The connection script
  (`scripts/azure/setup-xamops-connection.ps1`) grants **Reader** on the subscription, which is enough to list VMs, read
  tags, read Azure Monitor metrics and read the Activity Log. It is not enough to install anything.

So the work is:
1. how an Azure VM proves who it is (enrolment);
2. how the agent gets onto the VM (install);
3. the places that only accept EC2 IDs;
4. the Setup and host screens;
5. later, the AWS-only cards.

## Decisions to confirm (recommended default first)

| # | Decision | Recommended | Why |
|---|---|---|---|
| D1 | Operating systems | Linux first | The published agent (1.8.1) has Linux builds only |
| D2 | How VMs are chosen | Phase 1: pick VMs in Setup. Phase 2: by tag | Same as AWS instance-ID mode, and no write access needed in the customer's subscription |
| D3 | Host ID for Azure VMs | `az-<vmId>` (lower-case GUID) | Stable across stop/deallocate, short, never collides with `i-…`, and the prefix makes the cloud obvious |
| D4 | Archive to the customer's Blob Storage | Phase 4 | Retention in ClickHouse works the same meanwhile |
| D5 | Clouds | Public Azure only | Government and China clouds sign with other domains and need separate testing |
| D6 | New dependency | `org.bouncycastle:bcpkix-jdk18on` | Azure signs the identity document as PKCS#7, and the JDK has no public API to verify that |
| D7 | Test subscription | **Needed before Phase 1 can be verified**: 2–3 Linux VMs, one of them B-series, connected to UAT XamOps | Real data only |
| D8 | Stopped/deallocated VMs | Same as a stopped EC2 server today; a deleted VM is "gone", like a terminated one | Parity with AWS; changing it is a separate decision for both clouds |

## Phase 1: Azure Linux VMs enrol and send data

### 1.1 Agent (`xamops-agent`)

- **Detect the cloud once at start, and cache the answer.**
  - AWS: IMDSv2 token PUT.
  - Azure: `GET http://169.254.169.254/metadata/instance?api-version=…` with header `Metadata: true`.
  - Never call the other cloud's paths.
  - Always bypass proxies for 169.254.169.254, as Microsoft's docs require.
  - Azure limits its metadata service to 5 requests per second per VM, so read sparingly.
- **Azure identity (display and region hint only).** Read `vmId`, `subscriptionId`, `location`, `name`, `vmSize` and
  `osType` from `/metadata/instance`. This document is unsigned, so the server never trusts it for access.
- **Enrolment.**
  - The challenge answers with a 32-hex nonce for `provider=azure` (`nonceFormat=digits` gives the documented
    10-digit form instead).
  - The agent fetches `/metadata/attested/document?api-version=…&nonce=<nonce>`.
  - Microsoft warns that the metadata service may return a cached document with an earlier nonce. The agent decodes the
    signed JSON (no check needed) and, if the nonce is not the one it asked for, waits and asks again before sending.
  - It sends `{provider: "azure", nonce, attested signature, location hint, hostname, os, arch, agentVersion}`.
  - Token refresh and heartbeat stay as they are, since they use the agent's own token.
- **Notices (`imds.go`).**
  - On Azure, read Scheduled Events (`/metadata/scheduledevents`).
  - `Preempt` (Spot eviction) maps to today's spot notice.
  - `Freeze`, `Reboot`, `Redeploy` and `Terminate` map to the maintenance notice.
  - On Azure, no AWS calls and no error noise.
- **Network-card counters (`ena*.go`).** These stay AWS-only. Confirm they report nothing, and no errors, on Azure NICs
  (`hv_netvsc`, `mlx5`).
- **Tests.**
  - A fake Azure metadata service.
  - Golden collector configs for Azure.
  - Enrolment tests: wrong nonce, unreachable service, and a 429 from Azure.

### 1.2 Installer

- **A separate `install-linux-azure.sh`** (changed in P1c from "a branch in `install-linux.sh`").
  - The AWS installer is embedded byte for byte in four CloudFormation templates, and each account's template hash is
    stored. Any edit to it would flag every AWS stack as out of date, so it stays untouched.
  - The Azure file shares every section with it except the header, the identity and the login-owner check, plus a new
    re-check section. A test fails if a shared section drifts.
  - Identity from Azure's metadata service (`subscriptionId`, `vmId`; no proxy, `Metadata: true`).
  - Desired state is asked with the same parameters as on AWS: `accountId=<subscription>&instanceId=az-<vmId>`.
  - Same release signature check, systemd unit and sandbox.
  - Served at `/agentinstall/xampulse-azure.sh`, only while the flag is on (404 otherwise).
- **How it runs.**
  - Setup generates an Azure Cloud Shell command for the chosen VMs: `az vm run-command invoke … --command-id RunShellScript`.
  - It also offers a one-line `curl` for a single VM.
  - The customer runs it, so XamOps keeps Reader only.
- **Staying in step without SSM.**
  - On AWS, the SSM association re-runs the installer, which handles updates, the tracer on/off and removal.
  - On Azure, the installer copies itself to `/usr/local/lib/xampulse/xampulse-azure-install.sh` and adds a systemd
    timer (2 minutes after boot, then every 30 minutes, up to 5 minutes' jitter). Changed in P1c from "daily", so
    a tracer switch or a removal from the plan lands within the half hour, as SSM's does on AWS.
  - The copy is never downloaded again. It only fetches signed release files and the INSTALL/SKIP answers, so the
    customer reviews one fixed script. A SKIP answer leaves the timer in place, so adding the VM back later works.
  - Removing a VM from the plan then uninstalls the agent there, as on AWS.

### 1.3 Backend (`xamops-service`)

- **Signature check: new class `AzureAttestationVerifier`.**
  - Decode the base64 PKCS#7 and verify the signature with the signer certificate it contains.
  - Build the chain to a root in the JDK trust store. Fetch and cache intermediates if needed, and don't pin them
    (Microsoft's guidance).
  - Require the signer's SAN to be `metadata.azure.com` or `*.metadata.azure.com`.
  - Parse the signed JSON and require:
    - `nonce` equals the issued nonce;
    - `timeStamp.createdOn` is within the last 10 minutes (5 minutes ahead allowed for clock skew) and `expiresOn`
      is in the future. Format `MM/dd/yy HH:mm:ss -0000`, as seen on 2026-12-17;
    - `vmId` and `subscriptionId` are GUIDs.
  - The content checks run before the chain check, so a proof that fails them never makes the server fetch anything.
  - Intermediates are fetched only from `www.microsoft.com` and `caissuers.microsoft.com`. A fetch failure answers
    202 (try again), not 403.
  - Every failure answers 403 with no reason, as today; the reason is logged only.
- **Nonces (`EnrollmentNonceService`).**
  - Azure gets a 32-hex nonce (128 bits), as AWS does. The probe on 2026-12-17 showed the metadata service signs it
    unchanged, although the docs describe a 10-digit nonce. The 10-digit form stays available
    (`nonceFormat=digits`) in case Azure starts enforcing the documented format.
  - Same rules as AWS: single use, 60 seconds, bound to `azure`. An AWS nonce never works for Azure, or the reverse.
  - Per-IP challenge rate limits: not built. The AWS challenge has none either, and `X-Forwarded-For` is
    client-controlled here. Do it for both clouds at the edge.
- **Enrolment (`AgentEnrollmentService.decide`).**
  1. Find Azure accounts whose `azureSubscriptionId` equals the signed `subscriptionId`.
  2. Look up the VM by `vmId` through XamOps's Reader access. Use Azure Resource Graph, which is a new
     `azure-resourcemanager-resourcegraph` dependency, or a cached VM list per subscription. Cache for 5 minutes and cap
     per account.
  3. The lookup gives the authoritative location, name, resource group, tags, size and power state. The location then
     selects the `XpAccountRegion` row.
  4. Check scope against the plan, using the same rules as AWS ID mode.
  5. Answer 202 (pending) while Azure doesn't show a new VM yet, and 403 when the VM is out of scope.
  6. Store the agent as `XpAgent(cloudAccountId, instanceId = "az-<vmId>")` and issue the token unchanged.
- **Desired state.** `/desired-state` accepts `provider=azure`, `subscriptionId` and `vmId`. It gives the same
  INSTALL/SKIP and feature answers, and reveals nothing more, as today.
- **One helper for host IDs: `HostIds`.** Replace the scattered `^i-[0-9a-f]{8,17}$` checks. AWS-only features keep
  accepting only `i-…`.
  - `alert/channel/Notification.isInstanceId` must accept Azure IDs. Without that, Azure alerts lose their host label
    and link.
  - `alert/IncidentHostLifecycleJob` must accept Azure IDs. Without that, incidents for deleted VMs never auto-resolve,
    and "Host down" emails keep coming.
  - Also: `setup/SetupPlanValidator` and `insight/Ec2StateEventProjection` (both patterns).
  - Unchanged: the `i-demo` checks in `query/OverviewService` and `alert/NotificationRouter` (demo data stays EC2-shaped).
  - AWS-only: `platform/RunbookService` (SSM), `controller/XamPulseEc2Controller` (CloudWatch), and
    `query/ObservedConnections`, which names peers from the AWS inventory. Azure peers come in Phase 3.
- **Which accounts XamPulse lists (`XamPulseAccessGuard`).** Today it lists AWS accounts only. Add Azure accounts that
  have a subscription ID, behind the flag `xampulse.azure.enabled` (env `XAMPULSE_AZURE_ENABLED`, default off). Turn it
  on in UAT first. In prod it goes into `backend.env`, which means a new `docker run`.
- **Azure Setup: new controller and service.**
  - List VMs with name, resource group, location, size, power state and OS.
  - Save the plan: `XpAccountConfig`, plus `XpAccountRegion` rows per location in ID mode.
  - Generate the install and uninstall commands.
  - State: `PLANNED`, then `CONNECTED` at the first enrolment. There is no CloudFormation, so no `DEPLOYING`.
  - Disconnect works like `DisconnectService`, without the stack.
  - If XamOps can't read the subscription (an expired service-principal secret), say so in Setup instead of leaving
    agents pending.
- **Lifecycle (D8).**
  - A VM missing from a complete VM listing becomes `gone_at`; its incidents resolve and "Host down" stops.
  - A stopped or deallocated VM behaves as a stopped EC2 server does today.
- **AWS-only cards must hide on Azure hosts, not fail or show 0:**
  - the CloudWatch panel;
  - cost per container (no EC2 price; show "not available for Azure yet", never ₹0);
  - ThrottleRadar's AWS limits;
  - runbooks;
  - archive search;
  - exposure (security groups);
  - "AWS capped the instance" in investigations.
  - Every `"AWS".equalsIgnoreCase(provider)` guard listed by `git grep 'equalsIgnoreCase("AWS")' -- '*xampulse*'` gets a
    test for an Azure account.

### 1.4 Frontend (`frontend-app/src/components/XamPulse`)

- **Account picker.** Shows Azure accounts when the flag is on.
- **Setup: a new "Add Azure VMs" flow.**
  - The VM list with checkboxes.
  - The generated Cloud Shell command, plus a one-VM `curl`.
  - Per-VM status from the existing install report.
  - The uninstall command.
  - A link to the VM in the Azure portal.
  - `setupLogic.ts INSTANCE_RE` becomes provider-aware.
- **Hosts.**
  - Show the VM name plus an "Azure VM" label.
  - Link to the portal instead of the EC2 console.
  - Hide `AwsPanel` for `az-` hosts (it already checks `startsWith('i-')`; make that explicit).
- **Quality.** Light and dark mode, empty and error states, and unit tests for every new screen.

### 1.5 Verification (before any prod change)

- **Unit tests for the verifier.** Use fixtures signed by a throwaway test CA, made in the test itself. **The repo is
  public:** never commit a real subscription ID, `vmId` or captured attested document.
- **Negative cases:**
  - wrong SAN;
  - self-signed signer;
  - expired or old document;
  - wrong nonce and reused nonce;
  - edited content;
  - subscription not connected;
  - VM not in the plan;
  - VM in another customer's subscription;
  - Reader access revoked.
- **ClickHouse round trip.** A `ClickHouseRoundTripIT` case for an `az-` host, also run under the IST time zone.
- **On real VMs in UAT.**
  1. Install with the generated command.
  2. Check data on every tab.
  3. Fire an alert and check the email carries the VM name.
  4. Deallocate a VM: behaviour per D8.
  5. Delete a VM: its incident auto-resolves and emails stop.
  6. Remove a VM from the plan: the agent uninstalls.
  7. Take screenshots in light and dark mode.
- **Release.** Agent 1.9.0 goes through the usual release flow: built here, and the user publishes it. Its rollout
  follows the staged rollout settings.
- `/code-review high` on the enrolment and verifier changes before merge.

## Phase 2: install by tag, and Scale Sets

- **"Deploy to Azure" template (Bicep/ARM)**, kept in the public template bucket and versioned like the AWS ones. It
  creates:
  - a user-assigned managed identity;
  - an Azure Policy definition and assignment, "deploy if not exists", that adds the Custom Script extension to Linux
    VMs tagged `xampulse=on`;
  - a remediation task for existing VMs.
- **Tag mode on the backend.** Read VM tags with Reader, the same rules as AWS tag mode. Removing the tag makes the
  reconcile script get SKIP, which uninstalls the agent.
- **Scale Sets.** The signed identity works on Scale Set instances. Instances of a Uniform scale set aren't returned by
  the plain VM listing, so look them up through the Scale Set VM API. Flexible scale sets list as VMs.

## Phase 3: the Azure versions of the AWS-only cards

| AWS card today | Azure version (Reader is enough) |
|---|---|
| Server facts (vCPU, memory) | VM size from the resource SKUs API |
| Cost per container (EC2 price) | Azure Retail Prices API (public, pay-as-you-go), per region, size and OS |
| CloudWatch panel | Azure Monitor panel: CPU, available memory, disk and network, and B-series CPU credits |
| ThrottleRadar: CPU credits, EBS and network allowances | CPU credits remaining (B-series); "Data/OS disk IOPS and bandwidth consumed %"; "VM cached/uncached IOPS and bandwidth consumed %". Azure exposes no network-allowance counters |
| EC2 start/stop on the timeline | Activity Log: start, stop, deallocate, resize, redeploy |
| Exposure (security groups) | Network security group rules (the platform already reads Azure networking) |
| Flow map names peers from the AWS inventory (`ObservedConnections`) | Map peer IPs to Azure VMs and NICs |
| "AWS capped the instance" | "Azure capped the VM", from the signals above |

## Phase 4: archive to Azure Blob Storage

- **The customer's storage account and container**, created by the Deploy-to-Azure template:
  - lifecycle Cool → Cold → Archive, and expiry;
  - optionally the customer's own key;
  - "Storage Blob Data Contributor" for XamOps, on that container only.
- **Backend.** A Blob backend for `ArchiveWriterJob`, and archive search reading it back. The access check is the Azure
  twin of `AwsArchiveAccessVerifier`.

## Not planned

- **AWS-only, no Azure equivalent:** the network-card allowance counters and EBS-specific details.
- **Not now:**
  - SSM-style runbooks (Azure Run Command could do it later, off by default like on AWS);
  - Windows, until a Windows agent is published;
  - Government and China clouds;
  - AKS.

## Risks

- **Enrolment is the security gate.** A mistake lets one server send data as another customer's server. Mitigations:
  the negative tests above, a review, and the flag off until UAT has passed.
- **Azure's read limits.** XamOps reads Azure with one service principal per subscription, and Azure throttles reads.
  Cache VM lookups, and treat throttling as pending, never as refused.
- **Proxies and hardened images.** Some VMs route all HTTP through a proxy or block the metadata address. The installer
  and agent must bypass the proxy for 169.254.169.254 and give a clear install report when they can't reach it.
- **Prod ClickHouse box size.** A t3.medium. More monitored hosts, from any cloud, means watching its CPU and disk.

## Order of work

Each step ends with a check on UAT and your OK before the next.

1. **P1a backend:** verifier, nonces, enrolment, `HostIds`, and the hide-on-Azure guards, behind the flag, with tests.
   - Status 2026-12-17: on `main` (`7753bfb31`), flag off. Includes `AzureAttestationVerifier`,
     `AzureIssuerCertificates`, `AzureVmDirectory` (an ARM VM list, not Resource Graph, so no new dependency), the Azure
     branch of `AgentEnrollmentService`, the Azure challenge, `HostIds`, `XpClouds`, and `xp_agent.instance_id`
     widened to 64. The stack watcher and archive job skip Azure accounts.
   - After `/code-review high`:
     - Azure enrolment no longer runs inside one transaction. The proof is checked before the first query, and only
       the writes are in a transaction, so a certificate fetch never holds a database connection.
     - The VM list is read on a background thread, at most once a minute per account, with that account's own service
       principal. The platform's Azure client is keyed by subscription, so two connections of one subscription would
       share a credential.
     - A VM is "missing" (403) once a complete list, read at least a minute after the VM was first asked about, still
       lacks it. It then stays missing for ten minutes without further reads.
     - Certificate fetches: only `/pkiops/certs/*.crt` on Microsoft's two hosts, and at most 20 per 10 minutes per
       server.
     - A 10-digit nonce never overwrites one that is still outstanding.
     - The stack watcher and archive job skip only Azure accounts, so a broken AWS row still fails visibly.
   - Moved to P1c:
     - `IncidentHostLifecycleJob` (Azure gone-detection needs the VM list);
     - the `XamPulseAccessGuard` listing;
     - desired state;
     - the EC2-only id checks in `SetupPlanValidator`, `DesiredStateService`, `ReleaseRolloutService` and
       `XamPulseSetupService`. Until then no plan can name an `az-` host, so Azure enrolment can only answer 403 even
       with the flag on. `insight/Ec2StateEventProjection` stays EC2-only; its Azure twin is Phase 3's Activity Log.
2. **P1b agent:** cloud detection, Azure enrolment, Scheduled Events, then release 1.9.0.
   - Status 2026-12-17: code and tests done, not released.
     - Cloud detection reads the chassis asset tag Microsoft documents for Azure VMs
       (`7783-7084-3265-9085-8269-3286-77`): a local file, so an EC2 server does exactly what it did before, and an
       Azure VM never calls AWS's metadata paths.
     - Azure enrolment: `provider=azure` challenge, attested document for the nonce, and the nonce inside is compared
       (asked again twice, 2 s apart, if the metadata service hands back a cached one). No proxy and `Metadata: true`
       on every call.
     - On Azure the collector config uses the `azure` resource detector instead of `ec2`. The `xampulse_ec2` receiver
       reads Azure Scheduled Events (`azure_events: true`, `imds: false`) and reports them as the same gauges.
       Preempt is a Spot interruption, action `evict`; Freeze, Reboot, Redeploy and Terminate are maintenance. Only
       events naming this VM count. The first request, which turns the feature on and can take two minutes, runs in
       the background.
     - Network-card counters stay EC2-only: they are read only for the `ena` driver, so Azure NICs (`hv_netvsc`,
       `mlx5`) report nothing.
   - The release is the user's call. Publishing 1.9.0 and its canary also reach the prod EC2 servers (the canary is by
     AWS account), so it waits for an OK, as 1.8.2 does.
   - For P1c: ThrottleRadar and the alert wording say "AWS will … this Spot instance" and "EC2 issued …". Azure hosts
     need their own wording ("Azure will evict this Spot VM").
3. **P1c installer and screens:** installer branch, reconcile timer, desired state, Setup "Add Azure VMs", host screens.
   - Status 2026-12-18: backend, installer and screens on `main`, flag off.
     - The installer is a separate file (see 1.2), with a 30-minute re-check.
     - Desired state answers `UNKNOWN` (the installer changes nothing) for an `az-` host while the flag is off or no
       Azure release is named, never `SKIP`, so turning the flag off never uninstalls anything.
     - The Azure release is its own setting, `xampulse.release.azure-version` (`XAMPULSE_RELEASE_AZURE_VERSION`). With
       it empty, Azure VMs get the stable release only if it is 1.9.0 or later. The auto-halt compares EC2 servers
       only, and the heartbeat never offers an Azure VM the AWS upgrade.
     - Azure setup: `GET /accounts/{id}/azure/setup` and `PUT /azure/plan`. The plan takes VM ids, keeps one
       `INSTANCES` row per location, refuses non-Linux VMs and ids Azure did not list, and answers 409 until the first
       VM list has been read. The commands are a Cloud Shell loop over `az vm run-command invoke`, a one-VM `curl`, and an
       uninstall. Names outside Azure's resource-group and VM-name rules are left out of the command, not quoted.
     - The account state comes from the agents (no stack): PLANNED, VERIFYING, then CONNECTED or DEGRADED.
     - A deleted VM's incidents close after three complete lists that lack it.
     - Spot and maintenance wording on Azure hosts says Azure and Scheduled Events, never EC2.
     - Read errors from Azure are shown as SIGN_IN, ACCESS, THROTTLED or UNAVAILABLE with XamOps' own text, never
       Azure's message.
     - Not yet checked against real Azure: the power-state read (`statusOnly` list). P1d checks it.
   - After `/code-review high`:
     - Throttle Radar answers for Azure VMs (`/hosts/{id}/limits`), from the agent's data only; the AWS view and
       CloudWatch routes stay EC2-only.
     - Agents lists planned and enrolled Azure VMs even while the VM list is missing, so a collection change never 404s.
     - A plan that only keeps or drops planned VMs needs no VM list, so it can be trimmed while Azure cannot be read.
     - The Cloud Shell command can be absent; Setup then says so, and it names the planned VMs the command leaves out.
     - A deleted VM's miss counts once per read of the list (the list is kept while reads fail), so three misses are
       three reads.
     - A pre-release of 1.9.0 (`1.9.0-rc1`) is not 1.9.0 or later.
     - Screens: Setup has an Azure branch (no Storage or Trust), Hosts and Host 360 label Azure VMs, link the portal and
       have no AWS section, and the Overview timeline and plain-English search take `az-` hosts.
4. **P1d verification:** real VMs on UAT, screenshots, then the flag on in prod.
   - 2026-12-18, setup: UAT has `XAMPULSE_AZURE_ENABLED=true` and `XAMPULSE_RELEASE_AZURE_VERSION=1.9.0`. Two Ubuntu
     22.04 test VMs are in the plan. The VM list, plan and Cloud Shell command worked as built.
   - Found on the first install: every real proof was refused (`signature does not verify or is not PKCS#7`). Azure's
     PKCS#7 has no signed attributes and puts `sha256WithRSAEncryption` in the digest algorithm fields, and
     BouncyCastle cannot make a digest from that. The verifier now checks such a signature itself, as RSA with SHA-2
     over the content (RFC 5652, 5.4). Signatures with signed attributes keep BouncyCastle's check. `AzureTestPki`
     builds Azure's exact layout. `AzureAttestationRealDocumentTest` passes on a real capture (kept out of the
     repository). The refusal is a 403, so the agent turned itself off. The re-check clears the marker on INSTALL.
   - Also found: the installer started the re-check timer with `OnBootSec=2min`, which fires at once on a VM that has
     been up longer than that. A second run then raced the first on `/opt/xampulse/*.new` and both failed. The
     installer now takes a lock (`flock` on `/run/xampulse-install.lock`; a second run waits up to 15 minutes). The
     timer's first run is 30 minutes after it starts (`OnActiveSec`), and the timer version is 2, so VMs rewrite it.
   - With both fixed (`1550c9803`), the two VMs enrolled and reported on 1.9.0.
   - Found: no Docker source. Only the EC2 wizard saves a Docker row, the Azure plan saves SYSTEM only, and Sources
     could not add one, so container figures and container logs never ran. Sources now offers DOCKER whenever an
     account has none, and shows SYSTEM on when nothing is saved, as the agent collects it (`dd8e25acb`).
   - Found: Docker installed after the agent. The agent reaches Docker only through the `docker` group, which the
     install adds only when the group already exists, and a run that finds the agent up to date stops before that.
     The Azure installer now adds groups that appeared since, after the lock, and try-restarts a running agent
     (`fb7b6ef76`). Containers then showed the test container. **EC2 keeps this gap**: its installer is embedded in
     the CloudFormation templates, so the fix there is a separate change.
   - Found: Azure VMs were named by their host id everywhere (Hosts showed `az-<vmId>` twice) and alert emails would
     not have named the VM, because names, sizes, states and tags came only from the EC2 inventory. `AzureHostFacts`
     reads them from the cached VM list. Host rows (Hosts, host page, Overview, Infrastructure, the name lookups of
     Logs and Containers) and `HostNames` (alerts) use it, Hosts marks `deallocated` like EC2's `stopped`, and the
     infrastructure map says "Azure reports the VM ..." for one that is not running. Containers names the host
     (both clouds).
   - Found: the infrastructure map called an Azure VM an EC2 instance. Every host stays an `EC2_INSTANCE` inside the
     map (that type keys its containers, processes and connections), but the screen now says "Azure VM", the host
     coverage row is "Azure VMs" (or "Servers (EC2 instances and Azure VMs)"), the detail says "State (Azure)", and
     the Systems Manager "Enable deep monitoring" is never offered for an Azure VM.
5. **Phases 2, 3 and 4**, in that order unless you choose otherwise.

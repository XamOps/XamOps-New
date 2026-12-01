# XamPulse on UAT

ClickHouse and the OpenTelemetry gateway run on their own box, **XamOps-UAT-OpenObserve** (`i-0f77513080c54a83f`,
10.30.21.229, t3.medium), listening on its private IP only. The app host (**XamOps-UAT-Application**, 10.30.21.26) runs
nothing extra: its nginx and backend point at the box. Agents reach UAT the way users do, so no tunnel is needed:

```
agent ──https──▶ ALB ──▶ nginx (api-gateway, app host)
                          ├─ /api/v1/agent/…     ─▶ xamops-service   desired state, enrolment, heartbeats
                          └─ /xampulse-ingest/…  ─▶ auth_request to xamops-service (token → tenant headers)
                                                  ─▶ 10.30.21.229:4318 gateway ─▶ ClickHouse (same box)
xamops-service ─▶ 10.30.21.229:8123 ClickHouse (reader for pages, writer for migrations)
```

The app host has no memory to spare (m7i.large, already swapping), which is why XamPulse lives on the other box.
There ClickHouse is capped at 2.5 GiB (it refuses work at 2 GiB instead of being killed) and the gateway at 384 MiB.

## Set up (once)

1. **Security group** of the XamPulse box (`sg-007d2f727f539b92d`): allow TCP 8123 and TCP 4318 from the app host's
   security group (`sg-02ec9af68d884deee`) and nothing else. The gateway trusts the tenant headers nginx stamps
   after checking the agent's token, so it must not be reachable from anywhere else.
2. **XamPulse box**, as root, from a copy of this repo's `deploy/xampulse` folder:
   ```bash
   sudo bash deploy/xampulse/uat/setup-clickhouse-host.sh
   ```
   It keeps two generated ClickHouse passwords in `/etc/xamops-xampulse/clickhouse.env`, starts `xampulse-clickhouse` and
   `xampulse-otel-gateway`, creates the ClickHouse reader, and prints **one line** to paste on the app host.
3. **App host**, as root: paste that line (it writes `/etc/xamops-xampulse/clickhouse.env`), then from a copy of the folder:
   ```bash
   sudo bash deploy/xampulse/uat/setup-app-host.sh
   ```
   It checks the box is reachable, writes `/etc/xamops-xampulse/backend.env` (with a generated nginx-to-backend secret and
   agent token key pair, kept on re-runs) and adds the ingest routes to the nginx config mounted into `api-gateway`
   (backed up first; restored if `nginx -t` fails). At the end the ingest route answers 500: nginx is ready, the
   backend is not yet.
4. **Backend.** Re-run the UAT deploy of xamops-service. It passes `/etc/xamops-xampulse/backend.env` to `docker run`, turns
   XamPulse on and creates the ClickHouse tables. The ingest route then answers 401 without a token.
5. **Account.** In UAT, XamPulse → Setup: connect the AWS account (UAT has its own database, so this is a fresh
   connection with its own external id) and open the CloudFormation link it shows. It creates UAT's own stack,
   `XamOpsXamPulse-uat-<account>`, next to any other environment's stack; its association installs the agent on the
   servers you chose.

History collected by a local backend stays local (UAT's tenant id for the account is different).

## UAT's own stacks (next to another environment's)

UAT names its stacks `XamOpsXamPulse-uat-<account>` (and `XamOpsXamPulseRegion-uat-<account>-<region>`) and uses the
`-uat` templates, whose `ResourceSuffix` (`-uat`) is on every named resource: the archive role, the KMS alias, the
install documents and the associations. So an AWS account connected to UAT can keep a stack from prod or a local backend
beside UAT's. The `-uat` templates must be in the template bucket at their current version:
`xamops-xampulse-uat.yml` and `xamops-xampulse-region-uat.yml` (from `cloudformation/`).

One server runs one agent and reports to one environment, so point the two environments at **different servers**. A
server both stacks target is switched to whichever installer ran last, and the other one removes it from its list.

Settings and secrets live in `/etc/xamops-xampulse` on both hosts, never in `/opt/xampulse`: that is the agent's own
install folder, and its installer deletes it on a host it is told not to watch.

## Day to day

- On the box: `docker logs xampulse-clickhouse`, `docker logs xampulse-otel-gateway`; a query by hand:
  `docker exec -it xampulse-clickhouse clickhouse-client --user xp_writer --password "$(grep WRITER /etc/xamops-xampulse/clickhouse.env | cut -d= -f2)"`.
- Re-running either script is safe: secrets and data are kept (the data is in the `xampulse-clickhouse-data` volume).
- To turn XamPulse off: remove `/etc/xamops-xampulse/backend.env` on the app host and redeploy xamops-service.

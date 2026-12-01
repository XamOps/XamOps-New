# XamPulse on UAT

ClickHouse and the OpenTelemetry gateway run as containers on the UAT app host, next to the app, on `xamops-network`.
Agents reach UAT the way users do (`https://uat.xamops.com` → ALB → the `api-gateway` nginx), so no tunnel is needed:

```
agent ──https──▶ ALB ──▶ nginx (api-gateway)
                          ├─ /api/v1/agent/…     ─▶ xamops-service   desired state, enrolment, heartbeats
                          └─ /xampulse-ingest/…  ─▶ auth_request to xamops-service (token → tenant headers)
                                                  ─▶ xampulse-otel-gateway:4318 ─▶ xampulse-clickhouse
xamops-service ─▶ xampulse-clickhouse:8123 (reader for pages, writer for migrations)
```

The host is small (m7i.large, 8 GiB shared with the app), so ClickHouse is capped at 2 GiB / 1 CPU (it refuses
queries at 1.5 GiB instead of being killed) and the gateway at 384 MiB. Watch the host in XamPulse itself; resize the
host if it starts swapping.

## Set up (once)

1. **Host.** Copy this repo's `deploy/xampulse` folder to the UAT host and run, as root:
   ```bash
   sudo bash deploy/xampulse/uat/setup-uat-host.sh
   ```
   It writes `/opt/xampulse` (generated passwords, the nginx-to-backend secret and the agent token key pair; kept on
   re-runs), starts `xampulse-clickhouse` and `xampulse-otel-gateway`, creates the ClickHouse reader, and adds the
   ingest routes to the nginx config mounted into `api-gateway` (backed up first; restored if `nginx -t` fails).
   At the end the ingest route answers 500: nginx is ready, the backend is not yet.
2. **Backend.** Deploy xamops-service (re-run the UAT deploy job). It passes `/opt/xampulse/backend.env` to
   `docker run`, turns XamPulse on and creates the ClickHouse tables. The ingest route then answers 401 without a token.
3. **Account.** In UAT, XamPulse → Setup: connect the AWS account. UAT has its own database, so this is a fresh
   connection with its own external id. Apply the parameters it shows to the existing stack
   (`XamOpsXamPulse-<account>`: Update, keep the template, change the parameters), then apply the association. The
   agent picks up UAT's desired-state URL, enrols with UAT and starts sending data there.

History collected by a local backend stays local (UAT's tenant id for the account is different).

## Day to day

- Logs: `docker logs xampulse-clickhouse`, `docker logs xampulse-otel-gateway`.
- A query by hand: `docker exec -it xampulse-clickhouse clickhouse-client --user xp_writer --password "$(grep WRITER /opt/xampulse/secrets.env | cut -d= -f2)"`.
- Re-running the script recreates both containers with the same data and secrets (the data is in the
  `xampulse-clickhouse-data` volume).
- To turn XamPulse off: remove `/opt/xampulse/backend.env` and redeploy xamops-service.

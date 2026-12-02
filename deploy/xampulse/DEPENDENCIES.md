# XamPulse dev-stack dependencies

Only Apache-2.0 / MIT / ISC / MPL-2.0 components. Exact pins, verified by pulling the tags on 2026-11-02.

| Component | Pin | Licence | Used for |
|---|---|---|---|
| ClickHouse server | `clickhouse/clickhouse-server:25.8.33.6` | Apache-2.0 | hot store for logs, metrics, events |
| OpenTelemetry Collector (contrib) | `otel/opentelemetry-collector-contrib:0.131.0` | Apache-2.0 | OTLP/HTTP gateway, ClickHouse exporter |
| Python standard library only | 3.9+ | PSF | demo seeder (`demo/xp_demo_seed.py`) and its tests |

## Shipped to customer servers (release folder `xampulse/releases/latest/`)

| Component | Pin | Licence | Used for |
|---|---|---|---|
| Grafana Beyla | `v3.28.0` (2026-07-13), Grafana's release archives unchanged, renamed `xampulse-beyla_linux_{amd64,arm64}.tar.gz` | Apache-2.0 | application tracing (eBPF) on covered Linux servers, installed by the install document |

The Beyla archives' SHA-256 in `SHA256SUMS` equals the digests GitHub publishes for the release
(amd64 `ea4c1dac9fe8fd2261f021efe37adbed41307bfb5da0e48f5ee80d6d9b6e620e`,
arm64 `227cd13304c264c5c00df720df6afc70b396ee3471df8e1140b8903cc87787e9`). The installer keeps the archive's `LICENSE` and
`NOTICE` next to the binary (`/opt/xampulse/xampulse-beyla.LICENSE`, `.NOTICE`).

The frontend pins (`uplot`, `@tanstack/react-virtual`) belong to slice C and are recorded by that slice.

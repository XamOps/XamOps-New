"""Synthetic fleet for testing xp-fleet-scan.sh: writes JSONEachRow files for the landing tables and direct tables.

Six real-shaped hosts on two tenants plus one demo host that must never show up. Timestamps every 5 minutes for 72 h.
"""
import json
import math
import os
import sys
from datetime import datetime, timedelta, timezone

OUT = sys.argv[1]
now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
STEP = timedelta(minutes=5)
TS = [now - timedelta(hours=71, minutes=55) + k * STEP for k in range(864)]
CG_CTR = "0::/system.slice/docker-" + "ab" * 32 + ".scope"
CG_CTR2 = "0::/system.slice/docker-" + "cd" * 32 + ".scope"


def t9(ts):
    return ts.strftime("%Y-%m-%d %H:%M:%S.000000000")


gauge, summ, logs, spans, events = [], [], [], [], []


def res(tenant, inst, **extra):
    r = {"xp.tenant_id": str(tenant), "xp.instance_id": inst, "cloud.region": "ap-south-1"}
    r.update(extra)
    return r


def g(tenant, inst, metric, value, ts, attrs=None, resx=None):
    gauge.append({"ResourceAttributes": res(tenant, inst, **(resx or {})), "MetricName": metric,
                  "Attributes": attrs or {}, "TimeUnix": t9(ts), "StartTimeUnix": t9(ts), "Value": value})


def s(tenant, inst, metric, value, ts, attrs=None, resx=None, mono=True):
    summ.append({"ResourceAttributes": res(tenant, inst, **(resx or {})), "MetricName": metric,
                 "Attributes": attrs or {}, "TimeUnix": t9(ts), "StartTimeUnix": t9(ts), "Value": value,
                 "AggregationTemporality": 2, "IsMonotonic": mono})


def host_base(tenant, inst, busy_fn, cores=4, mem_gib=16, every=1):
    for k, ts in enumerate(TS):
        if k % every:
            continue
        b = busy_fn(ts)
        g(tenant, inst, "system.cpu.utilization", 1 - b, ts, {"state": "idle"})
        g(tenant, inst, "system.cpu.utilization", b * 0.8, ts, {"state": "user"})
        g(tenant, inst, "system.cpu.utilization", b * 0.2, ts, {"state": "system"})
        if k % 12 == 0:
            for c in range(cores):
                g(tenant, inst, "xp.cpu.core.utilization", b, ts, {"cpu": "cpu%d" % c})
            total = mem_gib * 1073741824
            g(tenant, inst, "xp.memory.usage", total * 0.4, ts, {"kind": "apps"})
            g(tenant, inst, "xp.memory.usage", total * 0.35, ts, {"kind": "file_cache"})
            g(tenant, inst, "xp.memory.usage", total * 0.25, ts, {"kind": "free"})
            g(tenant, inst, "xp.pressure.stall_time", 0, ts, {"resource": "cpu", "level": "some"})
            s(tenant, inst, "system.filesystem.usage", 40 * 1073741824, ts,
              {"device": "/dev/nvme0n1p1", "mountpoint": "/", "type": "xfs", "state": "used", "mode": "rw"}, mono=False)
            s(tenant, inst, "system.filesystem.usage", 60 * 1073741824, ts,
              {"device": "/dev/nvme0n1p1", "mountpoint": "/", "type": "xfs", "state": "free", "mode": "rw"}, mono=False)
            s(tenant, inst, "system.filesystem.usage", 1 * 1073741824, ts,
              {"device": "tmpfs", "mountpoint": "/run", "type": "tmpfs", "state": "used", "mode": "rw"}, mono=False)


def proc(tenant, inst, name, cpu_fn, mem, pid, cgroup="", owner="root"):
    for k, ts in enumerate(TS):
        c = cpu_fn(ts)
        r = {"process.executable.name": name, "process.pid": str(pid), "process.owner": owner,
             "process.cgroup": cgroup, "process.command_line": "SECRET --password=hunter2"}
        if c >= 0.005:
            g(tenant, inst, "process.cpu.utilization", c * 0.7, ts, {"state": "user"}, r)
            g(tenant, inst, "process.cpu.utilization", c * 0.3, ts, {"state": "system"}, r)
        g(tenant, inst, "process.memory.utilization", mem, ts, {}, r)


def every_hour(fn):
    for k, ts in enumerate(TS):
        if k % 12 == 0:
            fn(ts)


def listen(tenant, inst, items):
    def f(ts):
        for proto, port, bind, process in items:
            g(tenant, inst, "xp.net.listening", 1, ts,
              {"protocol": proto, "port": str(port), "bind": bind, "address": "10.0.0.5", "process": process})
    every_hour(f)


def conn(tenant, inst, items):
    def f(ts):
        for direction, process, peer, port, n, peer_proc in items:
            g(tenant, inst, "xp.net.connections", n, ts,
              {"direction": direction, "process": process, "peer": peer, "port": str(port), "peer_process": peer_proc})
    every_hour(f)


def memown(tenant, inst, items):
    def f(ts):
        for owner, otype, mib in items:
            g(tenant, inst, "xp.memory.owner.usage", mib * 1048576, ts,
              {"owner": owner, "owner.type": otype, "state": "resident"})
    every_hour(f)


def jvm(tenant, inst, name, main, ctr=""):
    def f(ts):
        g(tenant, inst, "xp.jvm.info", 1, ts, dict({"jvm": name, "main": main, "version": "21.0.5", "vm": "OpenJDK",
                                                    "pid": "4242"}, **({"container.name": ctr} if ctr else {})))
        g(tenant, inst, "xp.jvm.heap.utilization", 0.4, ts, {"jvm": name})
    every_hour(f)


def container(tenant, inst, cid, name, image, cores, mem_mib, restarts_at=None):
    r = {"container.id": cid, "container.name": name, "container.image.name": image}
    total = 0.0
    for k, ts in enumerate(TS):
        if k % 2:
            continue
        total += cores * 600 * 1e9
        s(tenant, inst, "container.cpu.usage.total", total, ts, {}, r)
        g(tenant, inst, "container.memory.usage.total", mem_mib * 1048576, ts, {}, r)
        g(tenant, inst, "container.cpu.utilization", 0.099, ts, {}, r)
        s(tenant, inst, "container.restarts", 0 if restarts_at is None or ts < restarts_at else 2, ts, {}, r)


def log(tenant, inst, service, source, n_per_hour, errors=0, container_id="", k8s=""):
    for k, ts in enumerate(TS):
        if k % 12:
            continue
        for e in range(n_per_hour):
            logs.append({"Timestamp": t9(ts + timedelta(seconds=e)), "SeverityText": "ERROR" if e < errors else "INFO",
                         "SeverityNumber": 17 if e < errors else 9, "ServiceName": service, "Body": "line %d" % e,
                         "ResourceAttributes": res(tenant, inst, **{"xp.source": source, "container.id": container_id,
                                                                     "k8s.namespace.name": k8s})})


def span(tenant, inst, service, n, db="", msg="", lang="java", sdk="opentelemetry"):
    for k in range(n):
        ts = now - timedelta(minutes=k * 7)
        spans.append({"tenant_id": tenant, "ts": ts.strftime("%Y-%m-%d %H:%M:%S.000000"), "trace_id": "t%d" % k,
                      "span_id": "s%d" % k, "service": service, "name": "GET /x", "kind": "SERVER", "entry": 1,
                      "duration_ns": 1000000, "status": "OK", "instance_id": inst, "db_system": db,
                      "messaging_system": msg, "resource": {"telemetry.sdk.language": lang, "telemetry.sdk.name": sdk}})


flat = lambda v: (lambda ts: v)
night = lambda ts: 0.75 if 2 <= ts.hour < 5 else 0.05

# t501 i-0aaa01: nginx in front of a Java API in Docker, Redis beside it, a Datadog agent too.
host_base(501, "i-0aaa01", flat(0.30))
proc(501, "i-0aaa01", "nginx", flat(0.03), 0.8, 900, "0::/system.slice/nginx.service", "www-data")
proc(501, "i-0aaa01", "java", flat(0.22), 18.0, 1200, CG_CTR)
proc(501, "i-0aaa01", "dockerd", flat(0.01), 1.5, 700, "0::/system.slice/docker.service")
proc(501, "i-0aaa01", "datadog-agent", flat(0.01), 1.2, 800, "0::/system.slice/datadog-agent.service", "dd-agent")
proc(501, "i-0aaa01", "redis-server", flat(0.004), 2.0, 1300, CG_CTR2, "999")
listen(501, "i-0aaa01", [("tcp", 80, "all", "nginx"), ("tcp", 443, "all", "nginx"), ("tcp", 8080, "all", "docker-proxy"),
                         ("tcp", 22, "all", "sshd"), ("tcp", 6379, "loopback", "redis-server"),
                         ("tcp", 13133, "loopback", "xampulse-otelcol")])
conn(501, "i-0aaa01", [("out", "java", "10.0.1.20", 5432, 18, ""), ("out", "java", "public", 443, 4, ""),
                       ("in", "nginx", "public", 443, 40, ""), ("out", "nginx", "local", 8080, 12, "java")])
memown(501, "i-0aaa01", [("api", "container", 2900), ("redis", "container", 300), ("nginx", "process", 120)])
jvm(501, "i-0aaa01", "api", "app.jar", "api")
container(501, "i-0aaa01", "ab" * 32, "api", "123456789012.dkr.ecr.ap-south-1.amazonaws.com/acme/api:1.2.3", 0.9, 2900,
          restarts_at=now - timedelta(hours=10))
container(501, "i-0aaa01", "cd" * 32, "redis", "redis:7-alpine", 0.02, 300)
log(501, "i-0aaa01", "nginx", "file", 30, errors=1)
log(501, "i-0aaa01", "api", "docker", 50, errors=3, container_id="ab" * 32)
span(501, "i-0aaa01", "api", 200, db="postgresql")

# t501 i-0aaa02: PostgreSQL on a big data volume.
host_base(501, "i-0aaa02", flat(0.20), cores=8, mem_gib=64)
proc(501, "i-0aaa02", "postgres", flat(0.18), 30.0, 2000, "0::/system.slice/system-postgresql.slice/postgresql@16-main.service",
     "postgres")
listen(501, "i-0aaa02", [("tcp", 5432, "all", "postgres"), ("tcp", 22, "all", "sshd")])
conn(501, "i-0aaa02", [("in", "postgres", "10.0.1.10", 5432, 18, "")])
every_hour(lambda ts: [s(501, "i-0aaa02", "system.filesystem.usage", v * 1073741824, ts,
                         {"device": "/dev/nvme1n1", "mountpoint": "/data", "type": "ext4", "state": st, "mode": "rw"},
                         mono=False) for st, v in (("used", 410), ("free", 90))])
log(501, "i-0aaa02", "postgresql@16-main", "journald", 20)

# t501 i-0aaa03: night encodes, a Python worker and a custom binary on :7000.
host_base(501, "i-0aaa03", night, cores=16, mem_gib=32)
proc(501, "i-0aaa03", "ffmpeg", lambda ts: 0.7 if 2 <= ts.hour < 5 else 0.0, 6.0, 3000, "0::/system.slice/encoder.service")
proc(501, "i-0aaa03", "python3.11", flat(0.02), 3.0, 3100, "0::/system.slice/jobs.service")
proc(501, "i-0aaa03", "acme-worker", flat(0.015), 2.0, 3200, "0::/system.slice/acme-worker.service")
listen(501, "i-0aaa03", [("tcp", 7000, "all", "acme-worker"), ("tcp", 22, "all", "sshd")])
log(501, "i-0aaa03", "encoder", "journald", 10, errors=2)

# t501 i-demo-01: demo rows; must never appear.
host_base(501, "i-demo-01", flat(0.5))
proc(501, "i-demo-01", "mongod", flat(0.3), 10, 4000)

# t502 i-0bbb01: Kafka and ZooKeeper at T0 (no process data).
host_base(502, "i-0bbb01", flat(0.15), every=2)
jvm(502, "i-0bbb01", "kafka", "kafka.Kafka")
jvm(502, "i-0bbb01", "zookeeper", "org.apache.zookeeper.server.quorum.QuorumPeerMain")
listen(502, "i-0bbb01", [("tcp", 9092, "all", ""), ("tcp", 2181, "all", ""), ("tcp", 22, "all", "")])

# t502 i-0bbb02: a bastion.
host_base(502, "i-0bbb02", flat(0.01), cores=2, mem_gib=1)
listen(502, "i-0bbb02", [("tcp", 22, "all", "sshd"), ("tcp", 13133, "loopback", "xampulse-otelcol")])
memown(502, "i-0bbb02", [("amazon-ssm-agent", "process", 40), ("sshd", "process", 8)])

events.append({"tenant_id": 501, "ts": (now - timedelta(days=2)).strftime("%Y-%m-%d %H:%M:%S.000"), "kind": "ALERT",
               "resource": "i-0aaa01", "title": "CPU usage above 90% for 5 min", "detail": ""})
events.append({"tenant_id": 501, "ts": (now - timedelta(days=1)).strftime("%Y-%m-%d %H:%M:%S.000"), "kind": "ALERT",
               "resource": "i-0aaa01", "title": "CPU usage above 85% for 5 min", "detail": ""})
events.append({"tenant_id": 501, "ts": (now - timedelta(days=1)).strftime("%Y-%m-%d %H:%M:%S.000"), "kind": "ANOMALY",
               "resource": "i-demo-01", "title": "demo", "detail": ""})

for name, rows in (("gauge", gauge), ("sum", summ), ("logs", logs), ("spans", spans), ("events", events)):
    with open(os.path.join(OUT, name + ".jsonl"), "w") as f:
        for r in rows:
            f.write(json.dumps(r) + "\n")
    print(name, len(rows))

# The agents file, as the Postgres read would give it (11 columns).
seen = (now - timedelta(minutes=1)).strftime("%Y-%m-%dT%H:%MZ")
old = (now - timedelta(days=10)).strftime("%Y-%m-%dT%H:%MZ")
agents = [
    (501, 7, "i-0aaa01", "ap-south-1", "ACTIVE", "1.6.2", "0.130.0", "linux", "T2", seen, 1),
    (501, 7, "i-0aaa02", "ap-south-1", "ACTIVE", "1.6.2", "0.130.0", "linux", "T1", seen, 1),
    (501, 7, "i-0aaa03", "ap-south-1", "ACTIVE", "1.6.1", "0.130.0", "linux", "T1", seen, 1),
    (502, 9, "i-0bbb01", "ap-south-1", "ACTIVE", "1.5.0", "0.128.0", "linux", "T0", seen, 1),
    (502, 9, "i-0bbb02", "ap-south-1", "ACTIVE", "1.6.2", "0.130.0", "linux", "T1", seen, 1),
    (502, 9, "i-0bbb03", "ap-south-1", "ACTIVE", "1.6.2", "0.130.0", "linux", "T1", seen, 1),
    (503, 11, "i-0ccc01", "ap-south-1", "REVOKED", "1.4.0", "-", "linux", "T1", old, 0),
]
with open(os.path.join(OUT, "agents.tsv"), "w") as f:
    for a in agents:
        f.write("\t".join(str(v) for v in a) + "\n")

"""Unit tests for the role summary inside xp-fleet-scan.sh. Run: python3 -m unittest discover -s deploy/xampulse/scripts/fleet-scan

The classifier lives inside the shell script (the host gets one file), so the tests load it from there. fixture-raw.tsv is
the raw output of a scan of the synthetic fleet in gen_fleet.py (see it.sh), never real data.
"""
import collections
import io
import os
import re
import sys
import types
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "xp-fleet-scan.sh")


def load_classifier():
    with open(SCRIPT) as f:
        text = f.read()
    m = re.search(r"<<'PYEOF'\n(.*?)\nPYEOF\n", text, re.S)
    assert m, "embedded classifier not found in xp-fleet-scan.sh"
    mod = types.ModuleType("xp_fleet_classify")
    exec(compile(m.group(1), "xp-fleet-scan.sh:classifier", "exec"), mod.__dict__)
    return mod


c = load_classifier()


def summarize(raw):
    out, old_in, old_out = io.StringIO(), sys.stdin, sys.stdout
    sys.stdin, sys.stdout = io.StringIO(raw), out
    try:
        c.main()
    finally:
        sys.stdin, sys.stdout = old_in, old_out
    return out.getvalue()


def host_line(summary, inst):
    for line in summary.splitlines():
        if line.strip().startswith("t") and " %s " % inst in line + " ":
            return line
    raise AssertionError("no host line for %s in:\n%s" % (inst, summary))


class FixtureSummaryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with open(os.path.join(HERE, "fixture-raw.tsv")) as f:
            cls.s = summarize(f.read())

    def test_header_counts_agents_and_hosts(self):
        self.assertIn("Agents enrolled: 7 (ACTIVE 6, REVOKED 1); seen in the window: 6 on 2 tenants; hosts with data: 5",
                      self.s)
        self.assertIn("Levels: T0 1, T1 4, T2 1", self.s)

    def test_web_java_cache_container_host(self):
        line = host_line(self.s, "i-0aaa01")
        for role in ("Web server or reverse proxy (nginx 3.0% cpu", "Container host (dockerd", "2 containers: api, redis",
                     "Cache (redis-server", "Java app (JVM api)"):
            self.assertIn(role, line)
        self.assertIn("4 vCPU 16 GiB", line)
        self.assertIn("cpu avg 30% p95 30%", line)

    def test_database_host(self):
        line = host_line(self.s, "i-0aaa02")
        self.assertIn("Relational database (postgres 18.0% cpu, port tcp/5432 postgres)", line)
        self.assertNotIn("Web server", line)

    def test_night_encoder_is_media_and_batch_with_its_unknown_service(self):
        line = host_line(self.s, "i-0aaa03")
        self.assertIn("Media encoding (ffmpeg 8.8% cpu)", line)  # 70% for 3 h of 24 = 8.75%
        self.assertIn("Batch, cron or ETL (load peaks at 3:00 UTC", line)
        self.assertIn("Unidentified listening service (acme-worker on tcp/7000)", line)
        self.assertIn("python 2.0% cpu", line)
        self.assertIn("cpu avg 13.8% p95 75%", line)

    def test_kafka_at_t0_from_jvm_and_ports(self):
        line = host_line(self.s, "i-0bbb01")
        self.assertIn("Queue or stream (JVM Kafka, JVM ZooKeeper", line)
        self.assertNotIn("Java app", line)  # the JVMs are explained by Kafka and ZooKeeper

    def test_bastion(self):
        self.assertIn("Network edge (only sshd listens (bastion?))", host_line(self.s, "i-0bbb02"))

    def test_agent_without_data_is_listed(self):
        self.assertIn("no host CPU data in ClickHouse (heartbeats only?): t502 i-0bbb03 (T1 1.6.2)", self.s)

    def test_dependencies_competitors_events(self):
        self.assertIn("postgres(private) 1", self.s)
        self.assertIn("https(public) 1", self.s)
        self.assertIn("Other monitoring agents running beside ours (hosts): Datadog 1", self.s)
        self.assertIn("2  ALERT  CPU usage above #% for # min", self.s)

    def test_no_demo_no_addresses(self):
        self.assertNotIn("i-demo", self.s)
        self.assertIsNone(re.search(r"\b\d{1,3}(\.\d{1,3}){3}\b", self.s), "an IP address reached the summary")


class RuleTest(unittest.TestCase):
    def host(self):
        return c.Host("1", "i-x")

    def test_norm_strips_interpreter_versions_only(self):
        self.assertEqual(c.norm("python3.11"), "python")
        self.assertEqual(c.norm("php-fpm8.2"), "php-fpm")
        self.assertEqual(c.norm("x264"), "x264")
        self.assertEqual(c.norm("Redis-Server"), "redis-server")

    def test_low_cpu_python_is_not_a_worker(self):
        x = self.host()
        x.procs = [["python3", "", "0.3", "1", "1", "root"]]
        c.classify(x, collections.Counter(), collections.Counter())
        self.assertNotIn("script", x.roles)

    def test_https_from_a_java_process_is_not_a_web_proxy(self):
        x = self.host()
        x.jvm = [["app", "app.jar", "", "21", "OpenJDK"]]
        x.listen = [["tcp", "443", "all", "java"]]
        c.classify(x, collections.Counter(), collections.Counter())
        self.assertNotIn("web", x.roles)
        self.assertIn("java", x.roles)

    def test_published_container_port_names_the_role(self):
        x = self.host()
        x.listen = [["tcp", "5432", "all", "docker-proxy"]]
        x.ctr = [["db", "postgres", "512", "3.0", "0"]]
        c.classify(x, collections.Counter(), collections.Counter())
        self.assertIn("rdb", x.roles)
        self.assertIn("containers", x.roles)

    def test_flat_load_is_not_batch(self):
        x = self.host()
        x.host = ["2026-12-15T09:00Z", "72", "60", "62", "70"]
        x.shape = ["0.05", "4", "62", "58", "60"]
        c.classify(x, collections.Counter(), collections.Counter())
        self.assertNotIn("batch", x.roles)

    def test_kubernetes_pods_are_outside_the_16(self):
        x = self.host()
        x.logsrc = [["file", "100", "100", "100"]]
        c.classify(x, collections.Counter(), collections.Counter())
        self.assertIn("k8s", x.roles)

    def test_monitoring_and_system_listeners_are_not_unknown_services(self):
        x = self.host()
        x.listen = [["tcp", "13133", "all", "xampulse-otelcol"], ["tcp", "8126", "all", "trace-agent"],
                    ["tcp", "4000", "all", "containerd"]]
        c.classify(x, collections.Counter(), collections.Counter())
        self.assertNotIn("unknown_svc", x.roles)


if __name__ == "__main__":
    unittest.main()

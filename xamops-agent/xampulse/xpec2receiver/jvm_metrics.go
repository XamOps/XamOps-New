package xpec2receiver

import (
	"sort"
	"strconv"

	"go.opentelemetry.io/collector/pdata/pcommon"
	"go.opentelemetry.io/collector/pdata/pmetric"
)

// JVM metric names (see doc.go). Every point carries jvm (the container's name, else the main class or jar) and, in a
// container, container.name, so a JVM's series continue across restarts and line up with the container's metrics.
const (
	MetricJVMHeapUsed        = "xp.jvm.heap.used"
	MetricJVMHeapCommitted   = "xp.jvm.heap.committed"
	MetricJVMHeapMax         = "xp.jvm.heap.max"
	MetricJVMHeapUtilization = "xp.jvm.heap.utilization"
	MetricJVMMetaspaceUsed   = "xp.jvm.metaspace.used"
	MetricJVMGCTime          = "xp.jvm.gc.time"
	MetricJVMGCCount         = "xp.jvm.gc.count"
	MetricJVMSafepointTime   = "xp.jvm.safepoint.time"
	MetricJVMThreads         = "xp.jvm.threads"
	MetricJVMUptime          = "xp.jvm.uptime"
	MetricJVMInfo            = "xp.jvm.info"
)

func (s *ec2Scraper) scrapeJVM(sm pmetric.ScopeMetrics, now pcommon.Timestamp) {
	jvms, err := s.src.jvms(s.cfg.ProcRoot)
	if err != nil {
		s.report("jvm", "error: "+err.Error(), err)
		return
	}
	if len(jvms) == 0 {
		s.report("jvm", "unavailable: no Java process with performance counters on this host", nil)
		return
	}
	s.report("jvm", "ok", nil)

	var used, committed, max, util, meta, gcTime, gcCount, safepoint, threads, uptime, info pmetric.Metric
	lazy := func(m *pmetric.Metric, make func() pmetric.Metric) pmetric.Metric {
		if *m == (pmetric.Metric{}) {
			*m = make()
		}
		return *m
	}
	nowTime := now.AsTime()
	for _, j := range jvms {
		ids := func(attrs pcommon.Map) {
			attrs.PutStr("jvm", j.Name)
			if j.Container != "" {
				attrs.PutStr("container.name", j.Container)
			}
		}
		gauge := func(m pmetric.Metric, v float64, extra ...string) {
			dp := m.Gauge().DataPoints().AppendEmpty()
			dp.SetTimestamp(now)
			dp.SetDoubleValue(v)
			ids(dp.Attributes())
			for i := 0; i+1 < len(extra); i += 2 {
				dp.Attributes().PutStr(extra[i], extra[i+1])
			}
		}
		// Counters count from the JVM's start, so a restart is a new start time, never a negative rate.
		start := s.start
		if !j.Start.IsZero() {
			start = pcommon.NewTimestampFromTime(j.Start)
		}
		sum := func(m pmetric.Metric, v float64, extra ...string) {
			dp := m.Sum().DataPoints().AppendEmpty()
			dp.SetStartTimestamp(start)
			dp.SetTimestamp(now)
			dp.SetDoubleValue(v)
			ids(dp.Attributes())
			for i := 0; i+1 < len(extra); i += 2 {
				dp.Attributes().PutStr(extra[i], extra[i+1])
			}
		}

		if j.HaveHeap {
			gens := make([]string, 0, len(j.HeapUsed))
			for g := range j.HeapUsed {
				gens = append(gens, g)
			}
			sort.Strings(gens)
			m := lazy(&used, func() pmetric.Metric {
				return newGauge(sm, MetricJVMHeapUsed, "By", "Java heap in use, per generation.")
			})
			for _, g := range gens {
				gauge(m, j.HeapUsed[g], "generation", g)
			}
			gauge(lazy(&committed, func() pmetric.Metric {
				return newGauge(sm, MetricJVMHeapCommitted, "By", "Java heap the JVM has reserved from the OS now.")
			}), j.HeapCommitted)
			if j.HeapMax > 0 {
				gauge(lazy(&max, func() pmetric.Metric {
					return newGauge(sm, MetricJVMHeapMax, "By", "The largest the Java heap may grow (-Xmx); past it the JVM fails with OutOfMemoryError.")
				}), j.HeapMax)
				gauge(lazy(&util, func() pmetric.Metric {
					return newGauge(sm, MetricJVMHeapUtilization, "1", "Share of the maximum Java heap in use (0 to 1).")
				}), j.HeapUtilization())
			}
		}
		if j.HaveMetaspace {
			gauge(lazy(&meta, func() pmetric.Metric {
				return newGauge(sm, MetricJVMMetaspaceUsed, "By", "Memory holding loaded classes (metaspace), outside the heap.")
			}), j.MetaspaceUsed)
		}
		for _, c := range j.Collectors {
			sum(lazy(&gcTime, func() pmetric.Metric {
				return newSum(sm, MetricJVMGCTime, "s", "Time spent in garbage collections since the JVM started, per collector.")
			}), c.Seconds, "collector", c.Name)
			sum(lazy(&gcCount, func() pmetric.Metric {
				return newSum(sm, MetricJVMGCCount, "{collection}", "Garbage collections since the JVM started, per collector.")
			}), c.Count, "collector", c.Name)
		}
		if j.HaveSafepoint {
			sum(lazy(&safepoint, func() pmetric.Metric {
				return newSum(sm, MetricJVMSafepointTime, "s", "Time every application thread was stopped (safepoints, GC pauses included) since the JVM started.")
			}), j.SafepointSeconds)
		}
		if j.HaveThreads {
			m := lazy(&threads, func() pmetric.Metric {
				return newGauge(sm, MetricJVMThreads, "{thread}", "Live Java threads, and how many of them are daemon threads.")
			})
			gauge(m, j.ThreadsLive, "state", "live")
			gauge(m, j.ThreadsDaemon, "state", "daemon")
		}
		if !j.Start.IsZero() {
			gauge(lazy(&uptime, func() pmetric.Metric {
				return newGauge(sm, MetricJVMUptime, "s", "Time since the JVM started.")
			}), nowTime.Sub(j.Start).Seconds())
		}
		gauge(lazy(&info, func() pmetric.Metric {
			return newGauge(sm, MetricJVMInfo, "1", "A running JVM: its pid, Java version, VM and main class or jar.")
		}), 1, "pid", strconv.Itoa(j.PID), "version", j.Version, "vm", j.VM, "main", j.Main)
	}
}

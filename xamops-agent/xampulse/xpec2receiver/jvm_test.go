package xpec2receiver

import (
	"context"
	"encoding/binary"
	"errors"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"go.opentelemetry.io/collector/component/componenttest"
	"go.opentelemetry.io/collector/pdata/pmetric"
	"go.uber.org/zap"
)

// perfEntry is one counter of a test hsperfdata file: a Java long, or a string when isStr.
type perfEntry struct {
	name  string
	long  int64
	str   string
	isStr bool
}

func pl(name string, v int64) perfEntry                     { return perfEntry{name: name, long: v} }
func ps(name, v string) perfEntry                           { return perfEntry{name: name, str: v, isStr: true} }
func pad8(n int) int                                        { return (n + 7) &^ 7 }
func le(b []byte, off int, v uint32)                        { binary.LittleEndian.PutUint32(b[off:], v) }
func put32(o binary.ByteOrder, b []byte, off int, v uint32) { o.PutUint32(b[off:], v) }

// buildPerf writes an hsperfdata file the way HotSpot lays it out: a 32-byte prologue (magic always big-endian, then
// the byte order of everything else), then entries of a 20-byte header, the NUL-terminated name and the data.
func buildPerf(order binary.ByteOrder, accessible bool, entries []perfEntry) []byte {
	b := make([]byte, perfPrologueSize)
	binary.BigEndian.PutUint32(b[0:], perfMagic)
	if order == binary.LittleEndian {
		b[4] = 1
	}
	b[5], b[6] = 2, 0
	if accessible {
		b[7] = 1
	}
	put32(order, b, 24, perfPrologueSize)
	put32(order, b, 28, uint32(len(entries)))
	for _, e := range entries {
		nameLen := pad8(len(e.name) + 1)
		var data []byte
		var vector uint32
		var typ byte
		if e.isStr {
			data = make([]byte, pad8(len(e.str)+1))
			copy(data, e.str)
			vector = uint32(len(data))
			typ = 'B'
		} else {
			data = make([]byte, 8)
			order.PutUint64(data, uint64(e.long))
			typ = 'J'
		}
		entry := make([]byte, perfEntrySize+nameLen+len(data))
		put32(order, entry, 0, uint32(len(entry)))
		put32(order, entry, 4, perfEntrySize)
		put32(order, entry, 8, vector)
		entry[12] = typ
		put32(order, entry, 16, uint32(perfEntrySize+nameLen))
		copy(entry[perfEntrySize:], e.name)
		copy(entry[perfEntrySize+nameLen:], data)
		b = append(b, entry...)
	}
	put32(order, b, 8, uint32(len(b)))
	return b
}

const (
	testFreq = 1_000_000_000 // ticks per second
	gib      = 1 << 30
	mib      = 1 << 20
)

// g1Counters is a G1 JVM of 2 GiB maximum heap: each generation reports the whole heap as its maximum.
func g1Counters(startMs int64, command string) []perfEntry {
	return []perfEntry{
		pl("sun.os.hrt.frequency", testFreq),
		pl("sun.rt.createVmBeginTime", startMs),
		ps("java.property.java.version", "25.0.1"),
		ps("java.property.java.vm.name", "OpenJDK 64-Bit Server VM"),
		ps("sun.rt.javaCommand", command),
		ps("sun.gc.collector.0.name", "G1 incremental collections"),
		pl("sun.gc.collector.0.invocations", 120),
		pl("sun.gc.collector.0.time", 3*testFreq/2), // 1.5 s
		ps("sun.gc.collector.1.name", "G1 stop-the-world full collections"),
		pl("sun.gc.collector.1.invocations", 2),
		pl("sun.gc.collector.1.time", 4*testFreq),
		ps("sun.gc.generation.0.name", "young"),
		pl("sun.gc.generation.0.capacity", 256*mib),
		pl("sun.gc.generation.0.maxCapacity", 2*gib),
		pl("sun.gc.generation.0.space.0.used", 100*mib), // eden
		pl("sun.gc.generation.0.space.1.used", 0),       // s0
		pl("sun.gc.generation.0.space.2.used", 20*mib),  // s1
		ps("sun.gc.generation.1.name", "old"),
		pl("sun.gc.generation.1.capacity", 1*gib),
		pl("sun.gc.generation.1.maxCapacity", 2*gib),
		pl("sun.gc.generation.1.space.0.used", 900*mib),
		pl("sun.gc.metaspace.used", 150*mib),
		pl("sun.rt.safepointTime", 7*testFreq),
		pl("java.threads.live", 210),
		pl("java.threads.daemon", 180),
	}
}

func TestPerfDataParsesLongsAndStringsInEitherByteOrder(t *testing.T) {
	for _, order := range []binary.ByteOrder{binary.LittleEndian, binary.BigEndian} {
		got, err := parsePerfData(buildPerf(order, true, []perfEntry{pl("java.threads.live", 42), ps("java.property.java.version", "21.0.5")}))
		if err != nil {
			t.Fatalf("%v: %v", order, err)
		}
		if got["java.threads.live"].Long != 42 || got["java.threads.live"].IsStr {
			t.Fatalf("%v: long = %+v", order, got["java.threads.live"])
		}
		if s := got["java.property.java.version"]; !s.IsStr || s.Str != "21.0.5" {
			t.Fatalf("%v: string = %+v", order, s)
		}
	}
}

func TestPerfDataRejectsOtherFilesAndWaitsForAStartingJVM(t *testing.T) {
	good := buildPerf(binary.LittleEndian, true, []perfEntry{pl("x", 1)})
	bad := append([]byte{}, good...)
	bad[0] = 0
	if _, err := parsePerfData(bad); err == nil {
		t.Fatal("a file without the hsperfdata magic must be rejected")
	}
	v1 := append([]byte{}, good...)
	v1[5] = 1
	if _, err := parsePerfData(v1); err == nil {
		t.Fatal("an unknown format version must be rejected, not misread")
	}
	if _, err := parsePerfData(buildPerf(binary.LittleEndian, false, []perfEntry{pl("x", 1)})); !errors.Is(err, errPerfNotReady) {
		t.Fatalf("a JVM still starting must be 'not ready', got %v", err)
	}
	if _, err := parsePerfData(good[:10]); err == nil {
		t.Fatal("a cut prologue must be an error")
	}
}

func TestPerfDataNeverPanicsOnACutFile(t *testing.T) {
	full := buildPerf(binary.LittleEndian, true, g1Counters(1, "app.jar"))
	for n := perfPrologueSize; n < len(full); n += 3 {
		if _, err := parsePerfData(full[:n]); err != nil {
			t.Fatalf("cut at %d: a partial file reads what it can, got %v", n, err)
		}
	}
	// An entry claiming to run past the end, and a zero length (which would loop forever), end the walk.
	b := append([]byte{}, full...)
	le(b, perfPrologueSize, 1<<30)
	if got, err := parsePerfData(b); err != nil || len(got) != 0 {
		t.Fatalf("oversized first entry: %v %v", got, err)
	}
	le(b, perfPrologueSize, 0)
	if got, err := parsePerfData(b); err != nil || len(got) != 0 {
		t.Fatalf("zero-length first entry: %v %v", got, err)
	}
}

func counters(t *testing.T, entries []perfEntry) map[string]perfValue {
	t.Helper()
	c, err := parsePerfData(buildPerf(binary.LittleEndian, true, entries))
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func TestG1HeapMaximumIsTheWholeHeapNotTheSumOfGenerations(t *testing.T) {
	s, ok := jvmFromCounters(counters(t, g1Counters(1_799_999_000_000, "/app/app.jar")))
	if !ok {
		t.Fatal("a complete counter set must give a sample")
	}
	if s.HeapMax != 2*gib {
		t.Fatalf("G1 generations each report the whole heap as their maximum; heap max = %v, want 2 GiB", s.HeapMax)
	}
	if s.HeapUsed["young"] != 120*mib || s.HeapUsed["old"] != 900*mib {
		t.Fatalf("used per generation = %v", s.HeapUsed)
	}
	if s.HeapCommitted != 256*mib+1*gib {
		t.Fatalf("committed = %v", s.HeapCommitted)
	}
	if u := s.HeapUtilization(); u < 0.498 || u > 0.499 {
		t.Fatalf("utilization = %v, want 1020 MiB / 2048 MiB", u)
	}
	if len(s.Collectors) != 2 || s.Collectors[0].Seconds != 1.5 || s.Collectors[1].Count != 2 || s.Collectors[1].Seconds != 4 {
		t.Fatalf("collectors = %+v (time is ticks / sun.os.hrt.frequency)", s.Collectors)
	}
	if s.SafepointSeconds != 7 || s.ThreadsLive != 210 || s.ThreadsDaemon != 180 || s.MetaspaceUsed != 150*mib {
		t.Fatalf("safepoint/threads/metaspace = %v %v %v %v", s.SafepointSeconds, s.ThreadsLive, s.ThreadsDaemon, s.MetaspaceUsed)
	}
	if s.Version != "25.0.1" || s.Main != "app.jar" || !s.Start.Equal(time.UnixMilli(1_799_999_000_000)) {
		t.Fatalf("identity = %q %q %v", s.Version, s.Main, s.Start)
	}
}

func TestParallelHeapMaximumIsTheSumOfItsFixedGenerations(t *testing.T) {
	s, ok := jvmFromCounters(counters(t, []perfEntry{
		pl("sun.os.hrt.frequency", testFreq),
		ps("sun.gc.collector.0.name", "Parallel young collection pauses"), pl("sun.gc.collector.0.invocations", 1), pl("sun.gc.collector.0.time", 1),
		ps("sun.gc.generation.0.name", "new"),
		pl("sun.gc.generation.0.capacity", 100*mib), pl("sun.gc.generation.0.maxCapacity", 341*mib), pl("sun.gc.generation.0.space.0.used", 10*mib),
		pl("sun.gc.generation.1.capacity", 200*mib), pl("sun.gc.generation.1.maxCapacity", 683*mib), pl("sun.gc.generation.1.space.0.used", 50*mib),
	}))
	if !ok || s.HeapMax != 1024*mib {
		t.Fatalf("Parallel's young and old split the heap: max = %v, want 1 GiB", s.HeapMax)
	}
	// Parallel's "new" is young; the nameless second generation is old by position.
	if s.HeapUsed["young"] != 10*mib || s.HeapUsed["old"] != 50*mib {
		t.Fatalf("used = %v", s.HeapUsed)
	}
}

func TestHeapMaximumByJDK25CollectorNames(t *testing.T) {
	shared := []float64{512 * mib, 512 * mib}
	split := []float64{128 * mib, 256 * mib}
	cases := []struct {
		collector string
		maxes     []float64
		want      float64
	}{
		{"G1 young collection pauses", shared, 512 * mib},
		{"ZGC major collection pauses", shared, 512 * mib},
		{"Shenandoah Pauses", shared, 512 * mib},
		{"Parallel full collection pauses", split, 384 * mib},
		{"Serial young collection pauses", split, 384 * mib},
		{"PSScavenge", split, 384 * mib},
		{"something new", shared, 512 * mib}, // unknown: equal maximums mean shared regions
		{"something new", split, 384 * mib},
	}
	for _, c := range cases {
		if got := heapMax(c.maxes, []jvmCollector{{Name: c.collector}}); got != c.want {
			t.Fatalf("%s %v: heap max %v, want %v", c.collector, c.maxes, got, c.want)
		}
	}
}

func TestCountersWithoutAClockAreNotAJVM(t *testing.T) {
	if _, ok := jvmFromCounters(counters(t, []perfEntry{pl("java.threads.live", 3)})); ok {
		t.Fatal("without sun.os.hrt.frequency no time can be read; not a usable sample")
	}
}

func TestOnlyTheProgramIsKeptNeverItsArguments(t *testing.T) {
	cases := map[string]string{
		"/app/app.jar --spring.datasource.password=s3cret": "app.jar",
		"org.example.Main --token=abc123":                  "org.example.Main",
		"  ":                                               "",
		"weird,name=x.jar":                                 "weird_name_x.jar",
	}
	for in, want := range cases {
		if got := mainOf(in); got != want {
			t.Fatalf("mainOf(%q) = %q, want %q", in, got, want)
		}
	}
}

// fakeJVMProc builds a /proc with a host JVM (pid 100), a JVM in a container (pid 200, pid 1 inside), a non-Java process
// in that container, a file left by a JVM that exited, and a file whose pid now belongs to a newer process.
func fakeJVMProc(t *testing.T) (procRoot string, boot time.Time) {
	t.Helper()
	procRoot = t.TempDir()
	boot = time.Unix(1_700_000_000, 0)
	write := func(rel, body string) {
		p := filepath.Join(procRoot, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	link := func(target, rel string) {
		p := filepath.Join(procRoot, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.Symlink(target, p); err != nil {
			t.Fatal(err)
		}
	}
	perf := func(dir string, startMs int64, command string) {
		if err := os.MkdirAll(filepath.Dir(dir), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(dir, buildPerf(binary.LittleEndian, true, g1Counters(startMs, command)), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	// stat field 22 (starttime, ticks since boot); everything before it is filler.
	stat := func(pid int, name string, startSec int64) string {
		f := make([]string, 19)
		for i := range f {
			f[i] = "0"
		}
		f[0] = "S"
		return strconv.Itoa(pid) + " (" + name + ") " + strings.Join(f, " ") + " " + strconv.FormatInt(startSec*userHZ, 10) + " 0 0\n"
	}
	write("stat", "cpu 0 0 0\nbtime "+strconv.FormatInt(boot.Unix(), 10)+"\n")

	hostRoot := filepath.Join(t.TempDir(), "host")
	ctrRoot := filepath.Join(t.TempDir(), "ctr")
	// Host JVM, started 600 s after boot.
	link("mnt:[4026531840]", "100/ns/mnt")
	link(hostRoot, "100/root")
	write("100/status", "Name:\tjava\nNSpid:\t100\n")
	write("100/stat", stat(100, "java", 600))
	perf(filepath.Join(hostRoot, "tmp", "hsperfdata_app", "100"), boot.Add(601*time.Second).UnixMilli(), "/opt/app/billing.jar --db.password=hunter2")
	// Pid 300 was a JVM's; the process with that pid now started much later than the JVM in the file.
	link("mnt:[4026531840]", "300/ns/mnt")
	link(hostRoot, "300/root")
	write("300/status", "Name:\tbash\nNSpid:\t300\n")
	write("300/stat", stat(300, "bash (x)", 90_000))
	perf(filepath.Join(hostRoot, "tmp", "hsperfdata_app", "300"), boot.Add(700*time.Second).UnixMilli(), "old.jar")
	// Container: the JVM is pid 1 inside, 200 on the host; a shell beside it.
	link("mnt:[4026532999]", "200/ns/mnt")
	link(ctrRoot, "200/root")
	write("200/status", "Name:\tjava\nNSpid:\t200\t1\n")
	write("200/stat", stat(200, "java", 5_000))
	link("mnt:[4026532999]", "201/ns/mnt")
	link(ctrRoot, "201/root")
	write("201/status", "Name:\tsh\nNSpid:\t201\t7\n")
	write("201/stat", stat(201, "sh", 5_010))
	perf(filepath.Join(ctrRoot, "tmp", "hsperfdata_root", "1"), boot.Add(5_001*time.Second).UnixMilli(), "org.springframework.boot.loader.launch.JarLauncher")
	// A JVM that exited without removing its file (kill -9): no process is pid 9 in the container.
	perf(filepath.Join(ctrRoot, "tmp", "hsperfdata_root", "9"), boot.Add(4_000*time.Second).UnixMilli(), "gone.jar")
	return procRoot, boot
}

func TestReadJVMsFindsHostAndContainerJVMsAndSkipsStaleFiles(t *testing.T) {
	procRoot, _ := fakeJVMProc(t)
	got, err := readJVMs(procRoot, []dockerContainer{{Name: "/xamops-service", Pid: 200}})
	if err != nil {
		t.Fatal(err)
	}
	if len(got) != 2 {
		t.Fatalf("want the host JVM and the container JVM only (not the exited one, not the reused pid), got %+v", got)
	}
	host, ctr := got[0], got[1]
	if host.Name != "billing.jar" || host.PID != 100 || host.Container != "" {
		t.Fatalf("host JVM = %+v", host)
	}
	if ctr.Name != "xamops-service" || ctr.Container != "xamops-service" || ctr.PID != 200 {
		t.Fatalf("container JVM is named after its container and reported with its host pid: %+v", ctr)
	}
	for _, j := range got {
		for _, v := range []string{j.Name, j.Main, j.Container, j.Version, j.VM} {
			if strings.Contains(v, "hunter2") || strings.Contains(v, "password") {
				t.Fatalf("a command-line argument leaked into %q", v)
			}
		}
	}
}

func TestReadJVMsWithNoJavaIsEmptyNotAnError(t *testing.T) {
	procRoot := writeProc(t, map[string]string{"stat": "btime 1700000000\n", "1/status": "NSpid:\t1\n"})
	if err := os.MkdirAll(filepath.Join(procRoot, "1", "ns"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("mnt:[1]", filepath.Join(procRoot, "1", "ns", "mnt")); err != nil {
		t.Fatal(err)
	}
	got, err := readJVMs(procRoot, nil)
	if err != nil || len(got) != 0 {
		t.Fatalf("got %v, %v", got, err)
	}
}

func TestSameProgramTwiceIsTellApartByPid(t *testing.T) {
	js := []jvmSample{{PID: 7, Main: "worker.jar"}, {PID: 9, Main: "worker.jar"}, {PID: 3, Main: "api.jar"}}
	nameJVMs(js)
	if js[0].Name != "api.jar" || js[1].Name != "worker.jar (pid 7)" || js[2].Name != "worker.jar (pid 9)" {
		t.Fatalf("names = %q %q %q", js[0].Name, js[1].Name, js[2].Name)
	}
}

func TestScrapeEmitsJVMMetricsWithTheJVMsLabels(t *testing.T) {
	start := time.Unix(1_799_990_000, 0)
	sample, _ := jvmFromCounters(counters(t, g1Counters(start.UnixMilli(), "/app/app.jar --secret=x")))
	sample.PID, sample.Container = 200, "xamops-service"
	nameJVMs([]jvmSample{sample})
	sample.Name = "xamops-service"
	src := testSources(nil, nil, nil, nil, staticIMDS{})
	src.jvms = func(string) ([]jvmSample, error) { return []jvmSample{sample}, nil }
	cfg := defaultConfig()
	cfg.PSI, cfg.ENA, cfg.IMDS, cfg.Listen, cfg.Connections, cfg.Kernel = false, false, false, false, false, false
	s := newEC2Scraper(cfg, zap.NewNop(), src)
	if err := s.begin(context.Background(), componenttest.NewNopHost()); err != nil {
		t.Fatal(err)
	}
	md, err := s.scrape(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	m := metricsByName(md)
	for _, name := range []string{MetricJVMHeapUsed, MetricJVMHeapCommitted, MetricJVMHeapMax, MetricJVMHeapUtilization, MetricJVMMetaspaceUsed,
		MetricJVMGCTime, MetricJVMGCCount, MetricJVMSafepointTime, MetricJVMThreads, MetricJVMUptime, MetricJVMInfo} {
		if _, ok := m[name]; !ok {
			t.Fatalf("missing %s", name)
		}
	}
	used := m[MetricJVMHeapUsed].Gauge().DataPoints()
	if used.Len() != 2 {
		t.Fatalf("heap used is one point per generation, got %d", used.Len())
	}
	dp := used.At(0)
	if v, _ := dp.Attributes().Get("jvm"); v.Str() != "xamops-service" {
		t.Fatalf("jvm label = %q", v.Str())
	}
	if v, _ := dp.Attributes().Get("container.name"); v.Str() != "xamops-service" {
		t.Fatalf("container.name label = %q", v.Str())
	}
	if v, _ := dp.Attributes().Get("generation"); v.Str() != "old" {
		t.Fatalf("generations are sorted: first = %q", v.Str())
	}
	gc := m[MetricJVMGCTime]
	if gc.Type() != pmetric.MetricTypeSum || !gc.Sum().IsMonotonic() || gc.Sum().AggregationTemporality() != pmetric.AggregationTemporalityCumulative {
		t.Fatal("GC time must be a cumulative monotonic sum")
	}
	g := gc.Sum().DataPoints().At(0)
	if g.StartTimestamp().AsTime().Unix() != start.Unix() {
		t.Fatalf("counters count from the JVM's start, got %v", g.StartTimestamp().AsTime())
	}
	if c, _ := g.Attributes().Get("collector"); c.Str() != "G1 incremental collections" || g.DoubleValue() != 1.5 {
		t.Fatalf("gc time point = %v %v", c.Str(), g.DoubleValue())
	}
	if u := m[MetricJVMHeapUtilization].Gauge().DataPoints().At(0).DoubleValue(); u < 0.49 || u > 0.5 {
		t.Fatalf("utilization = %v", u)
	}
	up := m[MetricJVMUptime].Gauge().DataPoints().At(0).DoubleValue()
	if up != float64(1_800_000_000-start.Unix()) {
		t.Fatalf("uptime = %v", up)
	}
	info := m[MetricJVMInfo].Gauge().DataPoints().At(0).Attributes()
	if mainV, _ := info.Get("main"); mainV.Str() != "app.jar" {
		t.Fatalf("info main = %q (arguments must never be sent)", mainV.Str())
	}
}

func TestNoJVMIsReportedOnceAndEmitsNothing(t *testing.T) {
	src := testSources(nil, nil, nil, nil, staticIMDS{})
	src.jvms = func(string) ([]jvmSample, error) { return nil, nil }
	cfg := defaultConfig()
	cfg.PSI, cfg.ENA, cfg.IMDS, cfg.Listen, cfg.Connections, cfg.Kernel = false, false, false, false, false, false
	s := newEC2Scraper(cfg, zap.NewNop(), src)
	md, _ := s.scrape(context.Background())
	if n := md.ResourceMetrics().At(0).ScopeMetrics().At(0).Metrics().Len(); n != 0 {
		t.Fatalf("no JVM, no metrics; got %d", n)
	}
	if !strings.HasPrefix(s.status["jvm"], "unavailable") {
		t.Fatalf("status = %q", s.status["jvm"])
	}
}

package xpec2receiver

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"go.opentelemetry.io/collector/component/componenttest"
	"go.opentelemetry.io/collector/pdata/pcommon"
	"go.opentelemetry.io/collector/pdata/pmetric"
	"go.uber.org/zap"
)

const meminfo = `MemTotal:        8000000 kB
MemFree:          500000 kB
MemAvailable:    3000000 kB
Buffers:          100000 kB
Cached:          2400000 kB
SwapCached:        20000 kB
AnonPages:       3500000 kB
Shmem:            200000 kB
KReclaimable:     300000 kB
Slab:             450000 kB
SReclaimable:     300000 kB
SUnreclaim:       150000 kB
KernelStack:       20000 kB
PageTables:        40000 kB
SwapTotal:       2000000 kB
SwapFree:         100000 kB
HugePages_Total:       0
`

func TestMeminfoSplitAddsUpToTheRAM(t *testing.T) {
	proc := writeProc(t, map[string]string{"meminfo": meminfo})
	mi, err := readMeminfo(proc)
	if err != nil {
		t.Fatal(err)
	}
	m := splitMeminfo(mi)
	if !m.HaveRAM || !m.HaveSwap {
		t.Fatalf("ram %v swap %v", m.HaveRAM, m.HaveSwap)
	}
	kb := func(v float64) float64 { return v * 1024 }
	want := map[string]float64{
		"apps":         kb(3_500_000),
		"shared":       kb(200_000),
		"file_cache":   kb(100_000 + 2_400_000 - 200_000), // tmpfs pages count as Cached but are not cache
		"kernel_cache": kb(300_000),
		"kernel":       kb(150_000 + 20_000 + 40_000),
		"free":         kb(500_000),
	}
	sum := 0.0
	for k, v := range want {
		if m.Kinds[k] != v {
			t.Errorf("%s = %v, want %v", k, m.Kinds[k], v)
		}
		sum += v
	}
	if m.Kinds["other"] != kb(8_000_000)-sum {
		t.Errorf("other = %v, want the rest %v", m.Kinds["other"], kb(8_000_000)-sum)
	}
	total := 0.0
	for _, k := range memoryKinds {
		total += m.Kinds[k]
	}
	if total != kb(8_000_000) {
		t.Errorf("kinds add up to %v, not the RAM", total)
	}
	if m.SwapUsed != kb(1_900_000) || m.SwapFree != kb(100_000) {
		t.Errorf("swap used %v free %v", m.SwapUsed, m.SwapFree)
	}
}

func TestOldKernelWithoutSUnreclaimAndNoSwap(t *testing.T) {
	m := splitMeminfo(map[string]float64{"MemTotal": 1000, "MemFree": 100, "Slab": 300, "SReclaimable": 200, "AnonPages": 2000})
	if m.Kinds["kernel"] != 100 {
		t.Errorf("kernel from Slab - SReclaimable: %v", m.Kinds["kernel"])
	}
	if m.Kinds["other"] != 0 {
		t.Errorf("more than the RAM accounted for never makes other negative: %v", m.Kinds["other"])
	}
	if m.HaveSwap {
		t.Error("no swap configured is not zero swap in use")
	}
	if splitMeminfo(map[string]float64{}).HaveRAM {
		t.Error("no MemTotal, no split")
	}
}

// fakeMemProc writes processes with their status and mount namespace: container processes share their container's.
func fakeMemProc(t *testing.T, procs []memProc) string {
	t.Helper()
	root := t.TempDir()
	for _, p := range procs {
		dir := filepath.Join(root, strconv.Itoa(p.pid))
		if err := os.MkdirAll(filepath.Join(dir, "ns"), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "status"), []byte(p.status), 0o644); err != nil {
			t.Fatal(err)
		}
		if err := os.Symlink(p.ns, filepath.Join(dir, "ns", "mnt")); err != nil {
			t.Fatal(err)
		}
		if p.cmdline != "" {
			if err := os.WriteFile(filepath.Join(dir, "cmdline"), []byte(p.cmdline), 0o644); err != nil {
				t.Fatal(err)
			}
		}
	}
	return root
}

type memProc struct {
	pid     int
	ns      string
	status  string
	cmdline string // NUL-separated, as /proc/<pid>/cmdline holds it
}

func status(name string, anonKB, swapKB int) string {
	return fmt.Sprintf("Name:\t%s\nUmask:\t0022\nState:\tS (sleeping)\nVmRSS:\t%d kB\nRssAnon:\t%d kB\nRssFile:\t5000 kB\nVmSwap:\t%d kB\n",
		name, anonKB+5000, anonKB, swapKB)
}

func TestMemoryOwnersAddUpContainersAndProgramsAndSkipKernelThreads(t *testing.T) {
	host := "mnt:[4026531841]"
	billops := "mnt:[4026532100]"
	proc := fakeMemProc(t, []memProc{
		{pid: 1, ns: host, status: status("systemd", 10_000, 0)},
		{pid: 2, ns: host, status: "Name:\tkthreadd\nState:\tS (sleeping)\n"},
		{pid: 700, ns: billops, status: status("java", 400_000, 50_000)},
		{pid: 701, ns: billops, status: status("sh", 1_000, 0)},
		{pid: 800, ns: host, status: status("php-fpm", 30_000, 0)},
		{pid: 801, ns: host, status: status("php-fpm", 30_000, 2_000)},
		{pid: 900, ns: host, status: "Name:\told\nVmRSS:\t7000 kB\nVmSwap:\t0 kB\n"}, // a kernel before 4.5
		{pid: 950, ns: host, status: status("idle", 0, 0)},
	})
	owners, err := readMemoryOwners(proc, []dockerContainer{{Name: "/billops", Pid: 700}})
	if err != nil {
		t.Fatal(err)
	}
	want := []memoryOwner{
		{Name: "billops", Type: "container", Resident: 401_000 * 1024, Swap: 50_000 * 1024},
		{Name: "php-fpm", Type: "process", Resident: 60_000 * 1024, Swap: 2_000 * 1024},
		{Name: "systemd", Type: "process", Resident: 10_000 * 1024},
		{Name: "old", Type: "process", Resident: 7_000 * 1024},
	}
	if len(owners) != len(want) {
		t.Fatalf("owners: %+v", owners)
	}
	for i := range want {
		if owners[i] != want[i] {
			t.Errorf("owner %d = %+v, want %+v", i, owners[i], want[i])
		}
	}
}

// The kernel keeps 15 characters of a name: amazon-cloudwatch-agent is "amazon-cloudwat" in /proc/<pid>/status. The full
// name comes from the program's file name, only when it starts with the cut one.
func TestProgramNamesCutByTheKernelAreMadeWholeFromTheProgramsFileName(t *testing.T) {
	host := "mnt:[4026531841]"
	proc := fakeMemProc(t, []memProc{
		{pid: 10, ns: host, status: status("amazon-cloudwat", 40_000, 0),
			cmdline: "/opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent\x00-config\x00/secret/path.toml\x00"},
		{pid: 11, ns: host, status: status("ssm-agent-worke", 10_000, 0), cmdline: "/usr/bin/ssm-agent-worker\x00"},
		{pid: 12, ns: host, status: status("containerd-shim", 30_000, 0), cmdline: "/usr/bin/containerd-shim-runc-v2\x00-namespace\x00moby\x00"},
		{pid: 13, ns: host, status: status("abcdefghijklmno", 20_000, 0), cmdline: "/usr/bin/python3\x00abcdefghijklmnop.py\x00"}, // renamed itself
		{pid: 14, ns: host, status: status("fifteen-chars-x", 15_000, 0)},                                                         // no command line to read
		{pid: 15, ns: host, status: status("nginx", 5_000, 0), cmdline: "nginx: worker process\x00"},                              // short: never looked up
	})
	owners, err := readMemoryOwners(proc, nil)
	if err != nil {
		t.Fatal(err)
	}
	var names []string
	for _, o := range owners {
		names = append(names, o.Name)
	}
	want := []string{"amazon-cloudwatch-agent", "containerd-shim-runc-v2", "abcdefghijklmno", "fifteen-chars-x", "ssm-agent-worker", "nginx"}
	if fmt.Sprint(names) != fmt.Sprint(want) {
		t.Errorf("names %v, want %v", names, want)
	}
}

func TestOnlyTheBiggestOwnersAreNamedTheRestAreOther(t *testing.T) {
	var procs []memProc
	for i := 0; i < maxMemoryOwners+5; i++ {
		procs = append(procs, memProc{pid: 100 + i, ns: "mnt:[1]", status: status(fmt.Sprintf("prog%02d", i), 1000*(i+1), 0)})
	}
	owners, err := readMemoryOwners(fakeMemProc(t, procs), nil)
	if err != nil {
		t.Fatal(err)
	}
	if len(owners) != maxMemoryOwners+1 {
		t.Fatalf("%d owners", len(owners))
	}
	if owners[0].Name != fmt.Sprintf("prog%02d", maxMemoryOwners+4) {
		t.Errorf("biggest first: %+v", owners[0])
	}
	last := owners[len(owners)-1]
	if last.Name != "other" || last.Type != "other" || last.Resident != float64(1000+2000+3000+4000+5000)*1024 {
		t.Errorf("the five smallest add up to other: %+v", last)
	}
}

func TestScrapeEmitsTheRAMSplitSwapAndOwners(t *testing.T) {
	src := testSources(nil, nil, nil, nil, staticIMDS{})
	src.memory = func(string) (memorySample, error) {
		m := splitMeminfo(map[string]float64{"MemTotal": 1000, "MemFree": 400, "AnonPages": 600, "SwapTotal": 50, "SwapFree": 20})
		m.Owners = []memoryOwner{{Name: "billops", Type: "container", Resident: 500, Swap: 30}}
		return m, nil
	}
	cfg := defaultConfig()
	cfg.PSI, cfg.ENA, cfg.IMDS, cfg.Listen, cfg.Connections, cfg.Kernel, cfg.JVM, cfg.DiskUsage = false, false, false, false, false, false, false, false
	s := newEC2Scraper(cfg, zap.NewNop(), src)
	if err := s.begin(context.Background(), componenttest.NewNopHost()); err != nil {
		t.Fatal(err)
	}
	md, err := s.scrape(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	ms := metricsByName(md)
	points := func(name string) map[string]float64 {
		out := map[string]float64{}
		m, ok := ms[name]
		if !ok {
			t.Fatalf("no %s", name)
		}
		dps := m.Gauge().DataPoints()
		for i := 0; i < dps.Len(); i++ {
			dp := dps.At(i)
			key := ""
			dp.Attributes().Range(func(k string, v pcommon.Value) bool { key += k + "=" + v.AsString() + ";"; return true })
			out[key] = dp.DoubleValue()
		}
		return out
	}
	usage := points(MetricMemoryUsage)
	if len(usage) != len(memoryKinds) || usage["kind=apps;"] != 600 || usage["kind=free;"] != 400 || usage["kind=other;"] != 0 {
		t.Errorf("usage: %v", usage)
	}
	if swap := points(MetricMemorySwap); swap["state=used;"] != 30 || swap["state=free;"] != 20 {
		t.Errorf("swap: %v", swap)
	}
	owners := points(MetricMemoryOwner)
	if owners["owner=billops;owner.type=container;state=resident;"] != 500 || owners["owner=billops;owner.type=container;state=swap;"] != 30 {
		t.Errorf("owners: %v", owners)
	}
	if ms[MetricMemoryUsage].Unit() != "By" || ms[MetricMemoryUsage].Type() != pmetric.MetricTypeGauge {
		t.Error("bytes, as a gauge")
	}
}

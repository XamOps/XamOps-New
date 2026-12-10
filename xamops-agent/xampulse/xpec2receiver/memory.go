package xpec2receiver

import (
	"io"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"

	"go.opentelemetry.io/collector/pdata/pcommon"
	"go.opentelemetry.io/collector/pdata/pmetric"
)

// Where the host's memory goes (see doc.go): the kernel's own split of RAM from /proc/meminfo, and which containers and
// processes hold it, in RAM and in swap, from each process's /proc/<pid>/status. Both are read every scrape: one file,
// and one small file per process. Nothing is read from a process's memory.
const (
	MetricMemoryUsage = "xp.memory.usage"
	MetricMemorySwap  = "xp.memory.swap"
	MetricMemoryOwner = "xp.memory.owner.usage"

	// The biggest owners are reported one by one; the rest are added up as one "other" owner, so a host with a
	// thousand small processes still sends a bounded number of series.
	maxMemoryOwners = 15
)

// memoryKinds is the order the kinds are emitted in; together they add up to the host's RAM.
var memoryKinds = []string{"apps", "shared", "file_cache", "kernel_cache", "kernel", "other", "free"}

type memorySample struct {
	// Kinds splits MemTotal (bytes): apps (AnonPages: heaps and stacks, containers included), shared (Shmem: tmpfs and
	// shared memory), file_cache (Buffers + Cached - Shmem: file pages the kernel hands back on demand), kernel_cache
	// (SReclaimable: dentries and inodes, also handed back), kernel (SUnreclaim, KernelStack, PageTables), other (what
	// the kernel does not itemise: huge pages, drivers) and free (MemFree).
	Kinds    map[string]float64
	HaveRAM  bool
	SwapUsed float64
	SwapFree float64
	HaveSwap bool
	Owners   []memoryOwner
}

// memoryOwner is a container (all its processes) or a host program (every process of that name), with the memory
// that is its own: resident is RssAnon (what it allocated, not the files it maps, which are cache) and swap VmSwap.
type memoryOwner struct {
	Name     string
	Type     string // container, process or other
	Resident float64
	Swap     float64
}

// readMemory reads the RAM split and the owners. containers names the processes that run in a Docker container.
func readMemory(procRoot string, containers []dockerContainer) (memorySample, error) {
	info, err := readMeminfo(procRoot)
	if err != nil {
		return memorySample{}, err
	}
	m := splitMeminfo(info)
	owners, err := readMemoryOwners(procRoot, containers)
	if err == nil {
		m.Owners = owners
	}
	return m, nil
}

// readMeminfo parses /proc/meminfo into bytes per field (the kernel writes kB; the HugePages_ counts have no unit).
func readMeminfo(procRoot string) (map[string]float64, error) {
	b, err := os.ReadFile(filepath.Join(procRoot, "meminfo"))
	if err != nil {
		return nil, err
	}
	out := map[string]float64{}
	for _, line := range strings.Split(string(b), "\n") {
		k, v, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		f := strings.Fields(v)
		if len(f) == 0 {
			continue
		}
		n, err := strconv.ParseFloat(f[0], 64)
		if err != nil {
			continue
		}
		if len(f) > 1 && f[1] == "kB" {
			n *= 1024
		}
		out[strings.TrimSpace(k)] = n
	}
	return out, nil
}

// splitMeminfo turns meminfo into kinds that add up to MemTotal, so a bar of them is the whole of RAM. A kernel too old
// to report a field reads it as zero, and what is left over is "other", never a negative amount.
func splitMeminfo(mi map[string]float64) memorySample {
	var m memorySample
	total := mi["MemTotal"]
	if total > 0 {
		shared := mi["Shmem"]
		kernelCache := mi["SReclaimable"]
		unreclaim, ok := mi["SUnreclaim"]
		if !ok {
			unreclaim = nonNegative(mi["Slab"] - kernelCache)
		}
		k := map[string]float64{
			"apps":         mi["AnonPages"],
			"shared":       shared,
			"file_cache":   nonNegative(mi["Buffers"] + mi["Cached"] - shared),
			"kernel_cache": kernelCache,
			"kernel":       unreclaim + mi["KernelStack"] + mi["PageTables"] + mi["SecPageTables"],
			"free":         mi["MemFree"],
		}
		known := 0.0
		for _, v := range k {
			known += v
		}
		k["other"] = nonNegative(total - known)
		m.Kinds, m.HaveRAM = k, true
	}
	if st := mi["SwapTotal"]; st > 0 {
		m.SwapFree = mi["SwapFree"]
		m.SwapUsed = nonNegative(st - m.SwapFree)
		m.HaveSwap = true
	}
	return m
}

func nonNegative(v float64) float64 {
	if v < 0 {
		return 0
	}
	return v
}

// readMemoryOwners adds up every process's own memory per container, and per program name outside containers. Kernel
// threads (no memory of their own) are skipped. The biggest maxMemoryOwners are kept; the rest become one "other".
func readMemoryOwners(procRoot string, containers []dockerContainer) ([]memoryOwner, error) {
	procs, err := listProcesses(procRoot)
	if err != nil {
		return nil, err
	}
	containerOf := containersByNamespace(procRoot, containers)
	byKey := map[string]*memoryOwner{}
	for _, p := range procs {
		name, resident, swap, ok := processMemory(procRoot, p.pid)
		if !ok || resident+swap <= 0 {
			continue
		}
		o := memoryOwner{Name: clean(name), Type: "process"}
		if c := containerOf[p.ns]; c != "" {
			o = memoryOwner{Name: clean(c), Type: "container"}
		}
		if o.Name == "" {
			continue
		}
		key := o.Type + "\x00" + o.Name
		acc := byKey[key]
		if acc == nil {
			acc = &o
			byKey[key] = acc
		}
		acc.Resident += resident
		acc.Swap += swap
	}
	all := make([]memoryOwner, 0, len(byKey))
	for _, o := range byKey {
		all = append(all, *o)
	}
	sort.Slice(all, func(i, j int) bool {
		a, b := all[i].Resident+all[i].Swap, all[j].Resident+all[j].Swap
		if a != b {
			return a > b
		}
		if all[i].Type != all[j].Type {
			return all[i].Type < all[j].Type
		}
		return all[i].Name < all[j].Name
	})
	if len(all) <= maxMemoryOwners {
		return all, nil
	}
	rest := memoryOwner{Name: "other", Type: "other"}
	for _, o := range all[maxMemoryOwners:] {
		rest.Resident += o.Resident
		rest.Swap += o.Swap
	}
	return append(all[:maxMemoryOwners:maxMemoryOwners], rest), nil
}

// processMemory reads a process's name, its own resident memory (RssAnon; VmRSS on kernels before 4.5) and its swap,
// in bytes. ok is false for kernel threads and for a process that exited meanwhile.
func processMemory(procRoot string, pid int) (name string, resident, swap float64, ok bool) {
	b, err := os.ReadFile(filepath.Join(procRoot, strconv.Itoa(pid), "status"))
	if err != nil {
		return "", 0, 0, false
	}
	var rss, anon float64
	haveAnon, haveRSS := false, false
	for _, line := range strings.Split(string(b), "\n") {
		k, v, found := strings.Cut(line, ":")
		if !found {
			continue
		}
		switch k {
		case "Name":
			name = strings.TrimSpace(v)
		case "RssAnon":
			anon, haveAnon = kB(v), true
		case "VmRSS":
			rss, haveRSS = kB(v), true
		case "VmSwap":
			swap = kB(v)
		}
	}
	if !haveAnon && !haveRSS {
		return name, 0, 0, false // a kernel thread
	}
	name = fullName(procRoot, pid, name)
	if haveAnon {
		return name, anon, swap, true
	}
	return name, rss, swap, true
}

// commLen is how much of a process's name the kernel keeps (TASK_COMM_LEN 16, less its terminating zero).
const commLen = 15

// fullName gives back the name the kernel cut at commLen characters ("amazon-cloudwat"): the file name of the program
// the process runs, from the first word of its command line, when it starts with the cut name. The same rule as the
// process list's names (gopsutil), so a program has one name everywhere. Only the first word is read, never the
// arguments.
func fullName(procRoot string, pid int, name string) string {
	if len(name) < commLen {
		return name
	}
	f, err := os.Open(filepath.Join(procRoot, strconv.Itoa(pid), "cmdline"))
	if err != nil {
		return name
	}
	defer f.Close()
	buf := make([]byte, 4096)
	n, _ := io.ReadFull(f, buf)
	first, _, _ := strings.Cut(string(buf[:n]), "\x00")
	if base := filepath.Base(first); first != "" && strings.HasPrefix(base, name) {
		return base
	}
	return name
}

func kB(v string) float64 {
	f := strings.Fields(v)
	if len(f) == 0 {
		return 0
	}
	n, err := strconv.ParseFloat(f[0], 64)
	if err != nil {
		return 0
	}
	return n * 1024
}

// containersByNamespace maps a mount namespace to the Docker container whose main process lives in it: every process
// of a container shares its mount namespace.
func containersByNamespace(procRoot string, containers []dockerContainer) map[string]string {
	out := map[string]string{}
	for _, c := range containers {
		if c.Pid <= 0 || c.Name == "" {
			continue
		}
		if ns, err := os.Readlink(filepath.Join(procRoot, strconv.Itoa(c.Pid), "ns", "mnt")); err == nil {
			out[ns] = strings.TrimPrefix(c.Name, "/")
		}
	}
	return out
}

func (s *ec2Scraper) scrapeMemory(sm pmetric.ScopeMetrics, now pcommon.Timestamp) {
	m, err := s.src.memory(s.cfg.ProcRoot)
	if err != nil {
		s.report("memory", "error: "+err.Error(), err)
		return
	}
	s.report("memory", "ok", nil)
	gauge := func(metric pmetric.Metric, v float64, attrs ...string) {
		dp := metric.Gauge().DataPoints().AppendEmpty()
		dp.SetTimestamp(now)
		dp.SetDoubleValue(v)
		for i := 0; i+1 < len(attrs); i += 2 {
			dp.Attributes().PutStr(attrs[i], attrs[i+1])
		}
	}
	if m.HaveRAM {
		g := newGauge(sm, MetricMemoryUsage, "By",
			"The host's RAM by what holds it: apps, shared, file_cache, kernel_cache, kernel, other and free add up to all of it.")
		for _, k := range memoryKinds {
			gauge(g, m.Kinds[k], "kind", k)
		}
	}
	if m.HaveSwap {
		g := newGauge(sm, MetricMemorySwap, "By", "Swap space in use and free (no points: the host has no swap).")
		gauge(g, m.SwapUsed, "state", "used")
		gauge(g, m.SwapFree, "state", "free")
	}
	if len(m.Owners) > 0 {
		g := newGauge(sm, MetricMemoryOwner, "By",
			"Memory of each container (all its processes) or host program (all processes of that name): its own allocations in RAM, and in swap.")
		for _, o := range m.Owners {
			gauge(g, o.Resident, "owner", o.Name, "owner.type", o.Type, "state", "resident")
			gauge(g, o.Swap, "owner", o.Name, "owner.type", o.Type, "state", "swap")
		}
	}
}

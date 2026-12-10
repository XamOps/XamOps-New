package xpec2receiver

import (
	"bytes"
	"encoding/binary"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// JVM runtime metrics from the HotSpot performance counters ("hsperfdata"): the file every HotSpot JVM (OpenJDK,
// Temurin, Corretto, Oracle, Zulu; Java 6 to 25) keeps in /tmp/hsperfdata_<user>/<pid> for jstat and jcmd. It is read
// like any other file. Nothing attaches to the JVM, no agent or flag is added to it, and no port is opened. A JVM
// started with -XX:-UsePerfData or -XX:+PerfDisableSharedMem has no such file and is simply not reported.
//
// A container's /tmp is reached through /proc/<pid>/root (CAP_SYS_PTRACE), and the file, which only its owner may read,
// with CAP_DAC_READ_SEARCH: the two capabilities the collector already runs with.

const (
	perfMagic        = 0xcafec0c0
	perfPrologueSize = 32
	perfEntrySize    = 20
	perfMaxEntries   = 20000
	// A JVM whose own start time is this far from its process's start time is a stale file of a JVM that is gone,
	// whose pid now belongs to another process.
	jvmStartTolerance = 2 * time.Minute
	// Linux reports process start times in USER_HZ ticks, 100 on every architecture XamPulse runs on.
	userHZ       = 100
	maxJVMs      = 40
	maxNameBytes = 100
)

var errPerfNotReady = errors.New("the JVM has not finished starting")

// perfValue is one counter: a number ('J', a Java long) or a string ('B', a byte vector).
type perfValue struct {
	Long  int64
	Str   string
	IsStr bool
}

// parsePerfData decodes an hsperfdata file. It never panics on a short or garbled file (the JVM rewrites it while
// running, and a file can be cut): anything out of bounds ends the walk with what was read so far.
func parsePerfData(b []byte) (map[string]perfValue, error) {
	if len(b) < perfPrologueSize {
		return nil, errors.New("hsperfdata file too short")
	}
	if binary.BigEndian.Uint32(b[0:4]) != perfMagic {
		return nil, errors.New("not an hsperfdata file")
	}
	var order binary.ByteOrder = binary.BigEndian
	if b[4] == 1 {
		order = binary.LittleEndian
	}
	if major := b[5]; major != 2 {
		return nil, fmt.Errorf("hsperfdata version %d is not supported", major)
	}
	if b[7] == 0 {
		return nil, errPerfNotReady
	}
	off := int(order.Uint32(b[24:28]))
	n := int(order.Uint32(b[28:32]))
	if n > perfMaxEntries {
		n = perfMaxEntries
	}
	out := make(map[string]perfValue, n)
	for i := 0; i < n; i++ {
		if off < perfPrologueSize || off+perfEntrySize > len(b) {
			break
		}
		length := int(order.Uint32(b[off : off+4]))
		nameOff := int(order.Uint32(b[off+4 : off+8]))
		vector := int(order.Uint32(b[off+8 : off+12]))
		dataType := b[off+12]
		dataOff := int(order.Uint32(b[off+16 : off+20]))
		if length <= 0 || off+length > len(b) {
			break
		}
		end := off + length
		name := perfString(b, off+nameOff, end)
		if name != "" {
			switch {
			case dataType == 'J' && vector == 0 && off+dataOff+8 <= end:
				out[name] = perfValue{Long: int64(order.Uint64(b[off+dataOff : off+dataOff+8]))}
			case dataType == 'B' && vector > 0 && off+dataOff < end:
				stop := off + dataOff + vector
				if stop > end {
					stop = end
				}
				out[name] = perfValue{Str: perfString(b, off+dataOff, stop), IsStr: true}
			}
		}
		off = end
	}
	return out, nil
}

// perfString reads a NUL-terminated string from b[from:limit].
func perfString(b []byte, from, limit int) string {
	if from < 0 || from >= limit || limit > len(b) {
		return ""
	}
	s := b[from:limit]
	if i := bytes.IndexByte(s, 0); i >= 0 {
		s = s[:i]
	}
	return string(s)
}

// jvmCollector is one garbage collector's totals since the JVM started.
type jvmCollector struct {
	Name    string
	Count   float64
	Seconds float64
}

// jvmSample is what one JVM's counters say now. Have* is false when the JVM does not publish that counter.
type jvmSample struct {
	PID       int
	Name      string // the container's name, else the main class or jar
	Container string
	Main      string
	Version   string
	VM        string
	Start     time.Time

	HeapUsed      map[string]float64 // bytes per generation ("young", "old")
	HeapCommitted float64
	HeapMax       float64
	HaveHeap      bool

	MetaspaceUsed float64
	HaveMetaspace bool

	Collectors []jvmCollector

	SafepointSeconds float64
	HaveSafepoint    bool

	ThreadsLive   float64
	ThreadsDaemon float64
	HaveThreads   bool
}

// HeapUtilization is the share of the maximum heap in use (0..1), or -1 without a known maximum.
func (j jvmSample) HeapUtilization() float64 {
	if !j.HaveHeap || j.HeapMax <= 0 {
		return -1
	}
	used := 0.0
	for _, v := range j.HeapUsed {
		used += v
	}
	return used / j.HeapMax
}

// jvmFromCounters turns the counters into a sample. False when they lack what makes them a running JVM's.
func jvmFromCounters(c map[string]perfValue) (jvmSample, bool) {
	long := func(k string) (float64, bool) {
		v, ok := c[k]
		if !ok || v.IsStr {
			return 0, false
		}
		return float64(v.Long), true
	}
	str := func(k string) string {
		if v, ok := c[k]; ok && v.IsStr {
			return v.Str
		}
		return ""
	}
	var s jvmSample
	freq, haveFreq := long("sun.os.hrt.frequency")
	if !haveFreq || freq <= 0 {
		return s, false
	}
	if ms, ok := long("sun.rt.createVmBeginTime"); ok && ms > 0 {
		s.Start = time.UnixMilli(int64(ms))
	}
	s.Version = clean(str("java.property.java.version"))
	s.VM = clean(str("java.property.java.vm.name"))
	s.Main = mainOf(str("sun.rt.javaCommand"))

	// Collectors first: their names say whether the generations share one maximum (see heapMax).
	for i := 0; i < 10; i++ {
		p := "sun.gc.collector." + strconv.Itoa(i) + "."
		count, okCount := long(p + "invocations")
		ticks, okTime := long(p + "time")
		if !okCount || !okTime {
			continue
		}
		name := clean(str(p + "name"))
		if name == "" {
			name = "collector " + strconv.Itoa(i)
		}
		s.Collectors = append(s.Collectors, jvmCollector{Name: name, Count: count, Seconds: ticks / freq})
	}

	var maxes []float64
	s.HeapUsed = map[string]float64{}
	for g := 0; g < 4; g++ {
		p := "sun.gc.generation." + strconv.Itoa(g) + "."
		name := strings.ToLower(clean(str(p + "name")))
		if name == "perm" { // Java 7 and earlier kept classes in a heap generation; not heap in today's sense
			continue
		}
		capacity, okCap := long(p + "capacity")
		max, okMax := long(p + "maxCapacity")
		if !okCap || !okMax {
			continue
		}
		used, okUsed := 0.0, false
		for sp := 0; sp < 8; sp++ {
			if u, ok := long(p + "space." + strconv.Itoa(sp) + ".used"); ok {
				used += u
				okUsed = true
			}
		}
		if !okUsed {
			continue
		}
		name = generationName(name, g)
		s.HeapUsed[name] += used
		s.HeapCommitted += capacity
		maxes = append(maxes, max)
		s.HaveHeap = true
	}
	s.HeapMax = heapMax(maxes, s.Collectors)

	if v, ok := long("sun.gc.metaspace.used"); ok {
		s.MetaspaceUsed, s.HaveMetaspace = v, true
	}
	if v, ok := long("sun.rt.safepointTime"); ok {
		s.SafepointSeconds, s.HaveSafepoint = v/freq, true
	}
	live, okLive := long("java.threads.live")
	daemon, okDaemon := long("java.threads.daemon")
	if okLive && okDaemon {
		s.ThreadsLive, s.ThreadsDaemon, s.HaveThreads = live, daemon, true
	}
	return s, true
}

// heapMax is the heap's maximum from the generations' maximums. Region-based collectors (G1, ZGC, Shenandoah) let each
// generation grow to the whole heap, so every generation reports the full maximum and the heap's is their largest.
// Generational collectors with fixed parts (Parallel, Serial) split it, so the heap's is their sum.
func heapMax(maxes []float64, collectors []jvmCollector) float64 {
	if len(maxes) == 0 {
		return 0
	}
	largest, sum := 0.0, 0.0
	for _, m := range maxes {
		sum += m
		if m > largest {
			largest = m
		}
	}
	for _, c := range collectors {
		n := strings.ToLower(c.Name)
		// JDK 25 names them "G1 young collection pauses", "ZGC major collection pauses", "Parallel full collection
		// pauses", "Serial young collection pauses"; older JDKs "G1 incremental collections", "PSScavenge", "Copy", "MSC".
		if strings.Contains(n, "g1") || strings.Contains(n, "shenandoah") || strings.HasPrefix(n, "z") {
			return largest
		}
		if strings.Contains(n, "parallel") || strings.HasPrefix(n, "ps") || strings.Contains(n, "copy") ||
			strings.Contains(n, "msc") || strings.Contains(n, "serial") || strings.Contains(n, "marksweep") {
			return sum
		}
	}
	// Unknown collector: equal maximums mean shared regions.
	for i := 1; i < len(maxes); i++ {
		if maxes[i] != maxes[0] {
			return sum
		}
	}
	return largest
}

// generationName is one word per generation whatever the collector calls it: Parallel and Serial say "new" and
// "tenured" where G1 and ZGC say "young" and "old". A nameless generation is young or old by position.
func generationName(name string, index int) string {
	switch name {
	case "young", "new", "eden":
		return "young"
	case "old", "tenured":
		return "old"
	case "":
		switch index {
		case 0:
			return "young"
		case 1:
			return "old"
		}
		return "generation " + strconv.Itoa(index)
	}
	return name
}

// mainOf is the program a JVM runs: the jar's file name, or the main class. Only the first word of the command is
// kept: the arguments after it often carry passwords and tokens.
func mainOf(command string) string {
	f := strings.Fields(command)
	if len(f) == 0 {
		return ""
	}
	m := f[0]
	if strings.HasSuffix(strings.ToLower(m), ".jar") {
		m = filepath.Base(m)
	}
	return clean(m)
}

// clean makes a value safe as a label: one line, no ',' or '=' (labels_key separators), bounded.
func clean(s string) string {
	s = strings.Map(func(r rune) rune {
		switch {
		case r == ',' || r == '=':
			return '_'
		case r < 0x20 || r == 0x7f:
			return -1
		}
		return r
	}, strings.TrimSpace(s))
	if len(s) > maxNameBytes {
		s = s[:maxNameBytes]
	}
	return s
}

// procEntry is one process of the host, grouped by the mount namespace that decides what its /tmp is.
type procEntry struct {
	pid int
	ns  string
}

// readJVMs finds every JVM on the host, containers included, and reads its counters. containers names a JVM after the
// Docker container it runs in. A JVM that cannot be read is skipped; the error is returned only when JVMs were found
// and none could be read, so a permission problem is reported once instead of passing as "no JVMs".
func readJVMs(procRoot string, containers []dockerContainer) ([]jvmSample, error) {
	boot, err := readBootTime(procRoot)
	if err != nil {
		boot = time.Time{}
	}
	procs, err := listProcesses(procRoot)
	if err != nil {
		return nil, err
	}
	byNS := map[string][]int{}
	var nsOrder []string
	for _, p := range procs {
		if _, seen := byNS[p.ns]; !seen {
			nsOrder = append(nsOrder, p.ns)
		}
		byNS[p.ns] = append(byNS[p.ns], p.pid)
	}
	containerOf := map[string]string{}
	for _, c := range containers {
		if c.Pid <= 0 || c.Name == "" {
			continue
		}
		if ns, err := os.Readlink(filepath.Join(procRoot, strconv.Itoa(c.Pid), "ns", "mnt")); err == nil {
			containerOf[ns] = strings.TrimPrefix(c.Name, "/")
		}
	}

	var out []jvmSample
	var lastErr error
	found := 0
	for _, ns := range nsOrder {
		pids := byNS[ns]
		files, _ := filepath.Glob(filepath.Join(procRoot, strconv.Itoa(pids[0]), "root", "tmp", "hsperfdata_*", "*"))
		if len(files) == 0 {
			continue
		}
		nsPIDs := map[int]int{} // pid inside the namespace -> host pid, read once per namespace
		read := false
		resolve := func(inner int) int {
			if !read {
				read = true
				for _, pid := range pids {
					if in, ok := innerPID(procRoot, pid); ok {
						nsPIDs[in] = pid
					}
				}
			}
			return nsPIDs[inner]
		}
		for _, f := range files {
			inner, err := strconv.Atoi(filepath.Base(f))
			if err != nil || inner <= 0 {
				continue
			}
			pid := resolve(inner)
			if pid == 0 {
				continue // a file left behind by a JVM that is gone
			}
			found++
			b, err := os.ReadFile(f)
			if err != nil {
				lastErr = err
				continue
			}
			counters, err := parsePerfData(b)
			if err != nil {
				if !errors.Is(err, errPerfNotReady) {
					lastErr = err
				}
				continue
			}
			s, ok := jvmFromCounters(counters)
			if !ok {
				continue
			}
			if !boot.IsZero() && !s.Start.IsZero() {
				if started, ok := processStart(procRoot, pid, boot); ok {
					if d := s.Start.Sub(started); d > jvmStartTolerance || d < -jvmStartTolerance {
						continue // the pid was reused: these counters are an old JVM's
					}
				}
			}
			s.PID = pid
			s.Container = clean(containerOf[ns])
			out = append(out, s)
			if len(out) >= maxJVMs {
				break
			}
		}
		if len(out) >= maxJVMs {
			break
		}
	}
	if len(out) == 0 && found > 0 && lastErr != nil {
		return nil, lastErr
	}
	nameJVMs(out)
	return out, nil
}

// nameJVMs gives each JVM its label: the container's name, else the main class or jar, made unique on the host with
// the pid when two would share one.
func nameJVMs(js []jvmSample) {
	for i := range js {
		switch {
		case js[i].Container != "":
			js[i].Name = js[i].Container
		case js[i].Main != "":
			js[i].Name = js[i].Main
		default:
			js[i].Name = "java"
		}
	}
	count := map[string]int{}
	for _, j := range js {
		count[j.Name]++
	}
	for i := range js {
		if count[js[i].Name] > 1 {
			js[i].Name = clean(js[i].Name + " (pid " + strconv.Itoa(js[i].PID) + ")")
		}
	}
	sort.Slice(js, func(a, b int) bool { return js[a].Name < js[b].Name })
}

// listProcesses lists the host's processes with their mount namespace. Processes whose namespace cannot be read
// (gone, or not permitted) are left out.
func listProcesses(procRoot string) ([]procEntry, error) {
	entries, err := os.ReadDir(procRoot)
	if err != nil {
		return nil, err
	}
	var out []procEntry
	for _, e := range entries {
		pid, err := strconv.Atoi(e.Name())
		if err != nil || pid <= 0 {
			continue
		}
		ns, err := os.Readlink(filepath.Join(procRoot, e.Name(), "ns", "mnt"))
		if err != nil {
			continue
		}
		out = append(out, procEntry{pid: pid, ns: ns})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].pid < out[j].pid })
	return out, nil
}

// innerPID is the process's pid inside its own pid namespace (the last NSpid value), which names its hsperfdata file.
func innerPID(procRoot string, pid int) (int, bool) {
	b, err := os.ReadFile(filepath.Join(procRoot, strconv.Itoa(pid), "status"))
	if err != nil {
		return 0, false
	}
	for _, line := range strings.Split(string(b), "\n") {
		if v, ok := strings.CutPrefix(line, "NSpid:"); ok {
			f := strings.Fields(v)
			if len(f) == 0 {
				return 0, false
			}
			n, err := strconv.Atoi(f[len(f)-1])
			return n, err == nil
		}
	}
	return pid, true // kernels before 4.1 have no NSpid: no pid namespaces in use
}

// processStart is when the process started, from /proc/<pid>/stat (field 22, in clock ticks since boot).
func processStart(procRoot string, pid int, boot time.Time) (time.Time, bool) {
	b, err := os.ReadFile(filepath.Join(procRoot, strconv.Itoa(pid), "stat"))
	if err != nil {
		return time.Time{}, false
	}
	s := string(b)
	i := strings.LastIndexByte(s, ')') // the command name may contain spaces and brackets
	if i < 0 {
		return time.Time{}, false
	}
	f := strings.Fields(s[i+1:])
	// Fields after the name start at field 3 (state); starttime is field 22.
	if len(f) < 20 {
		return time.Time{}, false
	}
	ticks, err := strconv.ParseInt(f[19], 10, 64)
	if err != nil {
		return time.Time{}, false
	}
	return boot.Add(time.Duration(ticks) * time.Second / userHZ), true
}

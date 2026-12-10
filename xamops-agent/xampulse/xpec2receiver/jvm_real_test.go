package xpec2receiver

import (
	"os"
	"strings"
	"testing"
)

// TestRealHsperfdataFiles reads hsperfdata files of real JVMs, listed in XP_HSPERFDATA_FILES (colon-separated), as a
// check of the parser against a JDK rather than against this package's own idea of the format. Skipped otherwise.
func TestRealHsperfdataFiles(t *testing.T) {
	list := os.Getenv("XP_HSPERFDATA_FILES")
	if list == "" {
		t.Skip("set XP_HSPERFDATA_FILES to real hsperfdata files to run")
	}
	for _, f := range strings.Split(list, ":") {
		b, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		c, err := parsePerfData(b)
		if err != nil {
			t.Fatalf("%s: %v", f, err)
		}
		s, ok := jvmFromCounters(c)
		if !ok || !s.HaveHeap || s.HeapMax <= 0 || len(s.Collectors) == 0 || !s.HaveThreads {
			t.Fatalf("%s: incomplete sample %+v", f, s)
		}
		t.Logf("%s: %d counters; java %s (%s); main %q; start %v", f, len(c), s.Version, s.VM, s.Main, s.Start)
		t.Logf("  heap used %v MiB of max %.0f MiB (committed %.0f MiB), util %.3f; metaspace %.1f MiB",
			mibs(s.HeapUsed), s.HeapMax/(1<<20), s.HeapCommitted/(1<<20), s.HeapUtilization(), s.MetaspaceUsed/(1<<20))
		for _, col := range s.Collectors {
			t.Logf("  collector %q: %v collections, %.3f s", col.Name, col.Count, col.Seconds)
		}
		t.Logf("  safepoint %.3f s; threads live %v daemon %v", s.SafepointSeconds, s.ThreadsLive, s.ThreadsDaemon)
	}
}

func mibs(m map[string]float64) map[string]float64 {
	out := map[string]float64{}
	for k, v := range m {
		out[k] = float64(int64(v/(1<<20)*10)) / 10
	}
	return out
}

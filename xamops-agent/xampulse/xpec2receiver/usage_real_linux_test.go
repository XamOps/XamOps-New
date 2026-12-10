//go:build linux

package xpec2receiver

import (
	"context"
	"os"
	"testing"
	"time"
)

// TestRealUsage reads this machine's memory split, its memory owners and its disk usage. It is off by default; run it
// on a Linux host or in a container with a data filesystem mounted (the container's own root is an overlay, which is
// never measured):
//
//	GOOS=linux go test -c -o xpec2.test && docker run --rm -v xpdata:/data -v $PWD:/t -e XP_REAL_USAGE=1 alpine /t/xpec2.test -test.run TestRealUsage -test.v
func TestRealUsage(t *testing.T) {
	if os.Getenv("XP_REAL_USAGE") == "" {
		t.Skip("set XP_REAL_USAGE=1 to run against this machine")
	}
	m, err := readMemory("/proc", nil)
	if err != nil {
		t.Fatal(err)
	}
	if !m.HaveRAM {
		t.Fatal("no RAM split")
	}
	sum := 0.0
	for _, k := range memoryKinds {
		t.Logf("memory %-12s %8.1f MiB", k, m.Kinds[k]/(1<<20))
		sum += m.Kinds[k]
	}
	mi, _ := readMeminfo("/proc")
	if sum != mi["MemTotal"] {
		t.Fatalf("kinds add up to %v, MemTotal is %v", sum, mi["MemTotal"])
	}
	t.Logf("swap used %.1f MiB free %.1f MiB (have %v)", m.SwapUsed/(1<<20), m.SwapFree/(1<<20), m.HaveSwap)
	if len(m.Owners) == 0 {
		t.Fatal("no memory owners: this test's own process holds memory")
	}
	for _, o := range m.Owners {
		t.Logf("owner %-20s %-9s resident %8.1f MiB swap %6.1f MiB", o.Name, o.Type, o.Resident/(1<<20), o.Swap/(1<<20))
	}

	env := diskEnv{procRoot: "/proc", lstat: lstatEntry, now: time.Now, sleep: sleepContext, maxEntries: diskMaxEntries, maxDuration: time.Minute}
	r := scanDisk(context.Background(), env)
	if r.Err != nil {
		t.Fatal(r.Err)
	}
	for _, mu := range r.Mounts {
		t.Logf("filesystem %s: %.1f MiB measured in %.2fs (complete %v)", mu.Point, mu.Bytes/(1<<20), mu.Seconds, mu.Complete)
		for _, e := range mu.Entries {
			t.Logf("  %-5s %8.1f MiB %s", e.Kind, e.Bytes/(1<<20), e.Path)
		}
	}
}

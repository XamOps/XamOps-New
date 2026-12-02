//go:build linux

package xampulse

import (
	"context"
	"errors"
	"net"
	"os"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

// A real lookup on a real kernel: the filter passes the answer and the name lands in the store. Needs root or
// CAP_NET_RAW and a resolver; skipped otherwise (run it in a container: see the plan, 7f).
func TestWatchDNSSeesARealLookup(t *testing.T) {
	if os.Getenv("XP_DNS_LIVE") == "" {
		t.Skip("set XP_DNS_LIVE=1 to read real DNS answers")
	}
	names := NewDNSNames()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	done := make(chan error, 1)
	go func() { done <- WatchDNS(ctx, names) }()
	time.Sleep(300 * time.Millisecond)
	select {
	case err := <-done:
		if errors.Is(err, unix.EPERM) {
			t.Skip("no CAP_NET_RAW here")
		}
		t.Fatal(err)
	default:
	}
	r := &net.Resolver{PreferGo: true} // a UDP query from this process, as an app's would be
	for _, host := range []string{"example.com", "management.azure.com"} {
		if _, err := r.LookupHost(context.Background(), host); err != nil {
			t.Skipf("no resolver: %v", err)
		}
	}
	deadline := time.Now().Add(3 * time.Second)
	var got []DNSName // Drain returns only what is new, so collect across polls
	seen := map[string]bool{}
	for time.Now().Before(deadline) {
		for _, n := range names.Drain() {
			got = append(got, n)
			seen[n.Name] = true
		}
		if seen["example.com"] && seen["management.azure.com"] {
			for _, n := range got {
				t.Logf("%s = %s", n.IP, n.Name)
				if strings.HasSuffix(n.Name, ".arpa") || net.ParseIP(n.IP) == nil {
					t.Fatalf("bad pair %+v", n)
				}
			}
			return
		}
		time.Sleep(100 * time.Millisecond)
	}
	t.Fatalf("the answers were not seen; got %+v", got)
}

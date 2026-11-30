package xampulse

import (
	"bytes"
	"context"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

func freePort(t *testing.T) string {
	t.Helper()
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	_, port, _ := net.SplitHostPort(l.Addr().String())
	return port
}

func waitUntil(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for i := 0; i < 200; i++ {
		if ok() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func TestTraceBridgeForwardsTraceExportsFromContainersToTheCollector(t *testing.T) {
	var mu sync.Mutex
	var got []byte
	var ctype, cenc string
	collector := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/traces" {
			t.Errorf("collector got %s", r.URL.Path)
		}
		b, _ := io.ReadAll(r.Body)
		mu.Lock()
		got, ctype, cenc = b, r.Header.Get("Content-Type"), r.Header.Get("Content-Encoding")
		mu.Unlock()
		w.Header().Set("Content-Type", "application/x-protobuf")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("ok"))
	}))
	defer collector.Close()

	port := freePort(t)
	addrs := []string{"127.0.0.1"}
	var amu sync.Mutex
	b := &TraceBridge{Target: strings.TrimPrefix(collector.URL, "http://"), Port: port, Interval: 20 * time.Millisecond,
		Addrs: func() []string { amu.Lock(); defer amu.Unlock(); return append([]string(nil), addrs...) }}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() { b.Run(ctx); close(done) }()
	waitUntil(t, "the bridge to listen", func() bool { return len(b.Listening()) == 1 })
	url := "http://127.0.0.1:" + port

	req, _ := http.NewRequest(http.MethodPost, url+"/v1/traces", bytes.NewReader([]byte("spans")))
	req.Header.Set("Content-Type", "application/x-protobuf")
	req.Header.Set("Content-Encoding", "gzip")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	mu.Lock()
	if resp.StatusCode != 200 || string(body) != "ok" || string(got) != "spans" || ctype != "application/x-protobuf" || cenc != "gzip" {
		t.Errorf("forwarded: status %d body %q, collector got %q (%s, %s)", resp.StatusCode, body, got, ctype, cenc)
	}
	mu.Unlock()

	// Only trace exports: metrics and logs from apps have no pipeline here.
	for _, c := range []struct {
		method, path string
		want         int
	}{{http.MethodPost, "/v1/metrics", 404}, {http.MethodPost, "/v1/logs", 404}, {http.MethodGet, "/v1/traces", 405}} {
		r, _ := http.NewRequest(c.method, url+c.path, nil)
		resp, err := http.DefaultClient.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != c.want {
			t.Errorf("%s %s: %d, want %d", c.method, c.path, resp.StatusCode, c.want)
		}
	}
	big, _ := http.Post(url+"/v1/traces", "application/x-protobuf", bytes.NewReader(make([]byte, traceBodyLimit+1)))
	if big.StatusCode != http.StatusRequestEntityTooLarge {
		t.Errorf("an export over the limit: %d", big.StatusCode)
	}
	big.Body.Close()

	// A bridge that goes away (its network was removed) stops being listened on.
	amu.Lock()
	addrs = nil
	amu.Unlock()
	waitUntil(t, "the bridge to close", func() bool { return len(b.Listening()) == 0 })
	if _, err := http.Post(url+"/v1/traces", "application/x-protobuf", bytes.NewReader(nil)); err == nil {
		t.Error("a removed bridge address must not accept connections")
	}
	cancel()
	<-done
}

func TestTraceBridgeSaysUnavailableWhileTheCollectorRestarts(t *testing.T) {
	port := freePort(t)
	b := &TraceBridge{Target: "127.0.0.1:" + freePort(t), Port: port, Interval: time.Hour, Addrs: func() []string { return []string{"127.0.0.1"} }}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go b.Run(ctx)
	waitUntil(t, "the bridge to listen", func() bool { return len(b.Listening()) == 1 })
	resp, err := http.Post("http://127.0.0.1:"+port+"/v1/traces", "application/x-protobuf", bytes.NewReader([]byte("x")))
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Errorf("collector down: %d, want 503 (the SDK retries it)", resp.StatusCode)
	}
}

func TestPortsFreeSeesAPortAnotherProgramHolds(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	if portsFree(l.Addr().String()) {
		t.Error("a held port is not free")
	}
	if !portsFree("127.0.0.1:" + freePort(t)) {
		t.Error("an unused port is free")
	}
}

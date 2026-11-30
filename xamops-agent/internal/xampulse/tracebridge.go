package xampulse

import (
	"context"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"
)

// OTLPReceiverType is the OpenTelemetry OTLP receiver; application traces need it.
const OTLPReceiverType = "otlp"

// Where the collector receives application traces. Loopback only: see TraceBridge for containers.
const (
	TraceGRPCAddr = "127.0.0.1:4317"
	TraceHTTPAddr = "127.0.0.1:4318"
	// TraceBridgePort is where containers send traces: http://<docker bridge address>:4318, for example
	// http://172.17.0.1:4318 or http://host.docker.internal:4318 with extra_hosts host-gateway.
	TraceBridgePort = "4318"
	// traceBodyLimit bounds one export; the OpenTelemetry SDKs send far smaller batches.
	traceBodyLimit = 8 << 20
)

// portsFree reports whether every address can be listened on now (nothing else holds it).
func portsFree(addrs ...string) bool {
	for _, a := range addrs {
		l, err := net.Listen("tcp", a)
		if err != nil {
			return false
		}
		_ = l.Close()
	}
	return true
}

// TraceBridge lets containers send traces to the collector. Containers cannot reach the host's loopback, and the
// collector cannot listen on a Docker bridge address that may not exist yet (it would refuse to start, taking metrics
// and logs down with it), so the agent listens on each Docker bridge address itself, forwards OTLP/HTTP trace exports
// to the collector on loopback, and checks for bridges that appeared or went away every Interval. Only
// POST /v1/traces is accepted.
type TraceBridge struct {
	Target   string        // the collector's OTLP/HTTP receiver, host:port
	Interval time.Duration // how often bridges are looked for (default 30 s)
	// Addrs lists the bridge addresses to listen on (default: IPv4 addresses of docker0 and br-* interfaces).
	Addrs func() []string
	// Port is where the bridge listens on each address (default TraceBridgePort).
	Port string

	mu      sync.Mutex
	servers map[string]*http.Server
	client  *http.Client
}

// Run listens until ctx ends.
func (b *TraceBridge) Run(ctx context.Context) {
	if b.Interval <= 0 {
		b.Interval = 30 * time.Second
	}
	if b.Addrs == nil {
		b.Addrs = dockerBridgeAddrs
	}
	if b.Port == "" {
		b.Port = TraceBridgePort
	}
	b.client = &http.Client{Timeout: 30 * time.Second}
	b.servers = map[string]*http.Server{}
	t := time.NewTicker(b.Interval)
	defer t.Stop()
	for {
		b.sync()
		select {
		case <-ctx.Done():
			b.mu.Lock()
			for _, s := range b.servers {
				_ = s.Close()
			}
			b.servers = map[string]*http.Server{}
			b.mu.Unlock()
			return
		case <-t.C:
		}
	}
}

// Listening returns the addresses the bridge listens on now, sorted.
func (b *TraceBridge) Listening() []string {
	b.mu.Lock()
	defer b.mu.Unlock()
	out := make([]string, 0, len(b.servers))
	for a := range b.servers {
		out = append(out, a)
	}
	sort.Strings(out)
	return out
}

func (b *TraceBridge) sync() {
	want := map[string]bool{}
	for _, ip := range b.Addrs() {
		want[net.JoinHostPort(ip, b.Port)] = true
	}
	b.mu.Lock()
	defer b.mu.Unlock()
	for addr, s := range b.servers {
		if !want[addr] {
			_ = s.Close()
			delete(b.servers, addr)
		}
	}
	for addr := range want {
		if _, ok := b.servers[addr]; ok {
			continue
		}
		l, err := net.Listen("tcp", addr)
		if err != nil {
			continue // taken or not ready yet: tried again next time
		}
		s := &http.Server{Handler: http.HandlerFunc(b.forward), ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 30 * time.Second}
		b.servers[addr] = s
		go func(addr string) {
			if err := s.Serve(l); err != nil && !errors.Is(err, http.ErrServerClosed) {
				log.Printf("xampulse: trace bridge %s: %v", addr, err)
			}
		}(addr)
	}
}

func (b *TraceBridge) forward(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/v1/traces" {
		http.Error(w, "only traces are accepted here (POST /v1/traces)", http.StatusNotFound)
		return
	}
	if r.Method != http.MethodPost {
		w.Header().Set("Allow", http.MethodPost)
		http.Error(w, "POST only", http.StatusMethodNotAllowed)
		return
	}
	body := http.MaxBytesReader(w, r.Body, traceBodyLimit)
	req, err := http.NewRequestWithContext(r.Context(), http.MethodPost, "http://"+b.Target+"/v1/traces", body)
	if err != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	for _, h := range []string{"Content-Type", "Content-Encoding"} {
		if v := r.Header.Get(h); v != "" {
			req.Header.Set(h, v)
		}
	}
	resp, err := b.client.Do(req)
	if err != nil {
		var tooBig *http.MaxBytesError
		if errors.As(err, &tooBig) {
			http.Error(w, "export too large", http.StatusRequestEntityTooLarge)
			return
		}
		// The collector is restarting: the SDK retries a 503.
		http.Error(w, "collector unavailable", http.StatusServiceUnavailable)
		return
	}
	defer resp.Body.Close()
	for _, h := range []string{"Content-Type", "Retry-After"} {
		if v := resp.Header.Get(h); v != "" {
			w.Header().Set(h, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, io.LimitReader(resp.Body, 1<<20))
}

// dockerBridgeAddrs lists the IPv4 addresses of Docker's bridges on this host: docker0 (the default network, also
// what host.docker.internal resolves to with extra_hosts host-gateway) and br-* (compose and user-defined networks).
func dockerBridgeAddrs() []string {
	ifs, err := net.Interfaces()
	if err != nil {
		return nil
	}
	var out []string
	for _, i := range ifs {
		if i.Name != "docker0" && !strings.HasPrefix(i.Name, "br-") || i.Flags&net.FlagUp == 0 {
			continue
		}
		addrs, err := i.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			if n, ok := a.(*net.IPNet); ok && n.IP.To4() != nil {
				out = append(out, n.IP.String())
			}
		}
	}
	return out
}

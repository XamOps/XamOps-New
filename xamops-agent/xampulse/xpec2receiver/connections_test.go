package xpec2receiver

import (
	"context"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"go.uber.org/zap"
)

const tcpHeader = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"

// row is one /proc/net/tcp line: addresses as a.b.c.d:port, state 01 established or 0A listen.
func row(t *testing.T, local, remote, state, inode string) string {
	t.Helper()
	hex := func(ap string) string {
		h, p, _ := strings.Cut(ap, ":")
		parts := strings.Split(h, ".")
		b := make([]string, 4)
		for i, x := range parts {
			n, _ := strconv.Atoi(x)
			b[3-i] = strings.ToUpper(strconv.FormatInt(int64(n)|0x100, 16)[1:])
		}
		port, _ := strconv.Atoi(p)
		return strings.Join(b, "") + ":" + strings.ToUpper(strconv.FormatInt(int64(port)|0x10000, 16)[1:])
	}
	return "   0: " + hex(local) + " " + hex(remote) + " " + state + " 00000000:00000000 00:00000000 00000000     0        0 " + inode + " 1 0000000000000000 20 4 30 10 -1\n"
}

type fakeProc struct {
	t    *testing.T
	root string
}

func (f fakeProc) write(rel, body string) {
	p := filepath.Join(f.root, rel)
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		f.t.Fatal(err)
	}
	if err := os.WriteFile(p, []byte(body), 0o644); err != nil {
		f.t.Fatal(err)
	}
}

func (f fakeProc) link(rel, target string) {
	p := filepath.Join(f.root, rel)
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		f.t.Fatal(err)
	}
	if err := os.Symlink(target, p); err != nil {
		f.t.Fatal(err)
	}
}

// process adds /proc/<pid> with its name, network namespace and the socket inodes it holds.
func (f fakeProc) process(pid int, comm, netns string, inodes ...string) {
	d := strconv.Itoa(pid)
	f.write(d+"/comm", comm+"\n")
	f.link(d+"/ns/net", "net:["+netns+"]")
	f.link(d+"/fd/0", "/dev/null")
	for i, ino := range inodes {
		f.link(d+"/fd/"+strconv.Itoa(i+3), "socket:["+ino+"]")
	}
}

// A host with java talking to a local PostgreSQL over loopback and to a Redis on another instance, sshd taking a
// login from the VPC, curl calling the internet, and two containers in their own namespaces talking to each other.
func estate(t *testing.T) string {
	f := fakeProc{t: t, root: t.TempDir()}
	f.write("net/tcp", tcpHeader+
		row(t, "0.0.0.0:22", "0.0.0.0:0", "0A", "10")+
		row(t, "127.0.0.1:5432", "0.0.0.0:0", "0A", "11")+
		row(t, "10.0.1.5:22", "10.0.9.9:51000", "01", "12")+
		row(t, "127.0.0.1:40000", "127.0.0.1:5432", "01", "13")+
		row(t, "127.0.0.1:5432", "127.0.0.1:40000", "01", "14")+
		row(t, "10.0.1.5:41000", "10.0.2.7:6379", "01", "15")+
		row(t, "10.0.1.5:41001", "10.0.2.7:6379", "01", "16")+
		row(t, "10.0.1.5:42000", "52.95.1.1:443", "01", "17"))
	f.link("self/ns/net", "net:[1]")
	f.process(100, "java", "1", "13", "15", "16")
	f.process(200, "postgres", "1", "11", "14")
	f.process(300, "sshd", "1", "10", "12")
	f.process(400, "curl", "1", "17")
	// Containers: redis-server listens in namespace 2; node in namespace 3 connects to it over the Docker bridge.
	f.process(500, "redis-server", "2", "20", "21")
	f.write("500/net/tcp", tcpHeader+row(t, "0.0.0.0:6379", "0.0.0.0:0", "0A", "20")+row(t, "172.17.0.2:6379", "172.17.0.3:50000", "01", "21"))
	f.process(600, "node", "3", "31")
	f.write("600/net/tcp", tcpHeader+row(t, "172.17.0.3:50000", "172.17.0.2:6379", "01", "31"))
	f.process(601, "node", "3") // a second process in the same namespace: its table is not read twice
	return f.root
}

func TestConnectionsPerProcessAndPeerAcrossNamespaces(t *testing.T) {
	conns, owners, err := readConnections(estate(t), nil)
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, c := range conns {
		got = append(got, c.Direction+" "+c.Process+" "+c.PeerAddress+":"+strconv.Itoa(c.Port)+" "+c.PeerProcess+" x"+strconv.Itoa(c.Count))
	}
	want := []string{
		"out java 10.0.2.7:6379  x2",          // two connections to the same peer and port are one series
		"in sshd 10.0.9.9:22  x1",             // a VPC address connected to a port sshd listens on
		"out curl public:443  x1",             // an internet address is never stored
		"out java local:5432 postgres x1",     // loopback: the other end is named, and counted once (not again as postgres "in")
		"out node local:6379 redis-server x1", // container to container over the bridge, from two namespaces
	}
	if strings.Join(got, "\n") != strings.Join(want, "\n") {
		t.Fatalf("connections:\n%s\nwant:\n%s", strings.Join(got, "\n"), strings.Join(want, "\n"))
	}
	if owners["11"] != "postgres" || owners["10"] != "sshd" {
		t.Fatalf("listening sockets are named by their process: %v", owners)
	}
}

func TestConnectionsAndNamedListenersInTheScrape(t *testing.T) {
	root := estate(t)
	cfg := defaultConfig()
	cfg.ProcRoot = root
	cfg.PSI, cfg.ENA, cfg.IMDS, cfg.Kernel = false, false, false, false
	cfg.DockerEndpoint = "" // not this machine's Docker
	src := defaultSources(cfg)
	s := newEC2Scraper(cfg, zap.NewNop(), src)
	md, err := s.scrape(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	ms := md.ResourceMetrics().At(0).ScopeMetrics().At(0).Metrics()
	byName := map[string]int{}
	listeningProcs := map[string]string{}
	for i := 0; i < ms.Len(); i++ {
		m := ms.At(i)
		byName[m.Name()] = m.Gauge().DataPoints().Len()
		if m.Name() == MetricListening {
			for j := 0; j < m.Gauge().DataPoints().Len(); j++ {
				a := m.Gauge().DataPoints().At(j).Attributes()
				port, _ := a.Get("port")
				if p, ok := a.Get("process"); ok {
					listeningProcs[port.Str()] = p.Str()
				}
			}
		}
	}
	if byName[MetricConnections] != 5 {
		t.Fatalf("want 5 connection series, got %v", byName)
	}
	if listeningProcs["22"] != "sshd" || listeningProcs["5432"] != "postgres" {
		t.Fatalf("listening sockets name their process: %v", listeningProcs)
	}
}

func TestPublicAddressesAreOnlyThoseOutsidePrivateRanges(t *testing.T) {
	for ip, want := range map[string]bool{"10.1.2.3": false, "172.31.0.9": false, "192.168.1.1": false, "100.64.3.4": false,
		"127.0.0.1": false, "169.254.169.254": false, "fd00::1": false, "52.95.1.1": true, "8.8.8.8": true, "2600:1f18::1": true} {
		if got := public(netIP(t, ip)); got != want {
			t.Errorf("public(%s) = %v, want %v", ip, got, want)
		}
	}
}

func netIP(t *testing.T, s string) net.IP {
	t.Helper()
	ip := net.ParseIP(s)
	if ip == nil {
		t.Fatalf("bad ip %q", s)
	}
	return ip
}

// UAT before CAP_SYS_PTRACE: no process owns any socket we can read, and no namespace link is readable. Docker still
// names the containers: billops' own table is read through its pid, and redis (whose table is not readable) is
// named from its address on the bridge.
func TestContainersAreNamedFromDockerWithoutReadingOtherProcesses(t *testing.T) {
	f := fakeProc{t: t, root: t.TempDir()}
	f.write("net/tcp", tcpHeader+
		row(t, "0.0.0.0:5432", "0.0.0.0:0", "0A", "50")+
		row(t, "192.168.176.1:5432", "192.168.176.5:40000", "01", "51")+
		row(t, "192.168.176.1:5432", "192.168.176.6:40001", "01", "52"))
	f.write("700/comm", "node\n")
	f.write("700/net/tcp", tcpHeader+row(t, "192.168.176.5:40000", "192.168.176.1:5432", "01", "71"))
	f.write("800/comm", "redis-server\n")
	containers := []dockerContainer{{Name: "billops", Pid: 700, IPs: []string{"192.168.176.5"}}, {Name: "redis", Pid: 800, IPs: []string{"192.168.176.6"}}}
	conns, _, err := readConnections(f.root, containers)
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, c := range conns {
		got = append(got, c.Direction+" ["+c.Container+"] "+c.Process+" "+c.PeerAddress+":"+strconv.Itoa(c.Port)+" ["+c.PeerContainer+"] "+c.PeerProcess)
	}
	want := []string{
		"in []  local:5432 [redis] ",    // redis' side is not readable: kept from the host's side, named by its address
		"out [billops]  local:5432 [] ", // billops opened it; the host's side is the same connection, counted once
	}
	if strings.Join(got, "\n") != strings.Join(want, "\n") {
		t.Fatalf("connections:\n%s\nwant:\n%s", strings.Join(got, "\n"), strings.Join(want, "\n"))
	}
}

func TestDockerClientListsContainersWithTheirPidAndAddresses(t *testing.T) {
	dir, err := os.MkdirTemp("/tmp", "xpd") // unix socket paths must stay short
	if err != nil {
		t.Fatal(err)
	}
	defer os.RemoveAll(dir)
	sock := filepath.Join(dir, "d.sock")
	ln, err := net.Listen("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	calls := 0
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		switch r.URL.Path {
		case "/containers/json":
			_, _ = w.Write([]byte(`[{"Id":"abc","Names":["/billops"],"NetworkSettings":{"Networks":{"app":{"IPAddress":"192.168.176.5"}}}},
				{"Id":"gone","Names":["/old"],"NetworkSettings":{"Networks":{}}}]`))
		case "/containers/abc/json":
			_, _ = w.Write([]byte(`{"State":{"Pid":700}}`))
		default:
			http.NotFound(w, r)
		}
	})}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()

	now := time.Date(2026, 11, 25, 10, 0, 0, 0, time.UTC)
	d := newDockerClient("unix://" + sock)
	d.now = func() time.Time { return now }
	got := d.containers()
	if len(got) != 1 || got[0].Name != "billops" || got[0].Pid != 700 || len(got[0].IPs) != 1 || got[0].IPs[0] != "192.168.176.5" {
		t.Fatalf("containers: %+v", got)
	}
	n := calls
	d.containers()
	if calls != n {
		t.Fatal("listed again within the minute")
	}
	if newDockerClient("") != nil || newDockerClient("tcp://x") != nil {
		t.Fatal("only a unix socket is used")
	}
	if (*dockerClient)(nil).containers() != nil {
		t.Fatal("a nil client lists nothing")
	}
}

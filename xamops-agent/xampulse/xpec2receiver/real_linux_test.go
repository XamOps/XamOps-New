//go:build linux

package xpec2receiver

import (
	"net"
	"os"
	"testing"
)

// TestRealKernel exercises the SIOCETHTOOL structs and /proc/pressure against a real Linux kernel. It is off by
// default; run it on a Linux host or container with XP_REAL_ETHTOOL set to a driver name present there, for example
// "veth" in a Docker container or "ena" on an EC2 instance:
//
//	GOOS=linux go test -c -o xpec2.test && XP_REAL_ETHTOOL=veth ./xpec2.test -test.run TestRealKernel -test.v
func TestRealKernel(t *testing.T) {
	driver := os.Getenv("XP_REAL_ETHTOOL")
	if driver == "" {
		t.Skip("set XP_REAL_ETHTOOL=<driver> to run against this kernel")
	}
	nics, err := linuxStats([]string{driver})
	if err != nil {
		t.Fatalf("ethtool: %v", err)
	}
	if len(nics) == 0 {
		t.Fatalf("no interface with driver %q", driver)
	}
	for _, n := range nics {
		if len(n.Stats) == 0 {
			t.Fatalf("%s (%s): ethtool returned no statistics", n.Device, n.Driver)
		}
		t.Logf("%s driver=%s stats=%d", n.Device, n.Driver, len(n.Stats))
		for name, v := range n.Stats {
			if name == "" {
				t.Fatalf("%s: empty statistic name (string table misread)", n.Device)
			}
			t.Logf("  %s=%d", name, v)
		}
	}
	psi, err := readPSI("/proc")
	t.Logf("psi: %+v err=%v", psi, err)
	if err == nil && len(psi) == 0 {
		t.Fatal("PSI present but nothing parsed")
	}
	if bt, err := readBootTime("/proc"); err != nil || bt.IsZero() {
		t.Fatalf("boot time: %v %v", bt, err)
	}
}

// TestRealKernelListening opens real listeners and finds them in this kernel's /proc/net tables, with the right
// address class. Runs on any Linux (no privileges needed).
func TestRealKernelListening(t *testing.T) {
	lo, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer lo.Close()
	all, err := net.Listen("tcp", ":0")
	if err != nil {
		t.Fatal(err)
	}
	defer all.Close()
	socks, err := readListening("/proc")
	if err != nil {
		t.Fatal(err)
	}
	want := map[int]string{lo.Addr().(*net.TCPAddr).Port: "loopback", all.Addr().(*net.TCPAddr).Port: "all"}
	for _, s := range socks {
		if bind, ok := want[s.Port]; ok && s.Protocol == "tcp" {
			if s.Bind != bind {
				t.Fatalf("port %d: bind %s, want %s (%+v)", s.Port, s.Bind, bind, s)
			}
			delete(want, s.Port)
		}
	}
	if len(want) != 0 {
		t.Fatalf("not found in /proc/net: %v; read %+v", want, socks)
	}
}

// TestRealKernelLimits reads the OS-limit sources from this machine's /proc (Throttle Radar checks 9 to 12). Off by
// default like TestRealKernel; run with XP_REAL_PROC=1 on Linux (as root to see every process's open files):
//
//	GOOS=linux go test -c -o xpec2.test && XP_REAL_PROC=1 ./xpec2.test -test.run TestRealKernelLimits -test.v
func TestRealKernelLimits(t *testing.T) {
	if os.Getenv("XP_REAL_PROC") == "" {
		t.Skip("set XP_REAL_PROC=1 to read this kernel's /proc")
	}
	k, err := readKernel("/proc", true)
	if err != nil {
		t.Fatalf("kernel: %v", err)
	}
	if !k.HaveFiles || k.FileMax <= 0 || k.FilesAllocated <= 0 {
		t.Fatalf("file-nr: %+v", k)
	}
	if !k.HavePorts || k.PortsRange <= 0 {
		t.Fatalf("local ports: %+v", k)
	}
	if !k.HaveTCP || !k.HaveListen {
		t.Fatalf("snmp / netstat: %+v", k)
	}
	t.Logf("files %v of %v; local ports %v of %v; tcp out %v retrans %v; listen overflows %v drops %v; processes near limit %d",
		k.FilesAllocated, k.FileMax, k.PortsUsed, k.PortsRange, k.OutSegs, k.RetransSegs, k.ListenOverflows, k.ListenDrops, len(k.Processes))
}

// TestRealConnections opens a real loopback connection to itself and finds it in this kernel's tables as one
// "out" connection to a local peer, both ends named after this process. Runs on any Linux (a process can always
// read its own /proc/<pid>/fd):
//
//	GOOS=linux go test -c -o xpec2.test && ./xpec2.test -test.run TestRealConnections -test.v
func TestRealConnections(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	accepted := make(chan net.Conn, 1)
	go func() {
		c, err := ln.Accept()
		if err == nil {
			accepted <- c
		}
	}()
	client, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	server := <-accepted
	defer server.Close()

	conns, owners, err := readConnections("/proc", nil)
	if err != nil {
		t.Fatal(err)
	}
	self, _ := os.ReadFile("/proc/self/comm")
	name := string(self[:len(self)-1])
	port := ln.Addr().(*net.TCPAddr).Port
	found := false
	for _, c := range conns {
		if c.Port == port {
			if c.Direction != "out" || c.PeerAddress != PeerLocal || c.Process != name || c.PeerProcess != name || c.Count != 1 {
				t.Fatalf("loopback connection read as %+v (process %q)", c, name)
			}
			found = true
		}
	}
	if !found {
		t.Fatalf("connection to port %d not found in %d series", port, len(conns))
	}
	t.Logf("%d connection series, %d socket owners; process %q", len(conns), len(owners), name)
}

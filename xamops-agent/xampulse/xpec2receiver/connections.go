package xpec2receiver

import (
	"bufio"
	"io"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
)

// MetricConnections is the host's established TCP connections, counted per direction, process, peer and port: who
// this host talks to (the Infrastructure "Talks to" view and dependency map). See doc.go for the attributes.
const MetricConnections = "xp.net.connections"

// maxConnections bounds the series a host can produce, whatever runs on it; the busiest are kept.
const maxConnections = 300

// maxSocketFDs bounds how many file descriptors one scrape inspects, so a host with enormous fd tables cannot stall it.
const maxSocketFDs = 500_000

// PeerPublic and PeerLocal stand in for a peer address: any address outside private, loopback, link-local and
// carrier-grade NAT ranges is counted as "public" and never stored; a peer that is a process on this same host
// (loopback, or another container) is "local", with its process name.
const (
	PeerPublic = "public"
	PeerLocal  = "local"
)

type tcpSocket struct {
	Local, Remote         net.IP
	LocalPort, RemotePort int
	State                 string // 01 established, 0A listen
	Inode                 string
}

type connection struct {
	Direction   string // out: this host connected to the peer; in: the peer connected to a port this host listens on
	Process     string // the local process; empty when its owner could not be read
	PeerAddress string // an IP, PeerPublic or PeerLocal
	Port        int    // out: the peer's port; in: the local listening port
	PeerProcess string // the process at the other end when it runs on this host (PeerLocal)
	Container   string // the Docker container this side runs in; empty on the host itself
	// PeerContainer is the Docker container at the other end when it runs on this host (PeerLocal).
	PeerContainer string
	Count         int
}

// socketTable is one network namespace's TCP sockets, and the Docker container that namespace belongs to.
type socketTable struct {
	socks     []tcpSocket
	container string
}

// readConnections reads every network namespace's TCP table once (the agent's own from /proc/net, the others through
// one process in each, so connections inside containers are seen too), ties each socket to the process holding it
// (/proc/<pid>/fd, which needs CAP_SYS_PTRACE for other users' processes) and to its Docker container, and counts
// the established ones. It also returns the process of every socket inode, so listening sockets can be named.
// Without CAP_SYS_PTRACE processes and other namespaces cannot be read: containers are still named from Docker, by
// their address and by reading each container's table through its pid.
func readConnections(procRoot string, containers []dockerContainer) ([]connection, map[string]string, error) {
	owners, nsPid, selfNs := readSocketOwners(procRoot)
	nsName := map[string]string{}
	ipName := map[string]string{}
	var unlinked []dockerContainer // containers whose namespace could not be read through /proc/<pid>/ns/net
	for _, c := range containers {
		for _, ip := range c.IPs {
			if p := net.ParseIP(ip); p != nil {
				ipName[p.String()] = c.Name
			}
		}
		if c.Pid <= 0 {
			continue
		}
		if ns, err := os.Readlink(filepath.Join(procRoot, strconv.Itoa(c.Pid), "ns", "net")); err == nil {
			nsName[ns] = c.Name
			nsPid[ns] = c.Pid
		} else {
			unlinked = append(unlinked, c)
		}
	}
	host, err := readTCPTables(filepath.Join(procRoot, "net"))
	if err != nil {
		return nil, nil, err
	}
	tables := []socketTable{{socks: host, container: nsName[selfNs]}}
	nss := make([]string, 0, len(nsPid))
	for ns := range nsPid {
		nss = append(nss, ns)
	}
	sort.Strings(nss)
	for _, ns := range nss {
		if ns == selfNs {
			continue
		}
		if t, err := readTCPTables(filepath.Join(procRoot, strconv.Itoa(nsPid[ns]), "net")); err == nil {
			tables = append(tables, socketTable{socks: t, container: nsName[ns]})
		}
	}
	for _, c := range unlinked {
		if t, err := readTCPTables(filepath.Join(procRoot, strconv.Itoa(c.Pid), "net")); err == nil {
			tables = append(tables, socketTable{socks: t, container: c.Name})
		}
	}

	// Every established socket by its two ends, so a connection between two processes on this host is found from
	// either side; an inode seen in two tables (the same namespace read twice) counts once.
	byEnds := map[string]tcpSocket{}
	containerOf := map[string]string{} // socket inode -> its namespace's container
	seen := map[string]bool{}
	for _, t := range tables {
		for _, s := range t.socks {
			if s.State == "01" {
				byEnds[ends(s.Local, s.LocalPort, s.Remote, s.RemotePort)] = s
				if _, ok := containerOf[s.Inode]; !ok {
					containerOf[s.Inode] = t.container
				}
			}
		}
	}
	agg := map[connection]int{}
	for _, t := range tables {
		listening := map[string]bool{} // per namespace: "ip|port", with "*|port" for a wildcard bind
		for _, s := range t.socks {
			if s.State == "0A" {
				if s.Local.IsUnspecified() {
					listening["*|"+strconv.Itoa(s.LocalPort)] = true
				} else {
					listening[s.Local.String()+"|"+strconv.Itoa(s.LocalPort)] = true
				}
			}
		}
		for _, s := range t.socks {
			if s.State != "01" || (s.Inode != "" && s.Inode != "0" && seen[s.Inode]) {
				continue
			}
			seen[s.Inode] = true
			in := listening["*|"+strconv.Itoa(s.LocalPort)] || listening[s.Local.String()+"|"+strconv.Itoa(s.LocalPort)]
			c := connection{Direction: "out", Process: owners[s.Inode], Port: s.RemotePort, Container: t.container}
			if in {
				c.Direction, c.Port = "in", s.LocalPort
			}
			if peer, ok := byEnds[ends(s.Remote, s.RemotePort, s.Local, s.LocalPort)]; ok {
				if in {
					continue // the same connection is counted once, from the side that opened it
				}
				c.PeerAddress, c.PeerProcess, c.PeerContainer = PeerLocal, owners[peer.Inode], containerOf[peer.Inode]
			} else if name, ok := ipName[s.Remote.String()]; ok {
				// A container on this host whose side could not be read: named from Docker, kept from this side.
				c.PeerAddress, c.PeerContainer = PeerLocal, name
			} else if public(s.Remote) {
				c.PeerAddress = PeerPublic
			} else {
				c.PeerAddress = s.Remote.String()
			}
			agg[c]++
		}
	}
	out := make([]connection, 0, len(agg))
	for c, n := range agg {
		c.Count = n
		out = append(out, c)
	}
	sort.Slice(out, func(i, j int) bool {
		a, b := out[i], out[j]
		if a.Count != b.Count {
			return a.Count > b.Count
		}
		return a.Direction+a.Container+a.Process+a.PeerAddress+strconv.Itoa(a.Port)+a.PeerContainer+a.PeerProcess <
			b.Direction+b.Container+b.Process+b.PeerAddress+strconv.Itoa(b.Port)+b.PeerContainer+b.PeerProcess
	})
	if len(out) > maxConnections {
		out = out[:maxConnections]
	}
	return out, owners, nil
}

func ends(a net.IP, ap int, b net.IP, bp int) string {
	return a.String() + ":" + strconv.Itoa(ap) + ">" + b.String() + ":" + strconv.Itoa(bp)
}

// carrierNAT is 100.64.0.0/10, used inside VPCs (EKS custom networking) and never routed on the internet.
var carrierNAT = &net.IPNet{IP: net.IPv4(100, 64, 0, 0).To4(), Mask: net.CIDRMask(10, 32)}

func public(ip net.IP) bool {
	return !(ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() || carrierNAT.Contains(ip))
}

// readSocketOwners maps socket inodes to the name of the process holding them, and returns one process per network
// namespace and the agent's own namespace. Processes that exit mid-read, or whose fds cannot be read, are skipped.
func readSocketOwners(procRoot string) (map[string]string, map[string]int, string) {
	owners := map[string]string{}
	nsPid := map[string]int{}
	selfNs, _ := os.Readlink(filepath.Join(procRoot, "self", "ns", "net"))
	entries, err := os.ReadDir(procRoot)
	if err != nil {
		return owners, nsPid, selfNs
	}
	pids := make([]int, 0, len(entries))
	for _, e := range entries {
		if pid, err := strconv.Atoi(e.Name()); err == nil {
			pids = append(pids, pid)
		}
	}
	sort.Ints(pids) // the lowest pid owns a socket shared after fork (the parent)
	fds := 0
	for _, pid := range pids {
		dir := filepath.Join(procRoot, strconv.Itoa(pid))
		if ns, err := os.Readlink(filepath.Join(dir, "ns", "net")); err == nil {
			if _, ok := nsPid[ns]; !ok {
				nsPid[ns] = pid
			}
		}
		if fds >= maxSocketFDs {
			continue
		}
		f, err := os.Open(filepath.Join(dir, "fd"))
		if err != nil {
			continue
		}
		names, err := f.Readdirnames(-1)
		f.Close()
		if err != nil {
			continue
		}
		name := ""
		for _, n := range names {
			fds++
			link, err := os.Readlink(filepath.Join(dir, "fd", n))
			if err != nil || !strings.HasPrefix(link, "socket:[") {
				continue
			}
			inode := strings.TrimSuffix(strings.TrimPrefix(link, "socket:["), "]")
			if _, ok := owners[inode]; ok {
				continue
			}
			if name == "" {
				name = processName(dir)
			}
			owners[inode] = name
		}
	}
	return owners, nsPid, selfNs
}

// processName is the name hostmetrics gives a process: its comm, or the executable's name when comm was cut at the
// kernel's 15 characters.
func processName(dir string) string {
	b, _ := os.ReadFile(filepath.Join(dir, "comm"))
	comm := strings.TrimSpace(string(b))
	if len(comm) == 15 {
		if exe, err := os.Readlink(filepath.Join(dir, "exe")); err == nil {
			base := strings.TrimSuffix(filepath.Base(exe), " (deleted)")
			if strings.HasPrefix(base, comm) {
				return base
			}
		}
	}
	return comm
}

// readTCPTables reads dir/tcp and dir/tcp6 (established and listening sockets). It fails only when neither exists.
func readTCPTables(dir string) ([]tcpSocket, error) {
	var out []tcpSocket
	read := 0
	var lastErr error
	for _, f := range []string{"tcp", "tcp6"} {
		fh, err := os.Open(filepath.Join(dir, f))
		if err != nil {
			lastErr = err
			continue
		}
		socks, err := parseTCPTable(fh)
		fh.Close()
		if err != nil {
			lastErr = err
			continue
		}
		read++
		out = append(out, socks...)
	}
	if read == 0 {
		return nil, lastErr
	}
	return out, nil
}

// parseTCPTable reads "sl local_address rem_address st tx:rx tr:tm retrnsmt uid timeout inode ..." keeping
// established (01) and listening (0A) sockets.
func parseTCPTable(r io.Reader) ([]tcpSocket, error) {
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64*1024), 1024*1024)
	var out []tcpSocket
	first := true
	for sc.Scan() {
		if first {
			first = false
			continue
		}
		f := strings.Fields(sc.Text())
		if len(f) < 10 || (f[3] != "01" && f[3] != "0A") {
			continue
		}
		lip, lport, ok1 := hostPort(f[1])
		rip, rport, ok2 := hostPort(f[2])
		if !ok1 || !ok2 {
			continue
		}
		out = append(out, tcpSocket{Local: lip, LocalPort: lport, Remote: rip, RemotePort: rport, State: f[3], Inode: f[9]})
	}
	return out, sc.Err()
}

func hostPort(s string) (net.IP, int, bool) {
	h, p, ok := strings.Cut(s, ":")
	if !ok {
		return nil, 0, false
	}
	port, err := strconv.ParseUint(p, 16, 16)
	if err != nil {
		return nil, 0, false
	}
	ip, err := kernelIP(h)
	if err != nil {
		return nil, 0, false
	}
	return ip, int(port), true
}

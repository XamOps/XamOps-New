package xampulse

import (
	"encoding/binary"
	"net/netip"
	"sort"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/bpf"
	"golang.org/x/net/dns/dnsmessage"
)

// DNS names for the APIs apps call. An eBPF tracer sees an HTTPS call's address but often not the host name the code
// used (it travels encrypted), so the agent reads the answers to the DNS lookups made on this host and in its
// containers: "management.azure.com is 4.150.240.10". Only DNS answers (UDP from port 53, filtered in the kernel) are
// read; the pairs go to XamPulse with the heartbeat, where the APM map uses them to name what was called.

// DNSName is one answer: a name an app looked up and an address it got.
type DNSName struct {
	IP     string `json:"ip"`
	Name   string `json:"name"`
	SeenAt int64  `json:"seenAt"` // unix seconds
}

const (
	dnsMaxEntries = 5000             // addresses remembered (the oldest are dropped first)
	dnsMaxPerBeat = 500              // pairs sent with one heartbeat
	dnsResend     = 10 * time.Minute // a pair still in use is sent again this often, so XamPulse knows it is current
)

// DNSNames remembers which name each address was last looked up as, and what has not been sent yet.
type DNSNames struct {
	mu      sync.Mutex
	entries map[string]*dnsEntry
	now     func() time.Time
}

type dnsEntry struct {
	name     string
	seen     time.Time
	sentName string
	sentAt   time.Time
}

func NewDNSNames() *DNSNames {
	return &DNSNames{entries: map[string]*dnsEntry{}, now: time.Now}
}

// Add records that name resolved to ip just now.
func (d *DNSNames) Add(ip, name string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	t := d.now()
	if e, ok := d.entries[ip]; ok {
		e.name, e.seen = name, t
		return
	}
	if len(d.entries) >= dnsMaxEntries {
		var oldest string
		var at time.Time
		for k, e := range d.entries {
			if oldest == "" || e.seen.Before(at) {
				oldest, at = k, e.seen
			}
		}
		delete(d.entries, oldest)
	}
	d.entries[ip] = &dnsEntry{name: name, seen: t}
}

// Drain returns the pairs to send now: new or changed ones, and ones still being looked up that were last sent
// longer ago than dnsResend. At most dnsMaxPerBeat, newest first; the rest wait for the next heartbeat.
func (d *DNSNames) Drain() []DNSName {
	d.mu.Lock()
	defer d.mu.Unlock()
	t := d.now()
	type pick struct {
		ip string
		e  *dnsEntry
	}
	var due []pick
	for ip, e := range d.entries {
		if e.sentName != e.name || (e.seen.After(e.sentAt) && t.Sub(e.sentAt) >= dnsResend) {
			due = append(due, pick{ip, e})
		}
	}
	sort.Slice(due, func(i, j int) bool { return due[i].e.seen.After(due[j].e.seen) })
	if len(due) > dnsMaxPerBeat {
		due = due[:dnsMaxPerBeat]
	}
	out := make([]DNSName, 0, len(due))
	for _, p := range due {
		out = append(out, DNSName{IP: p.ip, Name: p.e.name, SeenAt: p.e.seen.Unix()})
		p.e.sentName, p.e.sentAt = p.e.name, t
	}
	return out
}

// dnsAnswerFilter is the kernel filter for a cooked (link layer removed) packet socket: IPv4 or IPv6 UDP from port 53
// (an unfragmented IPv4 packet, or IPv6 without extension headers). Everything else stays in the kernel.
func dnsAnswerFilter() []bpf.Instruction {
	const drop = 16
	return []bpf.Instruction{
		bpf.LoadAbsolute{Off: 0, Size: 1},                                  // 0: version and header length
		bpf.ALUOpConstant{Op: bpf.ALUOpAnd, Val: 0xf0},                     // 1
		bpf.JumpIf{Cond: bpf.JumpEqual, Val: 0x40, SkipFalse: 10 - 3},      // 2: IPv4, else 10
		bpf.LoadAbsolute{Off: 9, Size: 1},                                  // 3: protocol
		bpf.JumpIf{Cond: bpf.JumpEqual, Val: 17, SkipFalse: drop - 5},      // 4: UDP, else drop
		bpf.LoadAbsolute{Off: 6, Size: 2},                                  // 5: flags and fragment offset
		bpf.JumpIf{Cond: bpf.JumpBitsSet, Val: 0x1fff, SkipTrue: drop - 7}, // 6: a fragment: drop
		bpf.LoadMemShift{Off: 0},                                           // 7: X = IPv4 header length
		bpf.LoadIndirect{Off: 0, Size: 2},                                  // 8: UDP source port
		bpf.Jump{Skip: 14 - 10},                                            // 9: to 14
		bpf.JumpIf{Cond: bpf.JumpEqual, Val: 0x60, SkipFalse: drop - 11},   // 10: IPv6, else drop
		bpf.LoadAbsolute{Off: 6, Size: 1},                                  // 11: next header
		bpf.JumpIf{Cond: bpf.JumpEqual, Val: 17, SkipFalse: drop - 13},     // 12: UDP, else drop
		bpf.LoadAbsolute{Off: 40, Size: 2},                                 // 13: UDP source port
		bpf.JumpIf{Cond: bpf.JumpEqual, Val: 53, SkipFalse: drop - 15},     // 14: from port 53, else drop
		bpf.RetConstant{Val: 65535},                                        // 15: keep
		bpf.RetConstant{Val: 0},                                            // 16: drop
	}
}

// parseDNSPacket reads the name/address pairs out of one IP packet carrying a DNS answer (A and AAAA records, named
// after the question asked, which is the name the app used even when CNAMEs lead elsewhere).
func parseDNSPacket(pkt []byte) []DNSName {
	payload, ok := udpPayloadFrom53(pkt)
	if !ok {
		return nil
	}
	var p dnsmessage.Parser
	h, err := p.Start(payload)
	if err != nil || !h.Response || h.RCode != dnsmessage.RCodeSuccess {
		return nil
	}
	q, err := p.Question()
	if err != nil {
		return nil
	}
	name := cleanDNSName(q.Name.String())
	if name == "" {
		return nil
	}
	_ = p.SkipAllQuestions()
	var out []DNSName
	for {
		ah, err := p.AnswerHeader()
		if err != nil {
			break
		}
		switch ah.Type {
		case dnsmessage.TypeA:
			r, err := p.AResource()
			if err != nil {
				return out
			}
			out = append(out, DNSName{IP: netip.AddrFrom4(r.A).String(), Name: name})
		case dnsmessage.TypeAAAA:
			r, err := p.AAAAResource()
			if err != nil {
				return out
			}
			out = append(out, DNSName{IP: netip.AddrFrom16(r.AAAA).String(), Name: name})
		default:
			if err := p.SkipAnswer(); err != nil {
				return out
			}
		}
	}
	return out
}

// udpPayloadFrom53 returns the UDP payload of an IPv4 or IPv6 packet sent from port 53.
func udpPayloadFrom53(pkt []byte) ([]byte, bool) {
	if len(pkt) < 1 {
		return nil, false
	}
	var off int
	switch pkt[0] >> 4 {
	case 4:
		if len(pkt) < 20 || pkt[9] != 17 {
			return nil, false
		}
		off = int(pkt[0]&0x0f) * 4
	case 6:
		if len(pkt) < 40 || pkt[6] != 17 {
			return nil, false
		}
		off = 40
	default:
		return nil, false
	}
	if len(pkt) < off+8 || binary.BigEndian.Uint16(pkt[off:off+2]) != 53 {
		return nil, false
	}
	return pkt[off+8:], true
}

// cleanDNSName lower-cases a question name and drops the root dot; reverse lookups and single labels are not API names.
func cleanDNSName(n string) string {
	n = strings.ToLower(strings.TrimSuffix(n, "."))
	if n == "" || !strings.Contains(n, ".") || strings.HasSuffix(n, ".arpa") || len(n) > 253 {
		return ""
	}
	return n
}

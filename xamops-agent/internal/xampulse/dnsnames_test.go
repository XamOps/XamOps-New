package xampulse

import (
	"encoding/binary"
	"net/netip"
	"testing"
	"time"

	"golang.org/x/net/bpf"
	"golang.org/x/net/dns/dnsmessage"
)

// dnsAnswer builds a DNS response: question name, a CNAME hop, then A and AAAA records.
func dnsAnswer(t *testing.T, name string, rcode dnsmessage.RCode, cname string, v4 []string, v6 []string) []byte {
	t.Helper()
	b := dnsmessage.NewBuilder(nil, dnsmessage.Header{Response: true, RCode: rcode})
	b.EnableCompression()
	must := func(err error) {
		if err != nil {
			t.Fatal(err)
		}
	}
	must(b.StartQuestions())
	must(b.Question(dnsmessage.Question{Name: dnsmessage.MustNewName(name), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}))
	must(b.StartAnswers())
	target := name
	if cname != "" {
		must(b.CNAMEResource(dnsmessage.ResourceHeader{Name: dnsmessage.MustNewName(name), Class: dnsmessage.ClassINET, TTL: 60},
			dnsmessage.CNAMEResource{CNAME: dnsmessage.MustNewName(cname)}))
		target = cname
	}
	for _, a := range v4 {
		must(b.AResource(dnsmessage.ResourceHeader{Name: dnsmessage.MustNewName(target), Class: dnsmessage.ClassINET, TTL: 60},
			dnsmessage.AResource{A: netip.MustParseAddr(a).As4()}))
	}
	for _, a := range v6 {
		must(b.AAAAResource(dnsmessage.ResourceHeader{Name: dnsmessage.MustNewName(target), Class: dnsmessage.ClassINET, TTL: 60},
			dnsmessage.AAAAResource{AAAA: netip.MustParseAddr(a).As16()}))
	}
	out, err := b.Finish()
	must(err)
	return out
}

// ipv4UDP wraps a payload in IPv4 and UDP headers (no checksums: nothing here checks them).
func ipv4UDP(src, dst uint16, payload []byte, fragment bool) []byte {
	p := make([]byte, 28+len(payload))
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:], uint16(len(p)))
	if fragment {
		binary.BigEndian.PutUint16(p[6:], 0x0010) // a later fragment
	}
	p[8], p[9] = 64, 17
	copy(p[12:], []byte{10, 30, 0, 2})
	copy(p[16:], []byte{172, 17, 0, 5})
	binary.BigEndian.PutUint16(p[20:], src)
	binary.BigEndian.PutUint16(p[22:], dst)
	binary.BigEndian.PutUint16(p[24:], uint16(8+len(payload)))
	copy(p[28:], payload)
	return p
}

func ipv6UDP(src, dst uint16, payload []byte) []byte {
	p := make([]byte, 48+len(payload))
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:], uint16(8+len(payload)))
	p[6], p[7] = 17, 64
	binary.BigEndian.PutUint16(p[40:], src)
	binary.BigEndian.PutUint16(p[42:], dst)
	binary.BigEndian.PutUint16(p[44:], uint16(8+len(payload)))
	copy(p[48:], payload)
	return p
}

func TestTheKernelFilterKeepsOnlyDNSAnswers(t *testing.T) {
	vm, err := bpf.NewVM(dnsAnswerFilter())
	if err != nil {
		t.Fatal(err)
	}
	ans := dnsAnswer(t, "management.azure.com.", dnsmessage.RCodeSuccess, "", []string{"4.150.240.10"}, nil)
	tcp := ipv4UDP(443, 51000, []byte("x"), false)
	tcp[9] = 6
	for _, c := range []struct {
		name string
		pkt  []byte
		keep bool
	}{
		{"IPv4 answer from port 53", ipv4UDP(53, 41000, ans, false), true},
		{"IPv6 answer from port 53", ipv6UDP(53, 41000, ans), true},
		{"a query to port 53", ipv4UDP(41000, 53, ans, false), false},
		{"other UDP", ipv4UDP(123, 123, []byte("ntp"), false), false},
		{"TCP", tcp, false},
		{"a fragment", ipv4UDP(53, 41000, ans, true), false},
		{"not IP", []byte{0x10, 0, 0, 0}, false},
	} {
		n, err := vm.Run(c.pkt)
		if err != nil {
			t.Fatalf("%s: %v", c.name, err)
		}
		if (n > 0) != c.keep {
			t.Errorf("%s: kept %d bytes, want keep=%v", c.name, n, c.keep)
		}
	}
}

func TestAnswersNameTheAddressesAfterTheQuestionAsked(t *testing.T) {
	// The name the app asked for, even when CNAMEs lead to the address (as for management.azure.com).
	got := parseDNSPacket(ipv4UDP(53, 41000, dnsAnswer(t, "Management.Azure.com.", dnsmessage.RCodeSuccess, "arm-frontdoor.trafficmanager.net.",
		[]string{"4.150.240.10"}, []string{"2603:1030:7::1"}), false))
	want := []DNSName{{IP: "4.150.240.10", Name: "management.azure.com"}, {IP: "2603:1030:7::1", Name: "management.azure.com"}}
	if len(got) != len(want) || got[0] != want[0] || got[1] != want[1] {
		t.Fatalf("got %+v, want %+v", got, want)
	}
	if got := parseDNSPacket(ipv6UDP(53, 41000, dnsAnswer(t, "api.upwind.io.", dnsmessage.RCodeSuccess, "", []string{"3.213.224.246", "100.48.178.241"}, nil))); len(got) != 2 || got[1].Name != "api.upwind.io" {
		t.Fatalf("IPv6 transport: %+v", got)
	}
	for _, c := range []struct {
		name string
		pkt  []byte
	}{
		{"no such name", ipv4UDP(53, 41000, dnsAnswer(t, "nope.example.com.", dnsmessage.RCodeNameError, "", nil, nil), false)},
		{"a reverse lookup", ipv4UDP(53, 41000, dnsAnswer(t, "10.240.150.4.in-addr.arpa.", dnsmessage.RCodeSuccess, "", []string{"1.2.3.4"}, nil), false)},
		{"a single label", ipv4UDP(53, 41000, dnsAnswer(t, "redis.", dnsmessage.RCodeSuccess, "", []string{"192.168.176.9"}, nil), false)},
		{"not DNS", ipv4UDP(53, 41000, []byte("garbage"), false)},
		{"truncated", ipv4UDP(53, 41000, nil, false)[:20]},
	} {
		if got := parseDNSPacket(c.pkt); len(got) != 0 {
			t.Errorf("%s: %+v", c.name, got)
		}
	}
}

func TestNamesAreSentOnceThenAgainOnlyWhileStillInUse(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	d := NewDNSNames()
	d.now = func() time.Time { return now }
	d.Add("4.150.240.10", "management.azure.com")
	d.Add("3.213.224.246", "api.upwind.io")
	if got := d.Drain(); len(got) != 2 {
		t.Fatalf("first heartbeat: %+v", got)
	}
	if got := d.Drain(); len(got) != 0 {
		t.Fatalf("nothing new: %+v", got)
	}
	now = now.Add(11 * time.Minute)
	if got := d.Drain(); len(got) != 0 {
		t.Fatalf("not looked up again, so not sent again: %+v", got)
	}
	d.Add("4.150.240.10", "management.azure.com") // looked up again
	got := d.Drain()
	if len(got) != 1 || got[0].IP != "4.150.240.10" || got[0].SeenAt != now.Unix() {
		t.Fatalf("still in use after 10 minutes: %+v", got)
	}
	d.Add("3.213.224.246", "other.example.com") // the address now answers to another name
	if got := d.Drain(); len(got) != 1 || got[0].Name != "other.example.com" {
		t.Fatalf("a changed name is sent at once: %+v", got)
	}
	for i := 0; i < dnsMaxEntries+10; i++ {
		d.Add(netip.AddrFrom4([4]byte{10, byte(i >> 16), byte(i >> 8), byte(i)}).String(), "x.example.com")
	}
	if len(d.entries) > dnsMaxEntries {
		t.Fatalf("remembers at most %d addresses, has %d", dnsMaxEntries, len(d.entries))
	}
	if got := d.Drain(); len(got) != dnsMaxPerBeat {
		t.Fatalf("one heartbeat carries at most %d: %d", dnsMaxPerBeat, len(got))
	}
}

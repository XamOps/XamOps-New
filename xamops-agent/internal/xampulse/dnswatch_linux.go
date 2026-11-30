//go:build linux

package xampulse

import (
	"context"
	"errors"
	"fmt"

	"golang.org/x/net/bpf"
	"golang.org/x/sys/unix"
)

// WatchDNS reads DNS answers on every interface of this host (its containers' bridges and veths included) into names
// until ctx ends. It needs CAP_NET_RAW (in the agent's systemd unit from unit version 3); the kernel filter keeps
// everything but UDP from port 53 out of the agent.
func WatchDNS(ctx context.Context, names *DNSNames) error {
	fd, err := unix.Socket(unix.AF_PACKET, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, int(htons(unix.ETH_P_ALL)))
	if err != nil {
		if errors.Is(err, unix.EPERM) {
			return fmt.Errorf("API names are off: the agent needs CAP_NET_RAW (update the XamPulse stack): %w", err)
		}
		return fmt.Errorf("API names are off: %w", err)
	}
	raw, err := bpf.Assemble(dnsAnswerFilter())
	if err != nil {
		unix.Close(fd)
		return err
	}
	prog := make([]unix.SockFilter, len(raw))
	for i, r := range raw {
		prog[i] = unix.SockFilter{Code: r.Op, Jt: r.Jt, Jf: r.Jf, K: r.K}
	}
	if err := unix.SetsockoptSockFprog(fd, unix.SOL_SOCKET, unix.SO_ATTACH_FILTER, &unix.SockFprog{Len: uint16(len(prog)), Filter: &prog[0]}); err != nil {
		unix.Close(fd)
		return fmt.Errorf("API names are off: %w", err)
	}
	// A read times out every second so the loop sees ctx end.
	tv := unix.Timeval{Sec: 1}
	_ = unix.SetsockoptTimeval(fd, unix.SOL_SOCKET, unix.SO_RCVTIMEO, &tv)
	go func() { <-ctx.Done(); unix.Close(fd) }()
	buf := make([]byte, 65536)
	for {
		n, _, err := unix.Recvfrom(fd, buf, 0)
		if ctx.Err() != nil {
			return nil
		}
		if err != nil {
			if errors.Is(err, unix.EAGAIN) || errors.Is(err, unix.EINTR) {
				continue
			}
			return fmt.Errorf("API names stopped: %w", err)
		}
		for _, p := range parseDNSPacket(buf[:n]) {
			names.Add(p.IP, p.Name)
		}
	}
}

func htons(v uint16) uint16 { return v<<8 | v>>8 }

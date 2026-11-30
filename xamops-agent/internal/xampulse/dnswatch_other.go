//go:build !linux

package xampulse

import (
	"context"
	"errors"
)

// WatchDNS reads DNS answers on Linux only.
func WatchDNS(ctx context.Context, names *DNSNames) error {
	return errors.New("API names are read on Linux only")
}

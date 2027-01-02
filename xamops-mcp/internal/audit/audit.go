// Package audit writes one JSON line per tool call. It never records cookies,
// headers or response bodies.
package audit

import (
	"io"
	"log/slog"
	"os"
)

// Event describes one tool invocation.
type Event struct {
	Tool       string
	Group      string
	UserLabel  string
	Endpoint   string // path plus query, no host and no credentials
	Args       map[string]any
	Status     int
	DurationMs int64
	Bytes      int
	Truncated  bool
	ErrorClass string
}

// Logger writes audit events.
type Logger struct{ l *slog.Logger }

// New returns a Logger writing JSON lines to w.
func New(w io.Writer) *Logger {
	return &Logger{l: slog.New(slog.NewJSONHandler(w, nil))}
}

// Open returns a Logger for path (0600, append), or stderr when path is empty.
// The returned closer is a no-op for stderr.
func Open(path string) (*Logger, io.Closer, error) {
	if path == "" {
		return New(os.Stderr), nopCloser{}, nil
	}
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600)
	if err != nil {
		return nil, nil, err
	}
	return New(f), f, nil
}

type nopCloser struct{}

func (nopCloser) Close() error { return nil }

// Record writes ev as a single "tool_call" line.
func (a *Logger) Record(ev Event) {
	attrs := []any{
		"tool", ev.Tool,
		"group", ev.Group,
		"user_label", ev.UserLabel,
		"endpoint", ev.Endpoint,
		"http_status", ev.Status,
		"duration_ms", ev.DurationMs,
		"bytes", ev.Bytes,
		"truncated", ev.Truncated,
		"error_class", ev.ErrorClass,
	}
	if len(ev.Args) > 0 {
		attrs = append(attrs, "args", ev.Args)
	}
	a.l.Info("tool_call", attrs...)
}

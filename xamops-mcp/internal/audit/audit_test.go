package audit

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestRecordOneJSONLine(t *testing.T) {
	var buf bytes.Buffer
	New(&buf).Record(Event{Tool: "list_resources", Group: "shared", UserLabel: "alice", Endpoint: "/api/x?accountId=1",
		Args: map[string]any{"accountId": "1"}, Status: 200, DurationMs: 12, Bytes: 99, Truncated: true})
	out := buf.String()
	if strings.Count(out, "\n") != 1 {
		t.Fatalf("want one line: %q", out)
	}
	var m map[string]any
	if err := json.Unmarshal([]byte(out), &m); err != nil {
		t.Fatal(err)
	}
	for k, v := range map[string]any{"tool": "list_resources", "group": "shared", "user_label": "alice", "http_status": float64(200), "truncated": true, "msg": "tool_call"} {
		if m[k] != v {
			t.Fatalf("%s=%v", k, m[k])
		}
	}
	for _, bad := range []string{"cookie", "Cookie", "JSESSIONID", "authorization"} {
		if strings.Contains(out, bad) {
			t.Fatalf("audit line contains %q", bad)
		}
	}
}

func TestOpenFilePerms(t *testing.T) {
	p := filepath.Join(t.TempDir(), "audit.log")
	l, c, err := Open(p)
	if err != nil {
		t.Fatal(err)
	}
	l.Record(Event{Tool: "a"})
	c.Close()
	l2, c2, _ := Open(p)
	l2.Record(Event{Tool: "b"})
	c2.Close()
	st, _ := os.Stat(p)
	if st.Mode().Perm() != 0o600 {
		t.Fatalf("perm %v", st.Mode().Perm())
	}
	b, _ := os.ReadFile(p)
	if strings.Count(string(b), "\n") != 2 {
		t.Fatalf("append failed: %q", b)
	}
	if _, c3, err := Open(""); err != nil || c3.Close() != nil {
		t.Fatal("stderr open")
	}
}

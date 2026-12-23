package tools

import (
	"bytes"
	"context"
	"net/http"
	"net/http/httptest"
	"sort"
	"sync"
	"testing"
	"time"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"github.com/xamops/mcp/internal/audit"
	"github.com/xamops/mcp/internal/config"
	"github.com/xamops/mcp/internal/gateway"
)

const testCookie = "JSESSIONID=sekret-session-value"

type recorded struct {
	Method, Path, RawQuery, Cookie, Accept string
}

type env struct {
	t     *testing.T
	cs    *mcp.ClientSession
	mu    sync.Mutex
	reqs  []recorded
	audit *bytes.Buffer
}

func (e *env) requests() []recorded {
	e.mu.Lock()
	defer e.mu.Unlock()
	return append([]recorded(nil), e.reqs...)
}

// newEnv starts an httptest gateway answering body with status, and an in-memory MCP client/server pair.
func newEnv(t *testing.T, groups, disabled []string, status int, body string) *env {
	t.Helper()
	e := &env{t: t, audit: &bytes.Buffer{}}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		e.mu.Lock()
		e.reqs = append(e.reqs, recorded{r.Method, r.URL.EscapedPath(), r.URL.RawQuery, r.Header.Get("Cookie"), r.Header.Get("Accept")})
		e.mu.Unlock()
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(status)
		_, _ = w.Write([]byte(body))
	}))
	t.Cleanup(srv.Close)

	cfg := config.Config{
		BaseURL: srv.URL, Cookie: config.Secret(testCookie), Groups: groups, DisabledTools: disabled,
		UserLabel: "tester", Timeout: 5 * time.Second, MaxItems: config.DefaultMaxItems,
		MaxResponseBytes: config.DefaultMaxResponseBytes,
	}
	server := mcp.NewServer(&mcp.Implementation{Name: "xamops-mcp", Version: "test"}, nil)
	if err := Register(server, cfg, gateway.New(cfg), audit.New(e.audit)); err != nil {
		t.Fatalf("Register: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(cancel)
	ct, st := mcp.NewInMemoryTransports()
	if _, err := server.Connect(ctx, st, nil); err != nil {
		t.Fatalf("server connect: %v", err)
	}
	client := mcp.NewClient(&mcp.Implementation{Name: "test-client", Version: "1"}, nil)
	cs, err := client.Connect(ctx, ct, nil)
	if err != nil {
		t.Fatalf("client connect: %v", err)
	}
	t.Cleanup(func() { _ = cs.Close() })
	e.cs = cs
	return e
}

func (e *env) call(name string, args map[string]any) *mcp.CallToolResult {
	e.t.Helper()
	res, err := e.cs.CallTool(context.Background(), &mcp.CallToolParams{Name: name, Arguments: args})
	if err != nil {
		e.t.Fatalf("CallTool %s: %v", name, err)
	}
	return res
}

func (e *env) toolNames() []string {
	e.t.Helper()
	res, err := e.cs.ListTools(context.Background(), nil)
	if err != nil {
		e.t.Fatalf("ListTools: %v", err)
	}
	var out []string
	for _, tl := range res.Tools {
		out = append(out, tl.Name)
	}
	sort.Strings(out)
	return out
}

func text(r *mcp.CallToolResult) string {
	if len(r.Content) == 0 {
		return ""
	}
	if tc, ok := r.Content[0].(*mcp.TextContent); ok {
		return tc.Text
	}
	return ""
}

// toolCase is one valid call and the exact gateway request it must produce.
type toolCase struct {
	Tool  string
	Args  map[string]any
	Path  string // escaped path
	Query string // url.Values.Encode() form
}

func runCases(t *testing.T, group string, cases []toolCase) {
	t.Helper()
	groupSpecs := 0
	for _, s := range All() {
		if s.Group == group {
			groupSpecs++
		}
	}
	if len(cases) != groupSpecs {
		t.Fatalf("group %s: %d cases for %d specs", group, len(cases), groupSpecs)
	}
	for _, c := range cases {
		t.Run(c.Tool, func(t *testing.T) {
			e := newEnv(t, []string{group}, nil, 200, `{"ok":true}`)
			res := e.call(c.Tool, c.Args)
			if res.IsError {
				t.Fatalf("unexpected error: %s", text(res))
			}
			reqs := e.requests()
			if len(reqs) != 1 {
				t.Fatalf("want 1 gateway request, got %d", len(reqs))
			}
			r := reqs[0]
			if r.Method != http.MethodGet {
				t.Errorf("method = %s", r.Method)
			}
			if r.Path != c.Path {
				t.Errorf("path = %q, want %q", r.Path, c.Path)
			}
			if r.RawQuery != c.Query {
				t.Errorf("query = %q, want %q", r.RawQuery, c.Query)
			}
			if r.Cookie != testCookie {
				t.Errorf("cookie header not sent as configured")
			}
			if r.Accept != "application/json" {
				t.Errorf("accept = %q", r.Accept)
			}
		})
	}
}

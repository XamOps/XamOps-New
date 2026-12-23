package tools

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"github.com/modelcontextprotocol/go-sdk/mcp"
)

// Builds the real binary and talks to it over stdio.
func TestBinaryOverStdio(t *testing.T) {
	if testing.Short() {
		t.Skip("builds the binary")
	}
	bin := filepath.Join(t.TempDir(), "xamops-mcp")
	build := exec.Command("go", "build", "-o", bin, "./cmd/xamops-mcp")
	build.Dir = filepath.Join("..", "..")
	if out, err := build.CombinedOutput(); err != nil {
		t.Fatalf("go build: %v\n%s", err, out)
	}
	gw := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer gw.Close()

	cmd := exec.Command(bin)
	cmd.Env = append(os.Environ(),
		"XAMOPS_BASE_URL="+gw.URL,
		"XAMOPS_SESSION_COOKIE=stdio-test-session",
		"XAMOPS_MCP_GROUPS=shared,ops,finops,secops",
		"XAMOPS_MCP_DISABLE_TOOLS=",
	)
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	client := mcp.NewClient(&mcp.Implementation{Name: "stdio-test", Version: "1"}, nil)
	cs, err := client.Connect(ctx, &mcp.CommandTransport{Command: cmd}, nil)
	if err != nil {
		t.Fatalf("initialize: %v", err)
	}
	defer cs.Close()
	res, err := cs.ListTools(ctx, nil)
	if err != nil {
		t.Fatalf("tools/list: %v", err)
	}
	if want := len(All()); len(res.Tools) != want {
		t.Fatalf("tools/list returned %d tools, want %d", len(res.Tools), want)
	}
	for _, tl := range res.Tools {
		if tl.Annotations == nil || !tl.Annotations.ReadOnlyHint {
			t.Errorf("tool %s lacks ReadOnlyHint", tl.Name)
		}
	}
}

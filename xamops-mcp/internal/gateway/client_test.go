package gateway

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/xamops/mcp/internal/config"
)

const secret = "topsecretvalue"

func newClient(t *testing.T, h http.HandlerFunc, mut func(*config.Config)) (*Client, *httptest.Server) {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	cfg := config.Config{BaseURL: srv.URL, Cookie: config.Secret("JSESSIONID=" + secret), Timeout: 5 * time.Second}
	if mut != nil {
		mut(&cfg)
	}
	return New(cfg), srv
}

func TestGetSendsHeadersAndQuery(t *testing.T) {
	var got *http.Request
	c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) {
		got = r
		w.Write([]byte(`{"ok":true}`))
	}, func(c *config.Config) { c.TenantID = "t1" })
	q := url.Values{"accountId": {"123"}}
	resp, err := c.Get(context.Background(), "/api/x", q)
	if err != nil || resp.Status != 200 || string(resp.Body) != `{"ok":true}` {
		t.Fatalf("%v %+v", err, resp)
	}
	if got.Method != "GET" || got.URL.RawQuery != "accountId=123" || got.URL.Path != "/api/x" {
		t.Fatalf("bad request %s %s", got.Method, got.URL)
	}
	if got.Header.Get("Cookie") != "JSESSIONID="+secret || got.Header.Get("Accept") != "application/json" || got.Header.Get("X-Tenant-ID") != "t1" {
		t.Fatalf("bad headers %v", got.Header)
	}
	if got.Header.Get("Authorization") != "" {
		t.Fatal("Authorization must never be sent")
	}
}

func TestCookieFileReread(t *testing.T) {
	f := filepath.Join(t.TempDir(), "c")
	os.WriteFile(f, []byte("first\n"), 0o600)
	var seen string
	c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) {
		seen = r.Header.Get("Cookie")
		w.Write([]byte(`{}`))
	}, func(c *config.Config) { c.Cookie = ""; c.CookieFile = f })
	c.Get(context.Background(), "/a", nil)
	if seen != "JSESSIONID=first" {
		t.Fatalf("got %q", seen)
	}
	os.WriteFile(f, []byte("a=1; b=2"), 0o600)
	c.Get(context.Background(), "/a", nil)
	if seen != "a=1; b=2" {
		t.Fatalf("got %q", seen)
	}
	os.Remove(f)
	_, err := c.Get(context.Background(), "/a", nil)
	if err == nil || strings.Contains(err.Error(), f) {
		t.Fatalf("missing file error: %v", err)
	}
}

func TestErrorMapping(t *testing.T) {
	cases := []struct {
		status int
		body   string
		class  string
		want   string
	}{
		{401, "nope", ClassAuth, "refresh the cookie"},
		{403, "no access to account 1", ClassForbid, "no access to account 1"},
		{404, "missing", ClassNotFound, "404"},
		{503, strings.Repeat("x", 1000), ClassServer, "503"},
	}
	for _, tc := range cases {
		c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(tc.status)
			w.Write([]byte(tc.body))
		}, nil)
		_, err := c.Get(context.Background(), "/a", nil)
		var ge *Error
		if !errors.As(err, &ge) || ge.Class != tc.class || ge.Status != tc.status || !strings.Contains(ge.Message, tc.want) {
			t.Fatalf("%d: %v", tc.status, err)
		}
		if len(ge.Message) > 400 {
			t.Fatalf("snippet not truncated: %d", len(ge.Message))
		}
		if strings.Contains(err.Error(), secret) {
			t.Fatal("cookie leaked in error")
		}
	}
}

func TestRedirectNotFollowed(t *testing.T) {
	hits := 0
	c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) {
		hits++
		if r.URL.Path == "/login" {
			t.Error("followed redirect")
		}
		http.Redirect(w, r, "/login", http.StatusFound)
	}, nil)
	_, err := c.Get(context.Background(), "/a", nil)
	var ge *Error
	if !errors.As(err, &ge) || ge.Class != ClassRedirect || !strings.Contains(ge.Message, "refresh the cookie") || hits != 1 {
		t.Fatalf("%v hits=%d", err, hits)
	}
}

func TestBodyCap(t *testing.T) {
	c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte(strings.Repeat("a", 100)))
	}, nil)
	c.maxBody = 50
	_, err := c.Get(context.Background(), "/a", nil)
	var ge *Error
	if !errors.As(err, &ge) || ge.Class != ClassTooLarge {
		t.Fatalf("%v", err)
	}
}

func TestNetworkErrorHasNoCookieOrURL(t *testing.T) {
	c, srv := newClient(t, func(w http.ResponseWriter, r *http.Request) {}, nil)
	srv.Close()
	_, err := c.Get(context.Background(), "/a", url.Values{"k": {"v"}})
	if err == nil || strings.Contains(err.Error(), secret) || strings.Contains(err.Error(), "k=v") {
		t.Fatalf("%v", err)
	}
}

func TestTimeout(t *testing.T) {
	c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) { time.Sleep(300 * time.Millisecond) },
		func(c *config.Config) { c.Timeout = 50 * time.Millisecond })
	_, err := c.Get(context.Background(), "/a", nil)
	if err == nil || strings.Contains(err.Error(), secret) {
		t.Fatalf("%v", err)
	}
}

func TestBadPath(t *testing.T) {
	c, _ := newClient(t, func(w http.ResponseWriter, r *http.Request) {}, nil)
	if _, err := c.Get(context.Background(), "api/x", nil); err == nil {
		t.Fatal("expected error")
	}
}

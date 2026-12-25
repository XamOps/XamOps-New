package config

import (
	"encoding/json"
	"fmt"
	"strings"
	"testing"
)

func envOf(m map[string]string) func(string) string { return func(k string) string { return m[k] } }

func TestDefaults(t *testing.T) {
	c, err := Load(envOf(nil), nil)
	if err != nil {
		t.Fatal(err)
	}
	if c.BaseURL != DefaultBaseURL || c.MaxItems != 50 || c.MaxResponseBytes != 16384 || c.Timeout.Seconds() != 30 {
		t.Fatalf("bad defaults: %+v", c)
	}
	if strings.Join(c.Groups, ",") != "shared,ops,finops,secops" {
		t.Fatalf("groups: %v", c.Groups)
	}
}

func TestSecretRedacted(t *testing.T) {
	s := Secret("JSESSIONID=supersecret")
	b, _ := json.Marshal(struct{ C Secret }{s})
	for _, out := range []string{fmt.Sprintf("%v", s), fmt.Sprintf("%+v", s), fmt.Sprintf("%#v", s), fmt.Sprintf("%s", s), string(b)} {
		if strings.Contains(out, "supersecret") || !strings.Contains(out, "[redacted]") {
			t.Fatalf("leaked or not redacted: %s", out)
		}
	}
	c, _ := Load(envOf(map[string]string{"XAMOPS_SESSION_COOKIE": "supersecret"}), nil)
	if strings.Contains(fmt.Sprintf("%+v %#v", c, c), "supersecret") {
		t.Fatal("config printing leaks cookie")
	}
}

func TestCookiePrecedence(t *testing.T) {
	c, _ := Load(envOf(map[string]string{"XAMOPS_COOKIE_FILE": "/tmp/f", "XAMOPS_COOKIE": "a=b", "XAMOPS_SESSION_COOKIE": "x"}), nil)
	if c.CookieFile != "/tmp/f" || c.Cookie != "" {
		t.Fatalf("file should win: %+v", c)
	}
	c, _ = Load(envOf(map[string]string{"XAMOPS_COOKIE": "a=b; c=d", "XAMOPS_SESSION_COOKIE": "x"}), nil)
	if c.Cookie.Reveal() != "a=b; c=d" {
		t.Fatalf("cookie header: %q", c.Cookie.Reveal())
	}
	c, _ = Load(envOf(map[string]string{"XAMOPS_SESSION_COOKIE": "x"}), nil)
	if c.Cookie.Reveal() != "JSESSIONID=x" {
		t.Fatalf("session cookie: %q", c.Cookie.Reveal())
	}
}

func TestGroups(t *testing.T) {
	c, err := Load(envOf(map[string]string{"XAMOPS_MCP_GROUPS": "shared, ops,,ops"}), nil)
	if err != nil || strings.Join(c.Groups, ",") != "shared,ops" {
		t.Fatalf("%v %v", c.Groups, err)
	}
	if _, err := Load(envOf(map[string]string{"XAMOPS_MCP_GROUPS": "shared,bogus"}), nil); err == nil {
		t.Fatal("unknown group must error")
	}
	c, err = Load(envOf(map[string]string{"XAMOPS_MCP_GROUPS": "shared"}), []string{"--groups", "finops"})
	if err != nil || strings.Join(c.Groups, ",") != "finops" {
		t.Fatalf("flag override: %v %v", c.Groups, err)
	}
}

func TestBaseURL(t *testing.T) {
	for _, u := range []string{"http://live.xamops.com", "http://10.0.0.5:8080", "ftp://x"} {
		if _, err := Load(envOf(map[string]string{"XAMOPS_BASE_URL": u}), nil); err == nil {
			t.Fatalf("%s should be refused", u)
		}
	}
	for _, u := range []string{"http://localhost:5173", "http://127.0.0.1:8080/", "http://[::1]:8080", "https://live.xamops.com/"} {
		if _, err := Load(envOf(map[string]string{"XAMOPS_BASE_URL": u}), nil); err != nil {
			t.Fatalf("%s should be allowed: %v", u, err)
		}
	}
	c, _ := Load(envOf(map[string]string{"XAMOPS_BASE_URL": "https://a.example"}), []string{"--base-url", "http://localhost:1"})
	if c.BaseURL != "http://localhost:1" {
		t.Fatalf("flag override: %s", c.BaseURL)
	}
}

func TestLimits(t *testing.T) {
	c, _ := Load(envOf(map[string]string{"XAMOPS_MCP_MAX_RESPONSE_BYTES": "99999999", "XAMOPS_MCP_MAX_ITEMS": "7", "XAMOPS_MCP_TIMEOUT": "5s"}), nil)
	if c.MaxResponseBytes != MaxResponseBytesCeiling || c.MaxItems != 7 || c.Timeout.Seconds() != 5 {
		t.Fatalf("%+v", c)
	}
	if _, err := Load(envOf(map[string]string{"XAMOPS_MCP_TIMEOUT": "abc"}), nil); err == nil {
		t.Fatal("bad timeout")
	}
}
func TestResponseBytesDefaultAndOverride(t *testing.T) {
	if DefaultMaxResponseBytes != 16384 {
		t.Fatalf("default = %d", DefaultMaxResponseBytes)
	}
	c, _ := Load(envOf(map[string]string{"XAMOPS_MCP_MAX_RESPONSE_BYTES": "65536"}), nil)
	if c.MaxResponseBytes != 65536 {
		t.Fatalf("override = %d", c.MaxResponseBytes)
	}
}

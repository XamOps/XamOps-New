// Package config loads xamops-mcp settings from environment variables and flags.
package config

import (
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const (
	DefaultBaseURL          = "https://live.xamops.com"
	DefaultMaxItems         = 50
	DefaultMaxResponseBytes = 49152
	MaxResponseBytesCeiling = 262144
	DefaultTimeout          = 30 * time.Second
	redacted                = "[redacted]"
)

// ValidGroups lists the tool groups the server knows about.
var ValidGroups = []string{"shared", "ops", "finops", "secops"}

// Secret holds a sensitive value and never prints it.
type Secret string

func (Secret) String() string               { return redacted }
func (Secret) GoString() string             { return `"` + redacted + `"` }
func (Secret) MarshalJSON() ([]byte, error) { return json.Marshal(redacted) }
func (Secret) MarshalText() ([]byte, error) { return []byte(redacted), nil }

// Reveal returns the raw value. Use only when building the Cookie header.
func (s Secret) Reveal() string { return string(s) }

// Config is the resolved server configuration.
type Config struct {
	BaseURL          string
	CookieFile       string
	Cookie           Secret // full Cookie header value (e.g. "JSESSIONID=...")
	TenantID         string
	Groups           []string
	DisabledTools    []string
	AuditFile        string
	UserLabel        string
	Timeout          time.Duration
	MaxItems         int
	MaxResponseBytes int
}

// Load builds a Config from env (a lookup function) and command-line args.
// Flags override env for --groups, --base-url and --audit-file.
func Load(env func(string) string, args []string) (Config, error) {
	if env == nil {
		env = func(string) string { return "" }
	}
	c := Config{
		BaseURL:          DefaultBaseURL,
		Timeout:          DefaultTimeout,
		MaxItems:         DefaultMaxItems,
		MaxResponseBytes: DefaultMaxResponseBytes,
	}
	if v := strings.TrimSpace(env("XAMOPS_BASE_URL")); v != "" {
		c.BaseURL = v
	}
	switch {
	case strings.TrimSpace(env("XAMOPS_COOKIE_FILE")) != "":
		c.CookieFile = strings.TrimSpace(env("XAMOPS_COOKIE_FILE"))
	case strings.TrimSpace(env("XAMOPS_COOKIE")) != "":
		c.Cookie = Secret(NormalizeCookie(env("XAMOPS_COOKIE")))
	case strings.TrimSpace(env("XAMOPS_SESSION_COOKIE")) != "":
		c.Cookie = Secret("JSESSIONID=" + strings.TrimSpace(env("XAMOPS_SESSION_COOKIE")))
	}
	c.TenantID = strings.TrimSpace(env("XAMOPS_TENANT_ID"))
	groups := env("XAMOPS_MCP_GROUPS")
	if strings.TrimSpace(groups) == "" {
		groups = strings.Join(ValidGroups, ",")
	}
	c.DisabledTools = splitList(env("XAMOPS_MCP_DISABLE_TOOLS"))
	c.AuditFile = strings.TrimSpace(env("XAMOPS_MCP_AUDIT_FILE"))
	c.UserLabel = strings.TrimSpace(env("XAMOPS_MCP_USER_LABEL"))
	if v := strings.TrimSpace(env("XAMOPS_MCP_TIMEOUT")); v != "" {
		d, err := time.ParseDuration(v)
		if err != nil || d <= 0 {
			return Config{}, fmt.Errorf("XAMOPS_MCP_TIMEOUT: invalid duration %q", v)
		}
		c.Timeout = d
	}
	if v := strings.TrimSpace(env("XAMOPS_MCP_MAX_ITEMS")); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n <= 0 {
			return Config{}, fmt.Errorf("XAMOPS_MCP_MAX_ITEMS: invalid value %q", v)
		}
		c.MaxItems = n
	}
	if v := strings.TrimSpace(env("XAMOPS_MCP_MAX_RESPONSE_BYTES")); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n <= 0 {
			return Config{}, fmt.Errorf("XAMOPS_MCP_MAX_RESPONSE_BYTES: invalid value %q", v)
		}
		c.MaxResponseBytes = n
	}
	if c.MaxResponseBytes > MaxResponseBytesCeiling {
		c.MaxResponseBytes = MaxResponseBytesCeiling
	}

	fs := flag.NewFlagSet("xamops-mcp", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	fGroups := fs.String("groups", "", "comma-separated tool groups")
	fBase := fs.String("base-url", "", "gateway base URL")
	fAudit := fs.String("audit-file", "", "audit log file (default stderr)")
	if err := fs.Parse(args); err != nil {
		return Config{}, fmt.Errorf("flags: %w", err)
	}
	if *fGroups != "" {
		groups = *fGroups
	}
	if *fBase != "" {
		c.BaseURL = *fBase
	}
	if *fAudit != "" {
		c.AuditFile = *fAudit
	}

	gs, err := parseGroups(groups)
	if err != nil {
		return Config{}, err
	}
	c.Groups = gs
	if err := validateBaseURL(c.BaseURL); err != nil {
		return Config{}, err
	}
	c.BaseURL = strings.TrimRight(c.BaseURL, "/")
	return c, nil
}

// NormalizeCookie turns a bare value into JSESSIONID=value and leaves a full
// Cookie header (anything containing "=") untouched.
func NormalizeCookie(s string) string {
	s = strings.TrimSpace(s)
	s = strings.TrimPrefix(s, "Cookie:")
	s = strings.TrimSpace(s)
	if s != "" && !strings.Contains(s, "=") {
		return "JSESSIONID=" + s
	}
	return s
}

func splitList(s string) []string {
	var out []string
	for _, p := range strings.Split(s, ",") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

func parseGroups(s string) ([]string, error) {
	var out []string
	seen := map[string]bool{}
	for _, g := range splitList(s) {
		g = strings.ToLower(g)
		ok := false
		for _, v := range ValidGroups {
			if v == g {
				ok = true
			}
		}
		if !ok {
			return nil, fmt.Errorf("unknown group %q (valid: %s)", g, strings.Join(ValidGroups, ","))
		}
		if !seen[g] {
			seen[g] = true
			out = append(out, g)
		}
	}
	if len(out) == 0 {
		return nil, fmt.Errorf("no tool groups enabled")
	}
	return out, nil
}

func validateBaseURL(raw string) error {
	u, err := url.Parse(raw)
	if err != nil || u.Host == "" {
		return fmt.Errorf("invalid base URL %q", raw)
	}
	switch u.Scheme {
	case "https":
		return nil
	case "http":
		h := u.Hostname()
		if h == "localhost" {
			return nil
		}
		if ip := net.ParseIP(h); ip != nil && ip.IsLoopback() {
			return nil
		}
		return fmt.Errorf("refusing http:// base URL for non-loopback host %q: the session cookie must not travel in cleartext", h)
	default:
		return fmt.Errorf("base URL scheme must be https (or http for loopback), got %q", u.Scheme)
	}
}

// Package gateway is the read-only HTTP client for the XamOps edge. It can only
// issue GET requests and is the only place in the module that builds requests.
package gateway

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"unicode/utf8"

	"github.com/xamops/mcp/internal/config"
)

const (
	maxBodyBytes   = 8 << 20
	snippetBytes   = 300
	msgSessionGone = "session expired or missing, refresh the cookie (sessions last 1 day)"
)

// Error classes returned in Error.Class.
const (
	ClassAuth     = "auth"
	ClassForbid   = "forbidden"
	ClassNotFound = "not_found"
	ClassServer   = "server"
	ClassRedirect = "redirect"
	ClassTooLarge = "too_large"
	ClassNetwork  = "network"
	ClassClient   = "client"
)

// Error is a typed gateway failure. Its message never contains the cookie or headers.
type Error struct {
	Status  int
	Class   string
	Message string
}

func (e *Error) Error() string { return e.Message }

// Response is a successful (2xx) gateway response.
type Response struct {
	Status int
	Body   []byte
}

// Client performs authenticated GET requests against the gateway.
type Client struct {
	base       string
	cookieFile string
	cookie     config.Secret
	tenant     string
	maxBody    int64
	http       *http.Client
}

// New builds a Client from the configuration.
func New(cfg config.Config) *Client {
	return &Client{
		base:       strings.TrimRight(cfg.BaseURL, "/"),
		cookieFile: cfg.CookieFile,
		cookie:     cfg.Cookie,
		tenant:     cfg.TenantID,
		maxBody:    maxBodyBytes,
		http: &http.Client{
			Timeout: cfg.Timeout,
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
	}
}

func (c *Client) cookieValue() (string, error) {
	if c.cookieFile != "" {
		b, err := os.ReadFile(c.cookieFile)
		if err != nil {
			return "", &Error{Class: ClassAuth, Message: "cannot read cookie file (check XAMOPS_COOKIE_FILE)"}
		}
		line, _, _ := strings.Cut(strings.TrimSpace(string(b)), "\n")
		return config.NormalizeCookie(line), nil
	}
	return c.cookie.Reveal(), nil
}

// Get issues GET base+path?q. path must start with "/" and is used verbatim
// (callers escape path segments).
func (c *Client) Get(ctx context.Context, path string, q url.Values) (Response, error) {
	return c.GetWithAccept(ctx, path, q, "application/json")
}

// GetWithAccept is Get with an explicit Accept header value (empty means application/json).
func (c *Client) GetWithAccept(ctx context.Context, path string, q url.Values, accept string) (Response, error) {
	if accept == "" {
		accept = "application/json"
	}
	if !strings.HasPrefix(path, "/") {
		return Response{}, &Error{Class: ClassClient, Message: "invalid path"}
	}
	u := c.base + path
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return Response{}, &Error{Class: ClassClient, Message: "invalid request URL"}
	}
	ck, err := c.cookieValue()
	if err != nil {
		return Response{}, err
	}
	if ck != "" {
		req.Header.Set("Cookie", ck)
	}
	req.Header.Set("Accept", accept)
	if c.tenant != "" {
		req.Header.Set("X-Tenant-ID", c.tenant)
	}

	resp, err := c.http.Do(req)
	if err != nil {
		if errors.Is(err, context.DeadlineExceeded) || errors.Is(err, context.Canceled) {
			return Response{}, &Error{Class: ClassNetwork, Message: "request timed out or was cancelled"}
		}
		return Response{}, &Error{Class: ClassNetwork, Message: "gateway request failed: " + sanitizeNetErr(err)}
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(io.LimitReader(resp.Body, c.maxBody+1))
	if err != nil {
		return Response{}, &Error{Status: resp.StatusCode, Class: ClassNetwork, Message: "reading gateway response failed"}
	}
	if int64(len(body)) > c.maxBody {
		return Response{}, &Error{Status: resp.StatusCode, Class: ClassTooLarge,
			Message: fmt.Sprintf("response exceeds %d MiB read cap; narrow the query", c.maxBody>>20)}
	}

	st := resp.StatusCode
	switch {
	case st >= 200 && st < 300:
		return Response{Status: st, Body: body}, nil
	case st >= 300 && st < 400:
		return Response{}, &Error{Status: st, Class: ClassRedirect, Message: msgSessionGone + " (gateway redirected, likely to /login)"}
	case st == http.StatusUnauthorized:
		return Response{}, &Error{Status: st, Class: ClassAuth, Message: msgSessionGone}
	case st == http.StatusForbidden:
		msg := snippet(body)
		if msg == "" {
			msg = "forbidden"
		}
		return Response{}, &Error{Status: st, Class: ClassForbid, Message: "403 forbidden: " + msg}
	case st == http.StatusNotFound:
		return Response{}, &Error{Status: st, Class: ClassNotFound, Message: "404 not found" + withSnippet(body)}
	case st >= 500:
		return Response{}, &Error{Status: st, Class: ClassServer, Message: fmt.Sprintf("%d server error", st) + withSnippet(body)}
	default:
		return Response{}, &Error{Status: st, Class: ClassClient, Message: fmt.Sprintf("%d error", st) + withSnippet(body)}
	}
}

func withSnippet(b []byte) string {
	if s := snippet(b); s != "" {
		return ": " + s
	}
	return ""
}

func snippet(b []byte) string {
	s := strings.TrimSpace(string(b))
	if len(s) > snippetBytes {
		s = s[:snippetBytes]
		for !utf8.ValidString(s) && len(s) > 0 {
			s = s[:len(s)-1]
		}
		s += "..."
	}
	return s
}

// sanitizeNetErr keeps the underlying cause but drops the request URL, which
// url.Error embeds.
func sanitizeNetErr(err error) string {
	var ue *url.Error
	if errors.As(err, &ue) {
		return ue.Err.Error()
	}
	return err.Error()
}

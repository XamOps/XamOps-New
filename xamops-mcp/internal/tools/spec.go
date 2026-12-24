// Package tools holds the table-driven, read-only MCP tool definitions and the
// generic handler that validates arguments, calls the gateway and shapes output.
package tools

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"github.com/xamops/mcp/internal/audit"
	"github.com/xamops/mcp/internal/config"
	"github.com/xamops/mcp/internal/gateway"
	"github.com/xamops/mcp/internal/shape"
)

// Arg kinds.
const (
	KindString = "string"
	KindInt    = "int"
	KindBool   = "bool"
	KindDate   = "date" // yyyy-MM-dd
	KindCSV    = "csv"  // comma separated list, each element checked against Pattern
)

// Arg locations.
const (
	InQuery = "query"
	InPath  = "path"
)

const (
	maxItemsArg    = "maxItems"
	maxItemsCeil   = 200
	maxStringLen   = 300
	maxCSVElements = 50
	dateLayout     = "2006-01-02"
)

// Arg describes one tool argument.
type Arg struct {
	Name     string
	Kind     string
	In       string
	Required bool
	Default  string // sent when the caller omits the argument (empty: omit)
	Max      int    // KindInt upper bound (0: no explicit bound beyond int range)
	Enum     []string
	Pattern  string // KindString and per-element for KindCSV
	Desc     string
}

// Spec describes one read-only tool backed by one GET endpoint.
type Spec struct {
	Name         string
	Group        string
	Description  string
	PathTemplate string // e.g. /api/xamops/k8s/{cluster}/details
	Accept       string // optional Accept override (default application/json)
	Args         []Arg
}

// Argument checks always run in the handler; the schema mirrors them for clients.
var genericText = `^[^\x00-\x1f\x7f]{1,200}$`

var rxCache sync.Map

func rx(p string) *regexp.Regexp {
	if r, ok := rxCache.Load(p); ok {
		return r.(*regexp.Regexp)
	}
	r := regexp.MustCompile(p)
	rxCache.Store(p, r)
	return r
}

func init() {
	// Compile every pattern at startup so a bad pattern fails fast.
	for _, s := range All() {
		for _, a := range s.Args {
			rx(a.pattern())
		}
	}
}

func (a Arg) pattern() string {
	if a.Pattern != "" {
		return a.Pattern
	}
	return genericText
}

// InputSchema builds the JSON Schema (type object) for the tool.
func (s Spec) InputSchema() map[string]any {
	props := map[string]any{}
	var required []string
	for _, a := range s.Args {
		p := map[string]any{}
		desc := a.Desc
		switch a.Kind {
		case KindInt:
			p["type"] = "integer"
			p["minimum"] = 0
			if a.Max > 0 {
				p["maximum"] = a.Max
			}
		case KindBool:
			p["type"] = "boolean"
		case KindDate:
			p["type"] = "string"
			p["pattern"] = `^\d{4}-\d{2}-\d{2}$`
			desc += " (yyyy-MM-dd)"
		case KindCSV:
			p["type"] = "string"
			desc += " (comma-separated list)"
		default:
			p["type"] = "string"
			p["pattern"] = a.pattern()
		}
		if len(a.Enum) > 0 {
			p["enum"] = a.Enum
		}
		if desc != "" {
			p["description"] = strings.TrimSpace(desc)
		}
		props[a.Name] = p
		if a.Required {
			required = append(required, a.Name)
		}
	}
	props[maxItemsArg] = map[string]any{
		"type":        "integer",
		"minimum":     1,
		"maximum":     maxItemsCeil,
		"description": "Optional cap on array items returned (default from server config, at most 200).",
	}
	schema := map[string]any{
		"type":                 "object",
		"properties":           props,
		"additionalProperties": false,
	}
	if len(required) > 0 {
		schema["required"] = required
	}
	return schema
}

type vErr struct{ msg string }

func (e vErr) Error() string { return e.msg }

func verr(f string, a ...any) error { return vErr{fmt.Sprintf(f, a...)} }

// decodeArgs parses the raw arguments object. Numbers keep their literal form.
func decodeArgs(raw json.RawMessage) (map[string]any, error) {
	if len(bytes.TrimSpace(raw)) == 0 || string(bytes.TrimSpace(raw)) == "null" {
		return map[string]any{}, nil
	}
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var m map[string]any
	if err := dec.Decode(&m); err != nil {
		return nil, verr("arguments must be a JSON object")
	}
	if m == nil {
		m = map[string]any{}
	}
	return m, nil
}

// validate checks the caller's arguments against the Spec. It returns the
// path parameters, the query values and the effective maxItems.
func (s Spec) validate(in map[string]any, defMax int) (path map[string]string, q url.Values, maxItems int, err error) {
	known := map[string]bool{maxItemsArg: true}
	for _, a := range s.Args {
		known[a.Name] = true
	}
	var unknown []string
	for k := range in {
		if !known[k] {
			unknown = append(unknown, k)
		}
	}
	if len(unknown) > 0 {
		sort.Strings(unknown)
		return nil, nil, 0, verr("unknown argument(s): %s", strings.Join(unknown, ", "))
	}
	maxItems = defMax
	if v, ok := in[maxItemsArg]; ok && v != nil {
		n, e := asInt(v)
		if e != nil || n < 1 || n > maxItemsCeil {
			return nil, nil, 0, verr("maxItems must be an integer between 1 and %d", maxItemsCeil)
		}
		maxItems = n
	}
	path = map[string]string{}
	q = url.Values{}
	for _, a := range s.Args {
		v, present := in[a.Name]
		if present && v == nil {
			present = false
		}
		var val string
		if !present {
			if a.Required {
				return nil, nil, 0, verr("missing required argument %q", a.Name)
			}
			if a.Default == "" {
				continue
			}
			val = a.Default
		} else {
			val, err = a.check(v)
			if err != nil {
				return nil, nil, 0, err
			}
		}
		if a.In == InPath {
			path[a.Name] = val
		} else {
			q.Set(a.Name, val)
		}
	}
	return path, q, maxItems, nil
}

func asInt(v any) (int, error) {
	switch t := v.(type) {
	case json.Number:
		n, err := strconv.ParseInt(t.String(), 10, 32)
		if err != nil {
			return 0, fmt.Errorf("not an integer")
		}
		return int(n), nil
	case float64:
		if t != float64(int(t)) {
			return 0, fmt.Errorf("not an integer")
		}
		return int(t), nil
	case int:
		return t, nil
	}
	return 0, fmt.Errorf("not an integer")
}

func (a Arg) check(v any) (string, error) {
	switch a.Kind {
	case KindInt:
		n, err := asInt(v)
		if err != nil {
			return "", verr("%s must be an integer", a.Name)
		}
		if n < 0 {
			return "", verr("%s must not be negative", a.Name)
		}
		if a.Max > 0 && n > a.Max {
			return "", verr("%s must be at most %d", a.Name, a.Max)
		}
		return strconv.Itoa(n), nil
	case KindBool:
		b, ok := v.(bool)
		if !ok {
			return "", verr("%s must be a boolean", a.Name)
		}
		return strconv.FormatBool(b), nil
	case KindDate:
		s, ok := v.(string)
		if !ok {
			return "", verr("%s must be a date string yyyy-MM-dd", a.Name)
		}
		if _, err := time.Parse(dateLayout, s); err != nil || len(s) != len(dateLayout) {
			return "", verr("%s must be a valid date in yyyy-MM-dd format", a.Name)
		}
		return s, nil
	case KindCSV:
		var parts []string
		switch t := v.(type) {
		case string:
			parts = strings.Split(t, ",")
		case []any:
			for _, e := range t {
				es, ok := e.(string)
				if !ok {
					return "", verr("%s must be a comma-separated string or an array of strings", a.Name)
				}
				parts = append(parts, es)
			}
		default:
			return "", verr("%s must be a comma-separated string", a.Name)
		}
		var out []string
		for _, p := range parts {
			p = strings.TrimSpace(p)
			if p == "" {
				continue
			}
			if !rx(a.pattern()).MatchString(p) {
				return "", verr("%s has an invalid element (expected pattern %s)", a.Name, a.pattern())
			}
			out = append(out, p)
		}
		if len(out) == 0 {
			return "", verr("%s must contain at least one value", a.Name)
		}
		if len(out) > maxCSVElements {
			return "", verr("%s accepts at most %d values", a.Name, maxCSVElements)
		}
		return strings.Join(out, ","), nil
	default:
		s, ok := v.(string)
		if !ok {
			return "", verr("%s must be a string", a.Name)
		}
		if len(s) > maxStringLen {
			return "", verr("%s is too long (max %d characters)", a.Name, maxStringLen)
		}
		if !rx(a.pattern()).MatchString(s) {
			return "", verr("%s is invalid (expected pattern %s)", a.Name, a.pattern())
		}
		if len(a.Enum) > 0 {
			ok := false
			for _, e := range a.Enum {
				if e == s {
					ok = true
				}
			}
			if !ok {
				return "", verr("%s must be one of: %s", a.Name, strings.Join(a.Enum, ", "))
			}
		}
		return s, nil
	}
}

// expand substitutes {name} placeholders with url.PathEscape'd values.
func (s Spec) expand(params map[string]string) string {
	p := s.PathTemplate
	for k, v := range params {
		p = strings.ReplaceAll(p, "{"+k+"}", url.PathEscape(v))
	}
	return p
}

// Handler returns the generic MCP tool handler for the Spec.
func (s Spec) Handler(cfg config.Config, client *gateway.Client, aud *audit.Logger) mcp.ToolHandler {
	return func(ctx context.Context, req *mcp.CallToolRequest) (*mcp.CallToolResult, error) {
		start := time.Now()
		ev := audit.Event{Tool: s.Name, Group: s.Group, UserLabel: cfg.UserLabel}
		finish := func(r *mcp.CallToolResult) (*mcp.CallToolResult, error) {
			ev.DurationMs = time.Since(start).Milliseconds()
			if aud != nil {
				aud.Record(ev)
			}
			return r, nil
		}
		fail := func(class, msg string) (*mcp.CallToolResult, error) {
			ev.ErrorClass = class
			return finish(errResult(msg))
		}

		var raw json.RawMessage
		if req != nil && req.Params != nil {
			raw = req.Params.Arguments
		}
		in, err := decodeArgs(raw)
		if err != nil {
			return fail("validation", err.Error())
		}
		ev.Args = auditArgs(in)
		params, q, maxItems, err := s.validate(in, cfg.MaxItems)
		if err != nil {
			return fail("validation", err.Error())
		}
		path := s.expand(params)
		ev.Endpoint = path
		if len(q) > 0 {
			ev.Endpoint += "?" + q.Encode()
		}

		resp, err := client.GetWithAccept(ctx, path, q, s.Accept)
		if err != nil {
			if ge, ok := err.(*gateway.Error); ok {
				ev.Status = ge.Status
				return fail(ge.Class, ge.Message)
			}
			return fail("network", "gateway request failed")
		}
		ev.Status = resp.Status
		out, meta, err := shape.ShapeWith(resp.Body, maxItems, cfg.MaxResponseBytes, cfg.Cookie.Reveal())
		if err != nil {
			return fail("shape", "could not process the gateway response")
		}
		ev.Bytes = len(out)
		ev.Truncated = meta.Truncated
		return finish(&mcp.CallToolResult{Content: []mcp.Content{&mcp.TextContent{Text: string(out)}}})
	}
}

func errResult(msg string) *mcp.CallToolResult {
	return &mcp.CallToolResult{IsError: true, Content: []mcp.Content{&mcp.TextContent{Text: msg}}}
}

// auditArgs keeps primitive argument values only, capped in length. No tool
// argument carries a credential; redaction of values is still length-bounded.
func auditArgs(in map[string]any) map[string]any {
	out := make(map[string]any, len(in))
	for k, v := range in {
		switch t := v.(type) {
		case string:
			if len(t) > 100 {
				t = t[:100]
			}
			out[k] = t
		case json.Number, bool:
			out[k] = t
		default:
			out[k] = "(complex)"
		}
	}
	return out
}

// Package shape redacts sensitive keys and bounds the size of gateway responses.
package shape

import (
	"bytes"
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
	"unicode/utf8"
)

var sensitiveKey = regexp.MustCompile(`(?i)externalId|secret|password|token|apiKey|accessKey|privateKey|credential|masterKey`)

// listKeys are the object fields checked, in order, for the array to truncate.
var listKeys = []string{"content", "items", "data", "findings", "results"}

// Meta describes what Shape did to a response.
type Meta struct {
	Truncated     bool   `json:"truncated"`
	TotalItems    int    `json:"totalItems"`
	ReturnedItems int    `json:"returnedItems"`
	Hint          string `json:"hint,omitempty"`
}

// Shape redacts sensitive keys, caps array length to maxItems and the output
// to maxBytes. Truncated JSON results carry an "_mcp" metadata object.
// Non-JSON bodies are truncated as text.
func Shape(body []byte, maxItems, maxBytes int) ([]byte, Meta, error) {
	return ShapeWith(body, maxItems, maxBytes)
}

// ShapeWith is Shape plus extra literal secrets (for example the session
// cookie value) that are scrubbed from non-JSON bodies.
func ShapeWith(body []byte, maxItems, maxBytes int, literals ...string) ([]byte, Meta, error) {
	if maxItems <= 0 || maxBytes <= 0 {
		return nil, Meta{}, fmt.Errorf("shape: maxItems and maxBytes must be positive")
	}
	dec := json.NewDecoder(bytes.NewReader(body))
	dec.UseNumber()
	var v any
	if err := dec.Decode(&v); err != nil || dec.More() {
		return truncateText(redactText(body, literals), maxBytes)
	}
	v = redact(v)

	var (
		arr    []any
		setArr func([]any) any
		meta   Meta
	)
	switch t := v.(type) {
	case []any:
		arr = t
		setArr = func(a []any) any { return map[string]any{"items": a} }
	case map[string]any:
		for _, k := range listKeys {
			if a, ok := t[k].([]any); ok {
				arr = a
				key := k
				setArr = func(a []any) any { t[key] = a; return t }
				break
			}
		}
	}
	if setArr == nil {
		out, err := marshal(v)
		if err != nil {
			return nil, Meta{}, err
		}
		if len(out) <= maxBytes {
			return out, Meta{}, nil
		}
		return truncateText(out, maxBytes)
	}

	total := len(arr)
	n := total
	if n > maxItems {
		n = maxItems
	}
	for {
		meta = Meta{TotalItems: total, ReturnedItems: n, Truncated: n < total}
		doc := setArr(arr[:n])
		if meta.Truncated {
			meta.Hint = hint(total, n)
			doc = withMeta(doc, meta)
		}
		out, err := marshal(doc)
		if err != nil {
			return nil, Meta{}, err
		}
		if len(out) <= maxBytes {
			return out, meta, nil
		}
		if n == 0 {
			return truncateText(out, maxBytes)
		}
		n /= 2
	}
}

func hint(total, n int) string {
	return fmt.Sprintf("showing %d of %d items; narrow the query (accountId, filters) or page with page/size", n, total)
}

func withMeta(doc any, m Meta) any {
	if obj, ok := doc.(map[string]any); ok {
		obj["_mcp"] = m
		return obj
	}
	return doc
}

func marshal(v any) ([]byte, error) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimRight(buf.Bytes(), "\n"), nil
}

func redact(v any) any {
	switch t := v.(type) {
	case map[string]any:
		for k, val := range t {
			if sensitiveKey.MatchString(k) {
				delete(t, k)
				continue
			}
			t[k] = redact(val)
		}
		return t
	case []any:
		for i := range t {
			t[i] = redact(t[i])
		}
		return t
	}
	return v
}

func truncateText(b []byte, maxBytes int) ([]byte, Meta, error) {
	if len(b) <= maxBytes {
		return b, Meta{}, nil
	}
	cut := b[:maxBytes]
	for len(cut) > 0 && !utf8.Valid(cut) {
		cut = cut[:len(cut)-1]
	}
	out := append(append([]byte{}, cut...), []byte(fmt.Sprintf("\n...[truncated: %d of %d bytes shown]", len(cut), len(b)))...)
	return out, Meta{Truncated: true, Hint: "response was cut at the byte limit; narrow the query"}, nil
}

const redactedText = "[REDACTED]"

var textPatterns = []struct {
	re   *regexp.Regexp
	repl string
}{
	// Authorization / Cookie style header lines, whole value to end of line.
	{regexp.MustCompile(`(?i)\b(authorization|proxy-authorization|cookie|set-cookie|x-api-key)(["']?\s*[:=]\s*)[^\r\n]*`), "${1}${2}" + redactedText},
	{regexp.MustCompile(`(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+`), "Bearer " + redactedText},
	{regexp.MustCompile(`(?i)\bbasic\s+[A-Za-z0-9+/=]{8,}`), "Basic " + redactedText},
	// JSON-ish "key": "value" (also cut off mid-value) and key=value pairs for sensitive keys.
	{regexp.MustCompile(`(?i)(["']?[A-Za-z0-9_.-]*(?:externalId|secret|password|passwd|token|apiKey|accessKey|privateKey|credential|masterKey|session|jsessionid)[A-Za-z0-9_.-]*["']?\s*[:=]\s*)(?:"(?:[^"\\]|\\.)*"?|'[^']*'?|[^\s,;&<>"'}\]]+)`), "${1}\"" + redactedText + "\""},
	{regexp.MustCompile(`\beyJ[A-Za-z0-9_-]{5,}\.[A-Za-z0-9_-]{5,}\.[A-Za-z0-9_-]*`), redactedText},
	{regexp.MustCompile(`\b(?:AKIA|ASIA)[A-Z0-9]{16}\b`), redactedText},
}

// redactText scrubs known secret patterns and the given literals from a
// non-JSON body. It runs before truncation so a secret cut by the byte limit
// is never partially exposed.
func redactText(b []byte, literals []string) []byte {
	s := string(b)
	lits := literalVariants(literals)
	for _, l := range lits {
		s = strings.ReplaceAll(s, l, redactedText)
	}
	for _, p := range textPatterns {
		s = p.re.ReplaceAllString(s, p.repl)
	}
	return []byte(s)
}

// literalVariants expands each literal (e.g. "JSESSIONID=abc; X=y") into the
// whole string plus every cookie-pair value, longest first, ignoring short ones.
func literalVariants(literals []string) []string {
	seen := map[string]bool{}
	var out []string
	add := func(v string) {
		if v = strings.TrimSpace(v); len(v) >= 4 && !seen[v] {
			seen[v] = true
			out = append(out, v)
		}
	}
	for _, l := range literals {
		add(l)
		for _, pair := range strings.Split(l, ";") {
			add(pair)
			if i := strings.Index(pair, "="); i >= 0 {
				add(pair[i+1:])
			}
		}
	}
	sort.Slice(out, func(i, j int) bool { return len(out[i]) > len(out[j]) })
	return out
}

package shape

import (
	"encoding/json"
	"fmt"
	"strings"
	"testing"
)

func TestRedactNested(t *testing.T) {
	in := `{"name":"a","externalId":"X","nested":{"apiKey":"k","Password":"p","ok":1,"list":[{"accessKey":"a","v":2}]},"roleArn":"arn:x","clientToken":"t"}`
	out, meta, err := Shape([]byte(in), 50, 10000)
	if err != nil || meta.Truncated {
		t.Fatal(err, meta)
	}
	s := string(out)
	for _, bad := range []string{"externalId", "apiKey", "Password", "accessKey", "clientToken", `"X"`} {
		if strings.Contains(s, bad) {
			t.Fatalf("%s not redacted: %s", bad, s)
		}
	}
	for _, good := range []string{`"name":"a"`, `"roleArn":"arn:x"`, `"ok":1`, `"v":2`} {
		if !strings.Contains(s, good) {
			t.Fatalf("lost %s: %s", good, s)
		}
	}
}

func items(n int) string {
	parts := make([]string, n)
	for i := range parts {
		parts[i] = fmt.Sprintf(`{"id":%d}`, i)
	}
	return "[" + strings.Join(parts, ",") + "]"
}

func TestTopLevelArrayTruncation(t *testing.T) {
	out, meta, err := Shape([]byte(items(120)), 50, 100000)
	if err != nil {
		t.Fatal(err)
	}
	if !meta.Truncated || meta.TotalItems != 120 || meta.ReturnedItems != 50 || meta.Hint == "" {
		t.Fatalf("%+v", meta)
	}
	var doc struct {
		Items []map[string]any `json:"items"`
		MCP   Meta             `json:"_mcp"`
	}
	if err := json.Unmarshal(out, &doc); err != nil || len(doc.Items) != 50 || !doc.MCP.Truncated || doc.MCP.TotalItems != 120 {
		t.Fatalf("%v %s", err, out)
	}
}

func TestContentArrayAndNumbersPreserved(t *testing.T) {
	in := `{"content":` + items(10) + `,"totalElements":12345678901234567890,"other":[1,2,3]}`
	out, meta, _ := Shape([]byte(in), 3, 100000)
	if meta.ReturnedItems != 3 || meta.TotalItems != 10 {
		t.Fatalf("%+v", meta)
	}
	if !strings.Contains(string(out), "12345678901234567890") || !strings.Contains(string(out), `"other":[1,2,3]`) {
		t.Fatalf("%s", out)
	}
}

func TestShrinkToByteLimit(t *testing.T) {
	big := make([]string, 40)
	for i := range big {
		big[i] = fmt.Sprintf(`{"d":"%s"}`, strings.Repeat("x", 200))
	}
	in := `{"findings":[` + strings.Join(big, ",") + `]}`
	out, meta, _ := Shape([]byte(in), 50, 2000)
	if len(out) > 2000 || !meta.Truncated || meta.ReturnedItems >= 40 || meta.ReturnedItems == 0 {
		t.Fatalf("len=%d %+v", len(out), meta)
	}
	if !json.Valid(out) {
		t.Fatal("output must stay valid JSON")
	}
}

func TestSmallPassesUnchanged(t *testing.T) {
	out, meta, _ := Shape([]byte(`{"a":[1,2]}`), 50, 1000)
	if meta.Truncated || string(out) != `{"a":[1,2]}` {
		t.Fatalf("%s %+v", out, meta)
	}
}

func TestNonJSONTruncatedAsText(t *testing.T) {
	out, meta, err := Shape([]byte(strings.Repeat("é", 500)), 50, 101)
	if err != nil || !meta.Truncated || !strings.Contains(string(out), "truncated") {
		t.Fatalf("%v %+v", err, meta)
	}
	short, meta, _ := Shape([]byte("plain text"), 50, 100)
	if meta.Truncated || string(short) != "plain text" {
		t.Fatalf("%s", short)
	}
}

func TestHugeObjectWithoutArrayFallsBackToText(t *testing.T) {
	in := `{"blob":"` + strings.Repeat("y", 5000) + `"}`
	out, meta, _ := Shape([]byte(in), 50, 1000)
	if !meta.Truncated || len(out) > 1100 {
		t.Fatalf("len=%d %+v", len(out), meta)
	}
}

func TestBadLimits(t *testing.T) {
	if _, _, err := Shape([]byte("{}"), 0, 10); err == nil {
		t.Fatal("expected error")
	}
}

func TestNonJSONBodiesRedacted(t *testing.T) {
	const cookie = "JSESSIONID=sekret-session-value"
	cases := []struct {
		name     string
		body     string
		maxBytes int
		banned   []string
		keep     string
		truncate bool
	}{
		{"plain text with bearer and cookie value", "upstream failed for user; Authorization: Bearer abc.def.ghi\nretry with sekret-session-value later", 10000,
			[]string{"abc.def.ghi", "sekret-session-value"}, "upstream failed", false},
		{"html error page", `<html><body><h1>502</h1><p>password=hunter2 token: tok123</p><script>var s="JSESSIONID=sekret-session-value"</script></body></html>`, 10000,
			[]string{"hunter2", "tok123", "sekret-session-value"}, "<h1>502</h1>", false},
		{"truncated json", `{"name":"a","apiKey":"AKIAABCDEFGHIJKLMNOP","items":[{"id":1},{"id":`, 10000,
			[]string{"AKIAABCDEFGHIJKLMNOP"}, `"name":"a"`, false},
		{"truncated json with cut-off secret value", `{"name":"a","clientSecret":"abcdef-unterminated`, 10000,
			[]string{"abcdef-unterminated"}, `"name":"a"`, false},
		{"set-cookie header in body", "Set-Cookie: JSESSIONID=zzz999; Path=/\nok", 10000,
			[]string{"zzz999"}, "ok", false},
		{"truncation still applies", strings.Repeat("x", 500) + " password=hunter2", 100,
			[]string{"hunter2"}, "[truncated", true},
		{"secret straddling the byte limit", strings.Repeat("x", 90) + " token=supersecretvalue", 100,
			[]string{"supersecret", "secretvalue"}, "[truncated", true},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			out, meta, err := ShapeWith([]byte(c.body), 50, c.maxBytes, cookie)
			if err != nil {
				t.Fatal(err)
			}
			s := string(out)
			for _, bad := range c.banned {
				if strings.Contains(s, bad) {
					t.Fatalf("%q leaked: %s", bad, s)
				}
			}
			if !strings.Contains(s, c.keep) {
				t.Fatalf("missing %q: %s", c.keep, s)
			}
			if meta.Truncated != c.truncate {
				t.Fatalf("truncated=%v want %v", meta.Truncated, c.truncate)
			}
		})
	}
}

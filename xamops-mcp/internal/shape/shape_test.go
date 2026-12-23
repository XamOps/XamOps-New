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

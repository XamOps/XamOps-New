package tools

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"reflect"
	"sort"
	"strings"
	"testing"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"github.com/xamops/mcp/internal/audit"
	"github.com/xamops/mcp/internal/config"
	"github.com/xamops/mcp/internal/gateway"
)

func namesOf(group string) []string {
	var out []string
	for _, s := range All() {
		if group == "" || s.Group == group {
			out = append(out, s.Name)
		}
	}
	sort.Strings(out)
	return out
}

func TestToolCounts(t *testing.T) {
	want := map[string]int{"shared": 5, "ops": 21, "finops": 13, "secops": 15}
	for g, n := range want {
		if got := len(namesOf(g)); got != n {
			t.Errorf("group %s: %d tools, want %d", g, got, n)
		}
	}
	if len(namesOf("")) != 54 {
		t.Errorf("total = %d", len(namesOf("")))
	}
}

func TestEveryToolHasACaseAndUniqueName(t *testing.T) {
	covered := map[string]bool{}
	for _, cs := range [][]toolCase{sharedCases, opsCases, finopsCases, secopsCases} {
		for _, c := range cs {
			covered[c.Tool] = true
		}
	}
	seen := map[string]bool{}
	for _, s := range All() {
		if seen[s.Name] {
			t.Errorf("duplicate tool %s", s.Name)
		}
		seen[s.Name] = true
		if !covered[s.Name] {
			t.Errorf("tool %s has no endpoint case", s.Name)
		}
		if !strings.HasPrefix(s.PathTemplate, "/") || s.Description == "" {
			t.Errorf("tool %s: bad path or empty description", s.Name)
		}
	}
}

func TestListToolsMatchesEnabledGroups(t *testing.T) {
	for _, groups := range [][]string{{"shared"}, {"ops", "secops"}, {"shared", "ops", "finops", "secops"}} {
		e := newEnv(t, groups, nil, 200, `{}`)
		var want []string
		for _, g := range groups {
			want = append(want, namesOf(g)...)
		}
		sort.Strings(want)
		if got := e.toolNames(); !reflect.DeepEqual(got, want) {
			t.Errorf("groups %v: tools mismatch\n got %v\nwant %v", groups, got, want)
		}
	}
}

func TestDisableToolsRemovesOnlyThoseTools(t *testing.T) {
	e := newEnv(t, []string{"ops", "finops"}, []string{"get_incident", "list_budgets"}, 200, `{}`)
	got := e.toolNames()
	for _, n := range got {
		if n == "get_incident" || n == "list_budgets" {
			t.Errorf("%s should be disabled", n)
		}
	}
	if len(got) != 21+13-2 {
		t.Errorf("tool count = %d", len(got))
	}
}

func TestDisableUnknownToolIsAnError(t *testing.T) {
	cfg := config.Config{Groups: []string{"ops"}, DisabledTools: []string{"no_such_tool"}}
	if _, err := Enabled(cfg); err == nil {
		t.Fatal("expected error for unknown disabled tool")
	}
}

func TestToolsAreReadOnlyAndSchemasStrict(t *testing.T) {
	e := newEnv(t, []string{"shared", "ops", "finops", "secops"}, nil, 200, `{}`)
	res, err := e.cs.ListTools(context.Background(), nil)
	if err != nil {
		t.Fatal(err)
	}
	for _, tl := range res.Tools {
		if tl.Annotations == nil || !tl.Annotations.ReadOnlyHint {
			t.Errorf("%s: ReadOnlyHint not set", tl.Name)
		}
		b, _ := json.Marshal(tl.InputSchema)
		var m map[string]any
		_ = json.Unmarshal(b, &m)
		if m["type"] != "object" || m["additionalProperties"] != false {
			t.Errorf("%s: schema not a closed object: %s", tl.Name, b)
		}
		props, _ := m["properties"].(map[string]any)
		if _, ok := props["forceRefresh"]; ok {
			t.Errorf("%s exposes forceRefresh", tl.Name)
		}
		if _, ok := props["maxItems"]; !ok {
			t.Errorf("%s lacks maxItems", tl.Name)
		}
	}
}

func TestDescriptionsExplainAccountIDs(t *testing.T) {
	for _, s := range All() {
		hasAcct := false
		for _, a := range s.Args {
			if a.Name == "accountId" {
				hasAcct = true
			}
		}
		if hasAcct && !strings.Contains(s.Description, "accountId") {
			t.Errorf("%s: description does not explain accountId", s.Name)
		}
	}
}

func TestTruncationAppliesAndIsReported(t *testing.T) {
	var items []string
	for i := 0; i < 120; i++ {
		items = append(items, `{"id":`+itoa(i)+`}`)
	}
	body := `{"content":[` + strings.Join(items, ",") + `],"totalElements":120}`
	e := newEnv(t, []string{"shared"}, nil, 200, body)

	check := func(args map[string]any, wantReturned int) {
		t.Helper()
		res := e.call("list_resources", args)
		if res.IsError {
			t.Fatalf("error: %s", text(res))
		}
		var m struct {
			Content []any `json:"content"`
			MCP     struct {
				Truncated     bool `json:"truncated"`
				TotalItems    int  `json:"totalItems"`
				ReturnedItems int  `json:"returnedItems"`
			} `json:"_mcp"`
		}
		if err := json.Unmarshal([]byte(text(res)), &m); err != nil {
			t.Fatal(err)
		}
		if len(m.Content) != wantReturned || !m.MCP.Truncated || m.MCP.TotalItems != 120 || m.MCP.ReturnedItems != wantReturned {
			t.Errorf("returned=%d meta=%+v", len(m.Content), m.MCP)
		}
	}
	check(map[string]any{"accountId": "1"}, 50)
	check(map[string]any{"accountId": "1", "maxItems": 10}, 10)
	if res := e.call("list_resources", map[string]any{"accountId": "1", "maxItems": 201}); !res.IsError {
		t.Error("maxItems above 200 must be rejected")
	}
}

func itoa(i int) string {
	b, _ := json.Marshal(i)
	return string(b)
}

func TestGatewayErrorsBecomeToolErrors(t *testing.T) {
	cases := []struct {
		status int
		body   string
		want   string
	}{
		{401, ``, "session expired"},
		{403, `{"message":"permission gap: ec2:Describe"}`, "permission gap"},
		{404, ``, "404"},
		{500, `boom`, "500"},
	}
	for _, c := range cases {
		e := newEnv(t, []string{"shared"}, nil, c.status, c.body)
		res := e.call("list_cloud_accounts", nil)
		if !res.IsError || !strings.Contains(text(res), c.want) {
			t.Errorf("status %d: isError=%v text=%q", c.status, res.IsError, text(res))
		}
		if strings.Contains(text(res), "sekret") {
			t.Errorf("cookie leaked in error text")
		}
	}
}

func TestAuditLinePerCallWithoutCookie(t *testing.T) {
	e := newEnv(t, []string{"ops"}, nil, 200, `{"ok":true}`)
	e.call("get_k8s_cluster", map[string]any{"cluster": clu, "accountId": a12})
	e.call("get_k8s_cluster", map[string]any{"cluster": "bad/name", "accountId": a12}) // validation failure is audited too
	lines := strings.Split(strings.TrimSpace(e.audit.String()), "\n")
	if len(lines) != 2 {
		t.Fatalf("want 2 audit lines, got %d: %s", len(lines), e.audit.String())
	}
	var first map[string]any
	if err := json.Unmarshal([]byte(lines[0]), &first); err != nil {
		t.Fatal(err)
	}
	if first["tool"] != "get_k8s_cluster" || first["group"] != "ops" || first["user_label"] != "tester" ||
		first["endpoint"] != "/api/xamops/k8s/prod-eks/details?accountId="+a12 {
		t.Errorf("audit record: %v", first)
	}
	if !strings.Contains(lines[1], `"error_class":"validation"`) {
		t.Errorf("second line: %s", lines[1])
	}
	if strings.Contains(e.audit.String(), "sekret") || strings.Contains(strings.ToLower(e.audit.String()), "cookie") {
		t.Error("audit output contains cookie material")
	}
}

func TestSessionCookieFileIsReReadPerRequest(t *testing.T) {
	var got []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got = append(got, r.Header.Get("Cookie"))
		_, _ = w.Write([]byte(`{}`))
	}))
	defer srv.Close()
	dir := t.TempDir()
	f := dir + "/cookie"
	write := func(v string) {
		if err := writeFile(f, v); err != nil {
			t.Fatal(err)
		}
	}
	write("JSESSIONID=one")
	cfg := config.Config{BaseURL: srv.URL, CookieFile: f, Groups: []string{"shared"}, MaxItems: 50, MaxResponseBytes: 16384, Timeout: config.DefaultTimeout}
	spec := sharedSpecs[0]
	h := spec.Handler(cfg, gateway.New(cfg), audit.New(&bytes.Buffer{}))
	req := &mcp.CallToolRequest{Params: &mcp.CallToolParamsRaw{Name: spec.Name}}
	_, _ = h(context.Background(), req)
	write("JSESSIONID=two")
	_, _ = h(context.Background(), req)
	if !reflect.DeepEqual(got, []string{"JSESSIONID=one", "JSESSIONID=two"}) {
		t.Errorf("cookies = %v", got)
	}
}

func writeFile(p, v string) error { return os.WriteFile(p, []byte(v), 0o600) }

package tools

import (
	"io/fs"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

func allCases() []toolCase {
	var all []toolCase
	all = append(all, sharedCases...)
	all = append(all, opsCases...)
	all = append(all, finopsCases...)
	all = append(all, secopsCases...)
	return all
}

// Every tool, called with valid arguments, must issue exactly one GET and never
// send the forceRefresh query key.
func TestEveryToolIssuesOnlyGET(t *testing.T) {
	cases := allCases()
	seen := map[string]bool{}
	for _, c := range cases {
		seen[c.Tool] = true
	}
	for _, s := range All() {
		if !seen[s.Name] {
			t.Errorf("tool %s has no sample call in the read-only test", s.Name)
		}
	}
	for _, c := range cases {
		t.Run(c.Tool, func(t *testing.T) {
			e := newEnv(t, []string{"shared", "ops", "finops", "secops"}, nil, 200, `{"ok":true}`)
			res := e.call(c.Tool, c.Args)
			if res.IsError {
				t.Fatalf("unexpected error: %s", text(res))
			}
			reqs := e.requests()
			if len(reqs) != 1 {
				t.Fatalf("want 1 gateway request, got %d", len(reqs))
			}
			if reqs[0].Method != http.MethodGet {
				t.Fatalf("non-GET request: %s", reqs[0].Method)
			}
			q, err := url.ParseQuery(reqs[0].RawQuery)
			if err != nil {
				t.Fatalf("query: %v", err)
			}
			for k := range q {
				if strings.EqualFold(k, "forceRefresh") {
					t.Fatalf("forceRefresh sent to the gateway")
				}
			}
		})
	}
}

// A caller cannot smuggle forceRefresh in: unknown arguments are rejected before any request.
func TestForceRefreshArgumentRejected(t *testing.T) {
	e := newEnv(t, []string{"finops"}, nil, 200, `{}`)
	res := e.call("list_budgets", map[string]any{"accountId": a12, "forceRefresh": true})
	if !res.IsError {
		t.Fatalf("forceRefresh argument accepted")
	}
	if n := len(e.requests()); n != 0 {
		t.Fatalf("gateway called %d times", n)
	}
}

var (
	mutatingRx  = regexp.MustCompile(`MethodPost|MethodPut|MethodDelete|MethodPatch|"POST"|"PUT"|"DELETE"|"PATCH"`)
	newRequestR = regexp.MustCompile(`http\.NewRequest(WithContext)?\(`)
)

// Source scan: no mutating HTTP method anywhere and a single request constructor.
func TestSourceHasNoMutatingMethods(t *testing.T) {
	root, err := filepath.Abs("../..")
	if err != nil {
		t.Fatal(err)
	}
	files, requests := 0, 0
	err = filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if d.IsDir() || !strings.HasSuffix(p, ".go") || strings.HasSuffix(p, "_test.go") {
			return nil
		}
		b, err := os.ReadFile(p)
		if err != nil {
			return err
		}
		files++
		rel, _ := filepath.Rel(root, p)
		if m := mutatingRx.Find(b); m != nil {
			t.Errorf("%s contains mutating method reference %s", rel, m)
		}
		requests += len(newRequestR.FindAll(b, -1))
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	if files < 10 {
		t.Fatalf("scanned only %d files, wrong root %s", files, root)
	}
	if requests != 1 {
		t.Fatalf("found %d http.NewRequest call sites, want exactly 1", requests)
	}
}

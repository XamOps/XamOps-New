package collector

import (
	"strings"
	"testing"
)

// TestPostgresIndexUsage asserts the query shape (PERF-13): pick the top-N candidates by the cheap
// relpages catalog proxy (joined via indexrelid), then size only those by indexrelid OID.
func TestPostgresIndexUsage(t *testing.T) {
	q := postgresIndexUsageQuery

	if !strings.Contains(q, "JOIN pg_class ci ON ci.oid = s.indexrelid") {
		t.Errorf("expected pg_class join on indexrelid:\n%s", q)
	}
	if !strings.Contains(q, "ci.relpages DESC") {
		t.Errorf("expected relpages catalog proxy in the candidate ordering:\n%s", q)
	}
	if !strings.Contains(q, "LIMIT 200") {
		t.Errorf("expected LIMIT 200 candidate prefilter:\n%s", q)
	}
	if !strings.Contains(q, "pg_relation_size(sub.indexrelid)") {
		t.Errorf("expected exact sizing by indexrelid OID:\n%s", q)
	}
	if !strings.Contains(q, "s.idx_scan ASC") {
		t.Errorf("expected least-used-first intent preserved (idx_scan ASC):\n%s", q)
	}
}

// Constraint indexes (primary key, unique, exclusion) are never reported as unused: dropping one
// would drop the constraint. The queries read the flags and sort drop candidates first.
func TestIndexUsageConstraintFlags(t *testing.T) {
	cases := []struct {
		name string
		u    DbIndexUsage
		want bool
	}{
		{"plain index, no scans", DbIndexUsage{IdxScan: 0}, true},
		{"plain index, scanned", DbIndexUsage{IdxScan: 5}, false},
		{"primary key, no scans", DbIndexUsage{IdxScan: 0, IsPrimary: true, IsUnique: true, BacksConstraint: true}, false},
		{"unique index without a constraint", DbIndexUsage{IdxScan: 0, IsUnique: true}, false},
		{"exclusion constraint", DbIndexUsage{IdxScan: 0, BacksConstraint: true}, false},
	}
	for _, c := range cases {
		if got := unusedAndDroppable(c.u); got != c.want {
			t.Errorf("%s: unusedAndDroppable = %v, want %v", c.name, got, c.want)
		}
	}
	for _, want := range []string{"JOIN pg_index i ON i.indexrelid = s.indexrelid", "i.indisprimary", "c.conindid = sub.indexrelid", "(i.indisunique OR i.indisprimary) ASC"} {
		if !strings.Contains(postgresIndexUsageQuery, want) {
			t.Errorf("postgres index query is missing %q", want)
		}
	}
	for _, want := range []string{"NON_UNIQUE = 0", "t.INDEX_NAME = 'PRIMARY'", "ORDER BY is_unique ASC"} {
		if !strings.Contains(mysqlIndexUsageQuery, want) {
			t.Errorf("mysql index query is missing %q", want)
		}
	}
}

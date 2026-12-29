package collector

import (
	"strings"
	"testing"
	"time"
)

func TestObfuscateSQLRemovesLiterals(t *testing.T) {
	cases := []struct{ engine, in, want string }{
		{"postgres", "SELECT * FROM users WHERE email = 'a@b.com' AND id = 42", "SELECT * FROM users WHERE email = ? AND id = ?"},
		{"postgres", "SELECT * FROM t WHERE id IN (1, 2, 3)", "SELECT * FROM t WHERE id IN (?)"},
		{"postgres", "SELECT * FROM t WHERE a = $1 AND b = 'it''s'", "SELECT * FROM t WHERE a = $1 AND b = ?"},
		{"postgres", "SELECT $$secret body$$, $fn$x$fn$ FROM t", "SELECT ?, ? FROM t"},
		{"postgres", `SELECT "Order"."id" FROM "Order" WHERE note = E'a\'b'`, `SELECT "Order"."id" FROM "Order" WHERE note = ?`},
		{"postgres", "SELECT x FROM t -- user 123\nWHERE y = -1.5e3", "SELECT x FROM t WHERE y = ?"},
		{"postgres", "SELECT /* card 4111 */ col1, t2.c3 FROM t2", "SELECT col1, t2.c3 FROM t2"},
		{"postgres", "UPDATE t SET n = n-1 WHERE id = 0x1F", "UPDATE t SET n = n-? WHERE id = ?"},
		{"mysql", `SELECT * FROM t WHERE name = "bob" AND age > 30`, "SELECT * FROM t WHERE name = ? AND age > ?"},
	}
	for _, c := range cases {
		if got := obfuscateSQL(c.in, c.engine); got != c.want {
			t.Errorf("obfuscateSQL(%q, %s)\n got %q\nwant %q", c.in, c.engine, got, c.want)
		}
	}
}

func TestObfuscateSQLTruncates(t *testing.T) {
	long := "SELECT " + strings.Repeat("col, ", 1000) + "x FROM t"
	got := obfuscateSQL(long, "postgres")
	if n := len([]rune(got)); n != sampleStatementChars+1 {
		t.Fatalf("want %d runes, got %d", sampleStatementChars+1, n)
	}
}

func TestPgActiveSessionsQueryByVersion(t *testing.T) {
	if q := pgActiveSessionsQuery(130000); strings.Contains(q, "query_id") {
		t.Error("PG13 has no query_id column")
	}
	if q := pgActiveSessionsQuery(160000); !strings.Contains(q, "query_id::text") || !strings.Contains(q, "backend_type") {
		t.Error("PG16 should read query_id and filter client backends")
	}
	if q := pgActiveSessionsQuery(90600); strings.Contains(q, "backend_type") {
		t.Error("PG9.6 has no backend_type")
	}
	if q := pgActiveSessionsQuery(160000); !strings.Contains(q, "state = 'active'") {
		t.Error("only active sessions count as load")
	}
}

func TestRecordAndFlushAveragesPerMinute(t *testing.T) {
	tg := &sessionTarget{alias: "db-0", engine: "postgres", host: "h:5432", minutes: map[int64]*minuteAcc{}, samples: map[string]*sampleSet{}}
	s := &ActiveSessionSampler{interval: 10 * time.Second, targets: []*sessionTarget{tg}}
	base := time.Date(2026, 12, 29, 10, 0, 0, 0, time.UTC)
	q := activeSession{waitCategory: "IO", waitEvent: "DataFileRead", user: "app", queryID: "123", statement: "SELECT ?", execKey: "1:a", durationMs: 50, startedAt: base}
	cpu := activeSession{waitCategory: "CPU", waitEvent: "CPU", user: "report", queryID: "456", statement: "SELECT ? FROM t", execKey: "2:b", durationMs: 900, startedAt: base}
	// Six reads in minute 10:00: two sessions in four of them, none in two.
	for i := 0; i < 6; i++ {
		var rows []activeSession
		if i < 4 {
			rows = []activeSession{q, cpu}
		}
		tg.record(rows, base.Add(time.Duration(i)*10*time.Second))
	}
	tg.record([]activeSession{q}, base.Add(70*time.Second)) // minute 10:01, still open

	minutes, samples := s.Flush(base.Add(75 * time.Second))
	if len(minutes) != 1 {
		t.Fatalf("want only the finished minute, got %d", len(minutes))
	}
	m := minutes[0]
	if m.Samples != 6 || m.Total != 1.333 {
		t.Errorf("samples=%d total=%v, want 6 and 1.333", m.Samples, m.Total)
	}
	if m.ByWait["IO"] != 0.667 || m.ByWait["CPU"] != 0.667 {
		t.Errorf("byWait = %v", m.ByWait)
	}
	if m.ByQuery["123"] != 0.667 || m.ByUser["report"] != 0.667 || m.ByEvent["IO: DataFileRead"] != 0.667 {
		t.Errorf("breakdowns = %v %v %v", m.ByQuery, m.ByUser, m.ByEvent)
	}
	// One execution seen in five reads is one sample, not five.
	if len(samples) != 2 {
		t.Fatalf("want 2 samples, got %d", len(samples))
	}
	again, _ := s.Flush(base.Add(80 * time.Second))
	if len(again) != 0 {
		t.Errorf("a flushed minute must not come back, got %d", len(again))
	}
}

func TestAveragedFoldsTail(t *testing.T) {
	sum := map[string]float64{}
	for i := 0; i < 15; i++ {
		sum[string(rune('a'+i))] = float64(15 - i)
	}
	got := averaged(sum, 1, 10, "(other)")
	if len(got) != 11 || got["(other)"] != 15 {
		t.Errorf("want 10 kept plus (other)=15, got %v", got)
	}
}

func TestStatementKey(t *testing.T) {
	if statementKey("987", "SELECT ?") != "987" {
		t.Error("engine id wins")
	}
	if k := statementKey("0", "SELECT ?"); !strings.HasPrefix(k, "text:") {
		t.Errorf("id 0 means none, got %q", k)
	}
	if statementKey("", "") != "(unknown)" {
		t.Error("no id and no text")
	}
}

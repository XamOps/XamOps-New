package collector

import (
	"context"
	"crypto/sha1"
	"database/sql"
	"encoding/hex"
	"fmt"
	"log"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"

	"github.com/xamops/agent/internal/config"
)

// Active-session sampler.
//
// The 5-minute collection cycle is far too coarse to show load over time: one pg_stat_activity
// snapshot every 5 minutes misses almost every statement. This sampler reads the active sessions
// every few seconds on its own connection and folds each read into one-minute buckets, so a push
// carries "average active sessions" per minute, split three ways: by wait (CPU, IO, Lock, Network,
// Other and the exact event), by statement (the same id pg_stat_statements / performance_schema
// digests use, so the server can join it to the statement table) and by database user.
//
// While it reads, it also keeps a few recent executions of each statement (user, application,
// wait, how long it had been running) as sample statements for the Queries drawer. Literals are
// replaced with ? before a sample is kept, so values from the application never leave the host.

const (
	sessionTopN            = 10              // statements / users / events kept per minute
	sessionMaxMinutes      = 180             // minutes held if pushes stop (bounded memory)
	samplesPerStatement    = 5               // executions kept per statement
	sampleStatementsPerDSN = 200             // statements with samples kept per database
	sampleMaxAge           = 24 * time.Hour  // samples older than this are dropped
	sampleStatementChars   = 2000            // statement text kept per sample
	sessionQueryTimeout    = 3 * time.Second // per read
)

// DbActiveSessionMinute is one minute of average active sessions for one database.
// Each map value is the average number of sessions in that state over the minute's reads.
type DbActiveSessionMinute struct {
	DSNAlias string             `json:"dsnAlias"`
	DBEngine string             `json:"dbEngine"`
	DBHost   string             `json:"dbHost"`
	Minute   string             `json:"minute"`  // start of the minute, RFC3339 UTC
	Samples  int                `json:"samples"` // reads that succeeded in this minute
	Total    float64            `json:"total"`   // average active sessions, all kinds
	ByWait   map[string]float64 `json:"byWait"`  // CPU | IO | Lock | Network | Other
	ByEvent  map[string]float64 `json:"byEvent"` // "IO: DataFileRead"; top 10, rest under "Other"
	ByQuery  map[string]float64 `json:"byQuery"` // statement id; top 10, rest under "(other)"
	ByUser   map[string]float64 `json:"byUser"`  // database user; top 10, rest under "(other)"
}

// DbQuerySample is one execution of a statement seen while sampling, literals removed.
type DbQuerySample struct {
	DSNAlias     string  `json:"dsnAlias"`
	DBEngine     string  `json:"dbEngine"`
	DBHost       string  `json:"dbHost"`
	QueryID      string  `json:"queryId,omitempty"`
	Statement    string  `json:"statement"`
	Database     string  `json:"database,omitempty"`
	User         string  `json:"user,omitempty"`
	Application  string  `json:"application,omitempty"`
	WaitCategory string  `json:"waitCategory"`
	WaitEvent    string  `json:"waitEvent,omitempty"`
	DurationMs   float64 `json:"durationMs"` // how long it had been running when last seen
	StartedAt    string  `json:"startedAt"`
	SeenAt       string  `json:"seenAt"`
}

// activeSession is one row of a read: one session running a statement.
type activeSession struct {
	waitCategory, waitEvent string
	user, app, database     string
	queryID, statement      string
	execKey                 string // identifies one execution across reads (pid + start)
	durationMs              float64
	startedAt               time.Time
}

type minuteAcc struct {
	samples int
	wait    map[string]float64
	event   map[string]float64
	query   map[string]float64
	user    map[string]float64
}

type sampleSet struct {
	lastSeen time.Time
	samples  []DbQuerySample // newest first
	execKeys []string        // parallel to samples
}

type sessionTarget struct {
	alias, engine, host, dsn string
	db                       *sql.DB
	versionNum               int
	failures                 int
	skip                     int
	minutes                  map[int64]*minuteAcc
	samples                  map[string]*sampleSet
}

// ActiveSessionSampler reads active sessions on a fixed interval for every SQL DSN.
type ActiveSessionSampler struct {
	interval time.Duration
	mu       sync.Mutex
	targets  []*sessionTarget
}

// startActiveSessionSampler starts the sampler for the configured SQL DSNs, or returns nil when
// the DB collector is off, there is no SQL DSN, or the interval is 0.
func startActiveSessionSampler(cfg *config.Config) *ActiveSessionSampler {
	if cfg == nil || !cfg.CollectorDB || cfg.DBActiveSessionSampleSecs <= 0 {
		return nil
	}
	s := newActiveSessionSampler(cfg.DBDSNs, time.Duration(cfg.DBActiveSessionSampleSecs)*time.Second)
	if s == nil {
		return nil
	}
	go s.run(context.Background())
	log.Printf("INFO: db-active-sessions: sampling %d database(s) every %s", len(s.targets), s.interval)
	return s
}

func newActiveSessionSampler(dsns []string, interval time.Duration) *ActiveSessionSampler {
	s := &ActiveSessionSampler{interval: interval}
	// Aliases follow the other DB collectors: db-<index among the SQL DSNs>.
	sqlDSNs := filterByEngine(dsns, "mysql", "postgres")
	for i, dsn := range sqlDSNs {
		engine, host, err := parseDSN(dsn)
		if err != nil || (engine != "postgres" && engine != "mysql") {
			continue
		}
		s.targets = append(s.targets, &sessionTarget{
			alias: fmt.Sprintf("db-%d", i), engine: engine, host: host, dsn: dsn,
			minutes: map[int64]*minuteAcc{}, samples: map[string]*sampleSet{},
		})
	}
	if len(s.targets) == 0 {
		return nil
	}
	return s
}

func (s *ActiveSessionSampler) run(ctx context.Context) {
	t := time.NewTicker(s.interval)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case now := <-t.C:
			for _, tg := range s.targets {
				s.sampleOne(ctx, tg, now.UTC())
			}
		}
	}
}

func (s *ActiveSessionSampler) sampleOne(ctx context.Context, tg *sessionTarget, now time.Time) {
	if tg.skip > 0 { // back off after repeated failures: one try per minute
		tg.skip--
		return
	}
	rows, err := tg.read(ctx)
	if err != nil {
		tg.failures++
		if tg.db != nil {
			_ = tg.db.Close()
			tg.db = nil
		}
		if tg.failures >= 3 {
			tg.skip = int(time.Minute / s.interval)
		}
		if tg.failures == 1 || tg.failures%30 == 0 {
			log.Printf("WARN: db-active-sessions: %s (%s): %v", tg.alias, tg.host, err)
		}
		return
	}
	tg.failures = 0
	s.mu.Lock()
	defer s.mu.Unlock()
	tg.record(rows, now)
}

func (tg *sessionTarget) read(ctx context.Context) ([]activeSession, error) {
	if tg.db == nil {
		db, err := sql.Open(tg.engine, tg.dsn)
		if err != nil {
			return nil, fmt.Errorf("open: %w", err)
		}
		db.SetMaxOpenConns(1)
		db.SetMaxIdleConns(1)
		db.SetConnMaxLifetime(30 * time.Minute)
		tg.db = db
		if tg.engine == "postgres" {
			vctx, cancel := context.WithTimeout(ctx, sessionQueryTimeout)
			_ = db.QueryRowContext(vctx, "SELECT current_setting('server_version_num')::int").Scan(&tg.versionNum)
			cancel()
		}
	}
	qctx, cancel := context.WithTimeout(ctx, sessionQueryTimeout)
	defer cancel()
	if tg.engine == "postgres" {
		return readPostgresSessions(qctx, tg.db, tg.versionNum)
	}
	return readMySQLSessions(qctx, tg.db)
}

// pgActiveSessionsQuery reads client sessions that are running a statement right now. query_id
// exists from PostgreSQL 14 (filled when compute_query_id is on, which pg_stat_statements turns
// on); backend_type from 10.
func pgActiveSessionsQuery(versionNum int) string {
	queryID := "''"
	if versionNum >= 140000 {
		queryID = "COALESCE(query_id::text, '')"
	}
	backend := ""
	if versionNum == 0 || versionNum >= 100000 {
		backend = "\n  AND backend_type = 'client backend'"
	}
	return `SELECT
  COALESCE(wait_event_type, ''),
  COALESCE(wait_event, ''),
  COALESCE(usename, ''),
  COALESCE(application_name, ''),
  COALESCE(datname, ''),
  ` + queryID + `,
  COALESCE(left(query, 4000), ''),
  COALESCE(EXTRACT(EPOCH FROM (clock_timestamp() - query_start)) * 1000, 0),
  pid::text || ':' || COALESCE(extract(epoch FROM query_start)::text, ''),
  COALESCE(query_start, now())
FROM pg_stat_activity
WHERE state = 'active'
  AND pid <> pg_backend_pid()` + backend
}

func readPostgresSessions(ctx context.Context, db *sql.DB, versionNum int) ([]activeSession, error) {
	rows, err := db.QueryContext(ctx, pgActiveSessionsQuery(versionNum))
	if err != nil {
		return nil, fmt.Errorf("query pg_stat_activity: %w", err)
	}
	defer rows.Close()
	var out []activeSession
	for rows.Next() {
		var a activeSession
		var waitType string
		if err := rows.Scan(&waitType, &a.waitEvent, &a.user, &a.app, &a.database, &a.queryID,
			&a.statement, &a.durationMs, &a.execKey, &a.startedAt); err != nil {
			continue
		}
		if waitType == "" {
			a.waitCategory, a.waitEvent = "CPU", "CPU"
		} else {
			a.waitCategory = categorizePostgresWait(waitType)
		}
		a.statement = obfuscateSQL(a.statement, "postgres")
		out = append(out, a)
	}
	return out, rows.Err()
}

// mysqlActiveSessionsQuery reads foreground threads running a statement, with the wait they are in.
// TIMER_WAIT of an unfinished statement is the time elapsed so far, in picoseconds.
const mysqlActiveSessionsQuery = `SELECT
  COALESCE(t.PROCESSLIST_USER, ''),
  COALESCE(t.PROCESSLIST_DB, ''),
  COALESCE(w.EVENT_NAME, ''),
  COALESCE(s.DIGEST, ''),
  COALESCE(LEFT(s.SQL_TEXT, 4000), ''),
  COALESCE(s.TIMER_WAIT, 0) / 1000000000,
  CONCAT(t.THREAD_ID, ':', COALESCE(s.EVENT_ID, 0))
FROM performance_schema.threads t
JOIN performance_schema.events_statements_current s
  ON s.THREAD_ID = t.THREAD_ID AND s.END_EVENT_ID IS NULL
LEFT JOIN performance_schema.events_waits_current w
  ON w.THREAD_ID = t.THREAD_ID AND w.END_EVENT_ID IS NULL
WHERE t.TYPE = 'FOREGROUND'
  AND t.PROCESSLIST_COMMAND = 'Query'
  AND t.PROCESSLIST_ID <> CONNECTION_ID()`

func readMySQLSessions(ctx context.Context, db *sql.DB) ([]activeSession, error) {
	rows, err := db.QueryContext(ctx, mysqlActiveSessionsQuery)
	if err != nil {
		return nil, fmt.Errorf("query performance_schema threads: %w", err)
	}
	defer rows.Close()
	now := time.Now().UTC()
	var out []activeSession
	for rows.Next() {
		var a activeSession
		var event string
		if err := rows.Scan(&a.user, &a.database, &event, &a.queryID, &a.statement, &a.durationMs, &a.execKey); err != nil {
			continue
		}
		if event == "" {
			a.waitCategory, a.waitEvent = "CPU", "CPU"
		} else {
			a.waitCategory, a.waitEvent = categorizeMySQLWait(event), event
		}
		a.startedAt = now.Add(-time.Duration(a.durationMs * float64(time.Millisecond)))
		a.statement = obfuscateSQL(a.statement, "mysql")
		out = append(out, a)
	}
	return out, rows.Err()
}

// record folds one read into its minute bucket and the sample reservoir. Caller holds s.mu.
func (tg *sessionTarget) record(rows []activeSession, now time.Time) {
	minute := now.Truncate(time.Minute).Unix()
	acc := tg.minutes[minute]
	if acc == nil {
		acc = &minuteAcc{wait: map[string]float64{}, event: map[string]float64{}, query: map[string]float64{}, user: map[string]float64{}}
		tg.minutes[minute] = acc
	}
	acc.samples++
	for _, r := range rows {
		acc.wait[r.waitCategory]++
		acc.event[r.waitCategory+": "+r.waitEvent]++
		acc.query[statementKey(r.queryID, r.statement)]++
		user := r.user
		if user == "" {
			user = "(unknown)"
		}
		acc.user[user]++
		tg.keepSample(r, now)
	}
	// Bounded memory if pushes stop: drop the oldest minutes.
	if len(tg.minutes) > sessionMaxMinutes {
		keys := make([]int64, 0, len(tg.minutes))
		for k := range tg.minutes {
			keys = append(keys, k)
		}
		sort.Slice(keys, func(i, j int) bool { return keys[i] < keys[j] })
		for _, k := range keys[:len(keys)-sessionMaxMinutes] {
			delete(tg.minutes, k)
		}
	}
}

// statementKey is the id the server joins to the statement table: the engine's own statement id
// when there is one, otherwise a hash of the statement text with its literals removed.
func statementKey(queryID, statement string) string {
	if queryID != "" && queryID != "0" {
		return queryID
	}
	if statement == "" {
		return "(unknown)"
	}
	h := sha1.Sum([]byte(statement))
	return "text:" + hex.EncodeToString(h[:8])
}

func (tg *sessionTarget) keepSample(r activeSession, now time.Time) {
	if strings.TrimSpace(r.statement) == "" {
		return
	}
	key := statementKey(r.queryID, r.statement)
	set := tg.samples[key]
	if set == nil {
		if len(tg.samples) >= sampleStatementsPerDSN {
			tg.evictOldestSample()
		}
		set = &sampleSet{}
		tg.samples[key] = set
	}
	set.lastSeen = now
	smp := DbQuerySample{
		DSNAlias: tg.alias, DBEngine: tg.engine, DBHost: tg.host,
		QueryID: r.queryID, Statement: r.statement, Database: r.database, User: r.user,
		Application: r.app, WaitCategory: r.waitCategory, WaitEvent: r.waitEvent,
		DurationMs: r.durationMs, StartedAt: r.startedAt.UTC().Format(time.RFC3339),
		SeenAt: now.Format(time.RFC3339),
	}
	if smp.QueryID == "0" {
		smp.QueryID = ""
	}
	// The same execution seen again: update it instead of keeping a second copy.
	for i, k := range set.execKeys {
		if k == r.execKey {
			set.samples[i] = smp
			return
		}
	}
	set.samples = append([]DbQuerySample{smp}, set.samples...)
	set.execKeys = append([]string{r.execKey}, set.execKeys...)
	if len(set.samples) > samplesPerStatement {
		set.samples = set.samples[:samplesPerStatement]
		set.execKeys = set.execKeys[:samplesPerStatement]
	}
}

func (tg *sessionTarget) evictOldestSample() {
	var oldestKey string
	var oldest time.Time
	for k, v := range tg.samples {
		if oldestKey == "" || v.lastSeen.Before(oldest) {
			oldestKey, oldest = k, v.lastSeen
		}
	}
	delete(tg.samples, oldestKey)
}

// Flush returns every finished minute (the current one keeps filling) and the current sample
// reservoir. Finished minutes are removed; samples stay until they age out.
func (s *ActiveSessionSampler) Flush(now time.Time) ([]DbActiveSessionMinute, []DbQuerySample) {
	s.mu.Lock()
	defer s.mu.Unlock()
	current := now.UTC().Truncate(time.Minute).Unix()
	var minutes []DbActiveSessionMinute
	var samples []DbQuerySample
	for _, tg := range s.targets {
		keys := make([]int64, 0, len(tg.minutes))
		for k := range tg.minutes {
			if k < current {
				keys = append(keys, k)
			}
		}
		sort.Slice(keys, func(i, j int) bool { return keys[i] < keys[j] })
		for _, k := range keys {
			acc := tg.minutes[k]
			delete(tg.minutes, k)
			if acc.samples == 0 {
				continue
			}
			n := float64(acc.samples)
			m := DbActiveSessionMinute{
				DSNAlias: tg.alias, DBEngine: tg.engine, DBHost: tg.host,
				Minute: time.Unix(k, 0).UTC().Format(time.RFC3339), Samples: acc.samples,
				ByWait:  averaged(acc.wait, n, 0, ""),
				ByEvent: averaged(acc.event, n, sessionTopN, "Other"),
				ByQuery: averaged(acc.query, n, sessionTopN, "(other)"),
				ByUser:  averaged(acc.user, n, sessionTopN, "(other)"),
			}
			var total float64
			for _, v := range acc.wait {
				total += v
			}
			m.Total = round3(total / n)
			minutes = append(minutes, m)
		}
		cutoff := now.Add(-sampleMaxAge)
		for k, set := range tg.samples {
			if set.lastSeen.Before(cutoff) {
				delete(tg.samples, k)
				continue
			}
			samples = append(samples, set.samples...)
		}
	}
	return minutes, samples
}

// averaged turns summed session counts into averages over n reads, keeping the top entries and
// folding the rest under rest (top 0 keeps everything).
func averaged(sum map[string]float64, n float64, top int, rest string) map[string]float64 {
	out := map[string]float64{}
	if n <= 0 {
		return out
	}
	type kv struct {
		k string
		v float64
	}
	list := make([]kv, 0, len(sum))
	for k, v := range sum {
		list = append(list, kv{k, v})
	}
	sort.Slice(list, func(i, j int) bool {
		if list[i].v == list[j].v {
			return list[i].k < list[j].k
		}
		return list[i].v > list[j].v
	})
	var folded float64
	for i, e := range list {
		if top > 0 && i >= top {
			folded += e.v
			continue
		}
		out[e.k] = round3(e.v / n)
	}
	if folded > 0 {
		out[rest] = round3(out[rest] + folded/n)
	}
	return out
}

func round3(v float64) float64 {
	return float64(int64(v*1000+0.5)) / 1000
}

var inListRe = regexp.MustCompile(`\(\s*\?(?:\s*,\s*\?)+\s*\)`)
var spaceRe = regexp.MustCompile(`\s+`)

// obfuscateSQL replaces literals (strings, numbers, dollar-quoted bodies) with ? and drops
// comments, so a sample shows the statement's shape and never the application's values.
// Parameter markers ($1, ?) and identifiers are kept.
//
// It reads quotes and comments the way each engine's own lexer does with default settings. Reading
// one boundary differently shifts every later quote, which puts literal text outside a string
// where it would be kept:
//   - PostgreSQL: a backslash escapes only inside E'...' strings (standard_conforming_strings has
//     been on by default since 9.1), block comments nest, # is an operator, and double quotes
//     quote identifiers.
//   - MySQL: a backslash escapes in every string (no NO_BACKSLASH_ESCAPES), double quotes are
//     strings (no ANSI_QUOTES), backticks quote identifiers, # and "-- " start line comments, and
//     block comments do not nest.
func obfuscateSQL(sqlText, engine string) string {
	r := []rune(sqlText)
	var b strings.Builder
	b.Grow(len(sqlText))
	n := len(r)
	pg, my := engine == "postgres", engine == "mysql"
	isIdent := func(c rune) bool { return c == '_' || c == '$' || unicode.IsLetter(c) || unicode.IsDigit(c) }
	prevIdent := func(i int) bool { return i > 0 && isIdent(r[i-1]) }
	for i := 0; i < n; {
		c := r[i]
		switch {
		case c == '-' && i+1 < n && r[i+1] == '-' && (!my || i+2 >= n || r[i+2] <= ' '):
			// Line comment. In MySQL "--" starts one only when a space or control character
			// follows; otherwise it is two minus signs.
			for i < n && r[i] != '\n' {
				i++
			}
			b.WriteRune(' ')
		case c == '#' && my:
			// MySQL line comment. In PostgreSQL # is bitwise XOR and is kept.
			for i < n && r[i] != '\n' {
				i++
			}
			b.WriteRune(' ')
		case c == '/' && i+1 < n && r[i+1] == '*':
			// Block comment. PostgreSQL nests them; MySQL ends at the first */.
			depth := 1
			i += 2
			for i < n && depth > 0 {
				switch {
				case r[i] == '*' && i+1 < n && r[i+1] == '/':
					depth--
					i += 2
				case pg && r[i] == '/' && i+1 < n && r[i+1] == '*':
					depth++
					i += 2
				default:
					i++
				}
			}
			b.WriteRune(' ')
		case c == '\'' || (c == '"' && my):
			q := c
			escapes := my || (pg && c == '\'' && ePrefixed(b.String()))
			i++
			for i < n {
				if escapes && r[i] == '\\' && i+1 < n {
					i += 2
					continue
				}
				if r[i] == q {
					if i+1 < n && r[i+1] == q {
						i += 2
						continue
					}
					i++
					break
				}
				i++
			}
			// Drop a string prefix such as E'..', N'..', X'..', B'..'.
			s := b.String()
			if l := len(s); l > 0 && strings.ContainsRune("EeNnXxBbUu", rune(s[l-1])) && (l == 1 || !isIdentByte(s[l-2])) {
				b.Reset()
				b.WriteString(s[:l-1])
			}
			b.WriteRune('?')
		case c == '`' && my:
			// MySQL quoted identifier: kept whole, so a quote inside it cannot start a string.
			start := i
			i++
			for i < n && r[i] != '`' {
				i++
			}
			i++
			if i > n {
				i = n
			}
			b.WriteString(string(r[start:i]))
		case c == '"':
			start := i
			i++
			for i < n && r[i] != '"' {
				i++
			}
			i++
			if i > n {
				i = n
			}
			b.WriteString(string(r[start:i]))
		case c == '$' && engine == "postgres" && !prevIdent(i):
			// $1 parameter marker: keep. $tag$ ... $tag$ body: replace.
			if i+1 < n && unicode.IsDigit(r[i+1]) {
				j := i + 1
				for j < n && unicode.IsDigit(r[j]) {
					j++
				}
				b.WriteString(string(r[i:j]))
				i = j
				continue
			}
			j := i + 1
			for j < n && (r[j] == '_' || unicode.IsLetter(r[j]) || unicode.IsDigit(r[j])) {
				j++
			}
			if j < n && r[j] == '$' {
				tag := string(r[i : j+1])
				rest := string(r[j+1:])
				if end := strings.Index(rest, tag); end >= 0 {
					i = j + 1 + len([]rune(rest[:end])) + len([]rune(tag))
				} else {
					i = n
				}
				b.WriteRune('?')
				continue
			}
			b.WriteRune(c)
			i++
		case unicode.IsDigit(c) && !prevIdent(i):
			j := i
			if c == '0' && j+1 < n && (r[j+1] == 'x' || r[j+1] == 'X') {
				j += 2
				for j < n && (unicode.IsDigit(r[j]) || strings.ContainsRune("abcdefABCDEF", r[j])) {
					j++
				}
			} else {
				for j < n && (unicode.IsDigit(r[j]) || r[j] == '.') {
					j++
				}
				if j < n && (r[j] == 'e' || r[j] == 'E') {
					k := j + 1
					if k < n && (r[k] == '+' || r[k] == '-') {
						k++
					}
					if k < n && unicode.IsDigit(r[k]) {
						j = k
						for j < n && unicode.IsDigit(r[j]) {
							j++
						}
					}
				}
			}
			// A minus sign directly before a number is part of the literal.
			s := b.String()
			if l := len(s); l > 0 && s[l-1] == '-' {
				t := strings.TrimRight(s[:l-1], " ")
				if t == "" || strings.ContainsRune("(,=<>+-*/", rune(t[len(t)-1])) || strings.HasSuffix(strings.ToUpper(t), " THEN") || strings.HasSuffix(strings.ToUpper(t), " ELSE") {
					b.Reset()
					b.WriteString(s[:l-1])
				}
			}
			b.WriteRune('?')
			i = j
		default:
			b.WriteRune(c)
			i++
		}
	}
	out := spaceRe.ReplaceAllString(strings.TrimSpace(b.String()), " ")
	out = inListRe.ReplaceAllString(out, "(?)")
	if rr := []rune(out); len(rr) > sampleStatementChars {
		out = string(rr[:sampleStatementChars]) + "…"
	}
	return out
}

// ePrefixed reports whether the text written so far ends in a PostgreSQL E string prefix: an E or
// e that does not end an identifier. Backslashes are escapes only in the string that follows one.
func ePrefixed(written string) bool {
	l := len(written)
	return l > 0 && (written[l-1] == 'E' || written[l-1] == 'e') && (l == 1 || !isIdentByte(written[l-2]))
}

func isIdentByte(c byte) bool {
	return c == '_' || c == '$' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
}

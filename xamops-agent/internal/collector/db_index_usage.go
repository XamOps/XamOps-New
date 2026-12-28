package collector

import (
	"context"
	"database/sql"
	"fmt"
	"log"
	"time"
)

// postgresIndexUsageQuery (PERF-13) sizes only the top-N candidate indexes instead of every index.
//
// The old query computed pg_relation_size(indexrelid) for all ~24k indexes just to ORDER BY size,
// then LIMIT 200. Instead an inner select picks the 200 "least-used, largest-first" candidates using
// pg_class.relpages (the planner's cheap cached page-count estimate) as the size proxy — joined to
// pg_stat_user_indexes via indexrelid — and the outer select computes the exact
// pg_relation_size(indexrelid) for ONLY those 200. The least-used-first intent (idx_scan ASC) and
// the IsUnused = idx_scan == 0 flag are preserved; the outer sort re-ranks the 200 by exact size.
const postgresIndexUsageQuery = `
SELECT
    sub.schemaname,
    sub.table_name,
    sub.index_name,
    sub.idx_scan,
    sub.idx_tup_read,
    sub.idx_tup_fetch,
    COALESCE(pg_relation_size(sub.indexrelid), 0) AS index_size_bytes,
    sub.is_unique,
    sub.is_primary,
    EXISTS (SELECT 1 FROM pg_constraint c WHERE c.conindid = sub.indexrelid) AS backs_constraint
FROM (
    SELECT
        s.schemaname,
        s.relname      AS table_name,
        s.indexrelname AS index_name,
        s.indexrelid,
        s.idx_scan,
        s.idx_tup_read,
        s.idx_tup_fetch,
        i.indisunique  AS is_unique,
        i.indisprimary AS is_primary
    FROM pg_stat_user_indexes s
    JOIN pg_class ci ON ci.oid = s.indexrelid
    JOIN pg_index i ON i.indexrelid = s.indexrelid
    ORDER BY (i.indisunique OR i.indisprimary) ASC, s.idx_scan ASC, ci.relpages DESC
    LIMIT 200
) sub
ORDER BY sub.idx_scan ASC, index_size_bytes DESC`

// mysqlIndexUsageQuery lists the least-used indexes; PRIMARY and unique indexes sort last because
// they enforce constraints and are never drop candidates, however few scans they get.
const mysqlIndexUsageQuery = `
		SELECT
			t.OBJECT_SCHEMA,
			t.OBJECT_NAME,
			t.INDEX_NAME,
			COALESCE(t.COUNT_STAR, 0) AS idx_scan,
			(t.INDEX_NAME = 'PRIMARY') AS is_primary,
			(u.INDEX_NAME IS NOT NULL) AS is_unique
		FROM performance_schema.table_io_waits_summary_by_index_usage t
		LEFT JOIN (
			SELECT DISTINCT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME
			FROM information_schema.STATISTICS
			WHERE NON_UNIQUE = 0
		) u ON u.TABLE_SCHEMA = t.OBJECT_SCHEMA AND u.TABLE_NAME = t.OBJECT_NAME AND u.INDEX_NAME = t.INDEX_NAME
		WHERE t.INDEX_NAME IS NOT NULL
		  AND t.OBJECT_SCHEMA NOT IN ('mysql','performance_schema','information_schema','sys')
		ORDER BY is_unique ASC, t.COUNT_STAR ASC
		LIMIT 200
	`

// collectDBIndexUsage collects per-index scan statistics.
// Postgres: pg_stat_user_indexes. MySQL: performance_schema.table_io_waits_summary_by_index_usage.
func collectDBIndexUsage(ctx context.Context, dsns []string) (DataBatch, error) {
	collected := make([]DbIndexUsage, 0)
	for i, dsn := range dsns {
		alias := fmt.Sprintf("db-%d", i)
		engine, host, err := parseDSN(dsn)
		if err != nil {
			continue
		}
		var rows []DbIndexUsage
		var queryErr error
		switch engine {
		case "postgres":
			rows, queryErr = queryPostgresIndexUsage(ctx, dsn, alias, host)
		case "mysql":
			rows, queryErr = queryMySQLIndexUsage(ctx, dsn, alias, host)
		default:
			continue
		}
		if queryErr != nil {
			log.Printf("WARN: db-index-usage: %s (%s): %v", alias, host, queryErr)
			continue
		}
		collected = append(collected, rows...)
	}
	return DataBatch{Collector: "db-index-usage", Items: collected, Count: len(collected), CollectedAt: time.Now().UTC()}, nil
}

func queryPostgresIndexUsage(ctx context.Context, dsn, alias, host string) ([]DbIndexUsage, error) {
	db, err := sql.Open("postgres", dsn)
	if err != nil {
		return nil, fmt.Errorf("open: %w", err)
	}
	defer db.Close()
	pingCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if err := db.PingContext(pingCtx); err != nil {
		return nil, fmt.Errorf("ping: %w", err)
	}

	rows, err := db.QueryContext(ctx, postgresIndexUsageQuery)
	if err != nil {
		return nil, fmt.Errorf("query pg_stat_user_indexes: %w", err)
	}
	defer rows.Close()

	now := time.Now().UTC().Format(time.RFC3339)
	result := make([]DbIndexUsage, 0)
	for rows.Next() {
		var u DbIndexUsage
		u.DSNAlias = alias
		u.DBEngine = "postgres"
		u.DBHost = host
		u.CollectedAt = now
		if err := rows.Scan(
			&u.SchemaName, &u.TableName, &u.IndexName,
			&u.IdxScan, &u.IdxTupRead, &u.IdxTupFetch,
			&u.IndexSizeBytes,
			&u.IsUnique, &u.IsPrimary, &u.BacksConstraint,
		); err != nil {
			continue
		}
		u.IsUnused = unusedAndDroppable(u)
		result = append(result, u)
	}
	return result, nil
}

func queryMySQLIndexUsage(ctx context.Context, dsn, alias, host string) ([]DbIndexUsage, error) {
	db, err := sql.Open("mysql", dsn)
	if err != nil {
		return nil, fmt.Errorf("open: %w", err)
	}
	defer db.Close()
	pingCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if err := db.PingContext(pingCtx); err != nil {
		return nil, fmt.Errorf("ping: %w", err)
	}

	rows, err := db.QueryContext(ctx, mysqlIndexUsageQuery)
	if err != nil {
		return nil, fmt.Errorf("query table_io_waits_summary_by_index_usage: %w", err)
	}
	defer rows.Close()

	now := time.Now().UTC().Format(time.RFC3339)
	result := make([]DbIndexUsage, 0)
	for rows.Next() {
		var u DbIndexUsage
		u.DSNAlias = alias
		u.DBEngine = "mysql"
		u.DBHost = host
		u.CollectedAt = now
		if err := rows.Scan(&u.SchemaName, &u.TableName, &u.IndexName, &u.IdxScan, &u.IsPrimary, &u.IsUnique); err != nil {
			continue
		}
		u.BacksConstraint = u.IsPrimary || u.IsUnique
		u.IsUnused = unusedAndDroppable(u)
		result = append(result, u)
	}
	return result, nil
}

// unusedAndDroppable is true for an index with no scans since the statistics were reset that does
// not back a primary key, unique or exclusion constraint. Constraint indexes stay "used" whatever
// their scan count: dropping one would remove the constraint, so they must never be suggested.
func unusedAndDroppable(u DbIndexUsage) bool {
	return u.IdxScan == 0 && !u.IsUnique && !u.IsPrimary && !u.BacksConstraint
}

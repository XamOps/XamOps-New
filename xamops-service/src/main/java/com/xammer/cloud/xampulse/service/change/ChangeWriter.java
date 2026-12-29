package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes one change into xp_changes. The tenant is the event's account, which callers take from the change token or the
 * account a system job reads, never from posted data. Null text becomes "" (every column is non-nullable).
 */
@Service("xpChangeWriter")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeWriter {

    static final List<String> COLUMNS = List.of("tenant_id", "change_id", "ts", "received_at", "source", "category", "status", "title",
            "service", "environment", "version", "commit_sha", "repo", "actor", "region", "resources", "url", "detail");

    private final ClickHouseWrites writes;

    public ChangeWriter(ClickHouseWrites writes) {
        this.writes = writes;
    }

    public void write(ChangeEvent e, Instant receivedAt) throws SQLException {
        if (e.accountId() == null) {
            throw new IllegalArgumentException("A change needs its account");
        }
        List<Object> row = new ArrayList<>(COLUMNS.size());
        row.add(e.accountId());
        row.add(text(e.changeId()));
        row.add(Timestamp.from(e.ts()));
        row.add(Timestamp.from(receivedAt));
        row.add(text(e.source()));
        row.add(text(e.category()));
        row.add(text(e.status()));
        row.add(text(e.title()));
        row.add(text(e.service()));
        row.add(text(e.environment()));
        row.add(text(e.version()));
        row.add(text(e.commitSha()));
        row.add(text(e.repo()));
        row.add(text(e.actor()));
        row.add(text(e.region()));
        row.add(e.resources().toArray(new String[0]));
        row.add(text(e.url()));
        row.add(text(e.detail()));
        writes.insert("xp_changes", COLUMNS, List.of(row));
    }

    private static String text(String s) {
        return s == null ? "" : s;
    }
}

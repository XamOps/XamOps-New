package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.xampulse.dto.ChangeEvent;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChangeWriterTest {

    private record Call(String table, List<String> columns, List<List<Object>> rows) {}

    private final List<Call> calls = new ArrayList<>();
    private final ClickHouseWrites writes = (table, columns, rows) -> calls.add(new Call(table, columns, rows));
    private final Instant ts = Instant.parse("2026-02-02T12:00:00Z");
    private final Instant received = Instant.parse("2026-02-02T12:00:05Z");

    @Test
    void insertsOneRowInColumnOrderForTheEventsAccount() throws Exception {
        ChangeEvent e = new ChangeEvent("c-1", 7L, ts, "DEPLOY_API", "DEPLOY", "SUCCEEDED", "Deploy api v2", "api", "prod", "v2",
                "3f9c2ab", "acme/shop", "ci", "us-east-1", List.of("i-1", "i-2"), "https://ci.example.com/1", "{\"a\":1}");
        new ChangeWriter(writes).write(e, received);
        assertEquals(1, calls.size());
        Call c = calls.get(0);
        assertEquals("xp_changes", c.table());
        assertEquals(List.of("tenant_id", "change_id", "ts", "received_at", "source", "category", "status", "title", "service",
                "environment", "version", "commit_sha", "repo", "actor", "region", "resources", "url", "detail"), c.columns());
        List<Object> row = c.rows().get(0);
        assertEquals(18, row.size());
        assertEquals(7L, row.get(0), "the tenant is the event's account");
        assertEquals("c-1", row.get(1));
        assertEquals(Timestamp.from(ts), row.get(2));
        assertEquals(Timestamp.from(received), row.get(3));
        assertEquals(List.of("DEPLOY_API", "DEPLOY", "SUCCEEDED", "Deploy api v2", "api", "prod", "v2", "3f9c2ab", "acme/shop", "ci", "us-east-1"),
                row.subList(4, 15));
        assertArrayEquals(new String[]{"i-1", "i-2"}, (String[]) row.get(15));
        assertEquals("https://ci.example.com/1", row.get(16));
        assertEquals("{\"a\":1}", row.get(17));
    }

    @Test
    void nullsBecomeEmptyTextAndAnEmptyArray() throws Exception {
        ChangeEvent e = new ChangeEvent("c-2", 9L, ts, "DEPLOY_API", "DEPLOY", "SUCCEEDED", "t", null, null, null, null, null, null, null,
                null, null, null);
        new ChangeWriter(writes).write(e, received);
        List<Object> row = calls.get(0).rows().get(0);
        assertEquals(9L, row.get(0));
        for (int i : new int[]{8, 9, 10, 11, 12, 13, 14, 16, 17}) {
            assertEquals("", row.get(i), "column " + ChangeWriter.COLUMNS.get(i));
        }
        assertArrayEquals(new String[0], (String[]) row.get(15));
    }

    @Test
    void aChangeWithoutAnAccountIsRefusedBeforeAnyWrite() {
        ChangeEvent e = new ChangeEvent("c-3", null, ts, "DEPLOY_API", "DEPLOY", "SUCCEEDED", "t", null, null, null, null, null, null, null,
                null, null, null);
        assertThrows(IllegalArgumentException.class, () -> new ChangeWriter(writes).write(e, received));
        assertTrue(calls.isEmpty());
    }
}

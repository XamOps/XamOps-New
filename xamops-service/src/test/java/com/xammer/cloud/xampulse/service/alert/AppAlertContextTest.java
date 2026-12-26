package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.xampulse.service.query.ClickHouseExecutor;
import com.xammer.cloud.xampulse.service.query.ScopedSql;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
/** The host and last-error sentences of an application alert, each read on its own and scoped to the account. */
class AppAlertContextTest {
    private final Instant now = Instant.parse("2026-02-01T10:48:00Z");
    private final List<ScopedSql> executed = new ArrayList<>();
    private ClickHouseExecutor executor;
    private String body;
    private boolean logFails;
    @BeforeEach
    void setUp() {
        executor = mock(ClickHouseExecutor.class);
        body = "java.lang.OutOfMemoryError: Java heap space";
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            ScopedSql q = invocation.getArgument(0);
            executed.add(q);
            if (q.sql().contains("FROM xp_logs")) {
                if (logFails) {
                    throw new IllegalStateException("down");
                }
                Map<String, Object> row = new HashMap<>();
                row.put("tenant_id", 7L);
                row.put("ts_ms", now.toEpochMilli());
                row.put("instance_id", "i-1");
                row.put("severity_name", "ERROR");
                row.put("body", body);
                row.put("body_hash", "1");
                return List.of(row);
            }
            return List.of(Map.of("g0", "i-1", "v", 0.88));
        });
    }
    @Test
    void bothPartsAreAddedFromTheHostOnly() {
        String text = new AppAlertContext(executor).hostAndLog(7L, "i-1", now.minusSeconds(360), now, true);
        assertEquals(" The server is still up and reporting (CPU 12% busy). Last error log line: \"java.lang.OutOfMemoryError: Java heap space\".", text);
        assertEquals(2, executed.size());
        for (ScopedSql q : executed) {
            assertEquals(List.of(7L), q.tenantIds());
            assertEquals(7L, q.params().get(0));
            assertTrue(q.params().contains("i-1"), "the host is bound: " + q.params());
        }
        assertTrue(executed.get(0).params().contains("system.cpu.utilization"));
        assertTrue(executed.get(1).sql().contains("toUInt8(severity) >= ?"), executed.get(1).sql());
        // from 10 minutes before the start until now
        assertTrue(executed.get(1).params().contains(now.minusSeconds(360 + 600).toEpochMilli()), String.valueOf(executed.get(1).params()));
    }
    @Test
    void aFailedLogReadDropsOnlyTheLogSentence() {
        logFails = true;
        assertEquals(" The server is still up and reporting (CPU 12% busy).", new AppAlertContext(executor).hostAndLog(7L, "i-1", now, now, true));
    }
    @Test
    void aMultiLineBodyGivesItsFirstLineAtMost200Characters() {
        body = "\n   Exception in thread main  \n\tat com.x.Y.run(Y.java:1)\n";
        assertTrue(new AppAlertContext(executor).hostAndLog(7L, "i-1", now, now, true)
                .endsWith(" Last error log line: \"Exception in thread main\"."));
        assertEquals(200, AppAlertContext.firstLine("x".repeat(500)).length());
    }
    @Test
    void withoutLogOnlyTheHostIsReadAndWithoutCpuTheSentenceHasNoNumber() {
        when(executor.query(any(ScopedSql.class))).thenAnswer(invocation -> {
            executed.add(invocation.getArgument(0));
            return List.of();
        });
        assertEquals(" The server is still up and reporting.", new AppAlertContext(executor).hostAndLog(7L, "i-1", now, now, false));
        assertEquals(1, executed.size());
        assertEquals("", new AppAlertContext(executor).hostAndLog(7L, null, now, now, true));
    }
}

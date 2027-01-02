package com.xammer.cloud.dto.dbops;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * The cumulative counters of one statement at one push, kept in db_agent_metrics_history under
 * data type {@value #HISTORY_TYPE} so a time window can be read as the change between two pushes.
 * The statement text is left out (it is in the latest cache row), which keeps a row small.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class QueryStatCounter {

    public static final String HISTORY_TYPE = "db-query-stats-counters";

    /** dsnAlias + statement id (or a hash of the statement text for agents without ids). */
    public String k;
    public long c;     // calls
    public double t;   // total time, seconds
    public long r;     // rows sent / returned
    public long x;     // rows examined (MySQL)
    public long h;     // shared blocks hit (PostgreSQL)
    public long b;     // shared blocks read (PostgreSQL)
    public double l;   // lock time, seconds (MySQL)

    public static QueryStatCounter of(AgentQueryStatDto s) {
        QueryStatCounter q = new QueryStatCounter();
        q.k = key(s);
        q.c = s.getCallCount();
        q.t = s.getTotalTimeSeconds();
        q.r = s.getRowsSent();
        q.x = s.getRowsExamined();
        q.h = s.getSharedBlksHit();
        q.b = s.getSharedBlksRead();
        q.l = s.getLockTimeSeconds();
        return q;
    }

    public static String key(AgentQueryStatDto s) {
        String alias = s.getDsnAlias() == null ? "" : s.getDsnAlias();
        String id = s.getQueryId();
        if (id != null && !id.isBlank() && !"0".equals(id)) return alias + "|" + id;
        return alias + "|text:" + sha1(s.getQueryDigest() == null ? "" : s.getQueryDigest());
    }

    private static String sha1(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 8);
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }
}

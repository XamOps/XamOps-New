package com.xammer.cloud.autospotting.pg;
import com.xammer.cloud.repository.autospotting.SpotPlanRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
/**
 * The plan idempotency lock on real PostgreSQL. Two overlapping transactions use the exact native query behind
 * {@link SpotPlanRepository#idempotencyKeyBusy}: the first holds the advisory lock while it plans, the second is told
 * "busy" (PlanService turns that into 409 AS_PLAN_IN_PROGRESS, retryable). After the first commits there is one plan,
 * the lock is free, and the retry finds that same plan to replay. {@code ux_spot_plan_idem} rejects a second insert.
 */
@Tag("containers")
class PlanIdempotencyLockIT {
    private static String busySql() throws NoSuchMethodException {
        String sql = SpotPlanRepository.class.getMethod("idempotencyKeyBusy", Long.class, String.class)
                .getAnnotation(Query.class).value();
        return sql.replace(":accountId", "?").replace(":key", "?");
    }
    private static boolean busy(Connection c, long account, String key) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(busySql())) {
            ps.setLong(1, account);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }
    private static void insertPlan(Connection c, UUID id, long account, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO spot_plan (id, group_id, cloud_account_id, kind, status,"
                + " from_state, schema_version, live_fingerprint, body, requires_full_spot_optin, warning_ids, dry_run,"
                + " idempotency_key, request_sha256, created_by, created_at, expires_at) VALUES (?, ?, ?, 'ENABLE', 'OPEN',"
                + " 'DISCOVERED', 1, 'fp', '{}'::jsonb, false, '[]'::jsonb, false, ?, 'h', 'u', now(), now() + interval '1 hour')")) {
            ps.setObject(1, id);
            ps.setObject(2, UUID.randomUUID());
            ps.setLong(3, account);
            ps.setString(4, key);
            ps.executeUpdate();
        }
    }
    private static int countByKey(Connection c, long account, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT count(*) FROM spot_plan WHERE cloud_account_id = ? AND idempotency_key = ?")) {
            ps.setLong(1, account);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }
    @Test
    void secondRequestIsBusyWhileTheFirstPlansThenReplaysTheSamePlanAfterCommit() throws Exception {
        try (PgHarness.Database db = PgHarness.emptySchema();
             Connection first = db.connect(); Connection second = db.connect()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            UUID planId = UUID.randomUUID();
            assertThat(busy(first, 108L, "idem-1")).as("first request takes the lock").isFalse();
            assertThat(busy(second, 108L, "idem-1")).as("retry while the first is planning: 409 retryable").isTrue();
            assertThat(busy(second, 108L, "idem-2")).as("another key is not blocked").isFalse();
            assertThat(countByKey(second, 108L, "idem-1")).as("the first plan is uncommitted").isZero();
            second.rollback();
            insertPlan(first, planId, 108L, "idem-1");
            first.commit();
            assertThat(busy(second, 108L, "idem-1")).as("lock released at commit").isFalse();
            try (PreparedStatement ps = second.prepareStatement(
                    "SELECT id FROM spot_plan WHERE cloud_account_id = 108 AND idempotency_key = 'idem-1'");
                 ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getObject(1, UUID.class)).as("replay returns the first plan").isEqualTo(planId);
                assertThat(rs.next()).as("exactly one plan persisted").isFalse();
            }
            second.rollback();
            try (Statement st = second.createStatement()) {
                org.junit.jupiter.api.Assertions.assertThrows(SQLException.class, () -> insertPlan(second, UUID.randomUUID(), 108L, "idem-1"));
            }
        }
    }
}

package com.xammer.cloud.service.autospotting.aws.stateful;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/**
 * Whether an account has a stateful group (an opt-in row exists). The "Update stack" prompt lists the optional
 * stateful capability only then (PD-48, design.md 8.6).
 */
@Component
public class StatefulUsage {

    private final JdbcTemplate jdbc;

    public StatefulUsage(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** True when {@code cloudAccountId} has at least one opted-in or declared group. */
    public boolean inUse(Long cloudAccountId) {
        if (cloudAccountId == null) {
            return false;
        }
        try {
            Boolean b = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM spot_stateful_group WHERE cloud_account_id = ? AND state <> 'STATELESS')", Boolean.class,
                    cloudAccountId);
            return Boolean.TRUE.equals(b);
        } catch (org.springframework.dao.DataAccessException e) {
            // An unreadable table means "not in use": the prompt must never appear because of a read failure.
            return false;
        }
    }
}

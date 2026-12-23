package com.xammer.cloud.service.autospotting.cost;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** The management start per group: a missing key means the group was never managed. */
class ManagedSinceReaderTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ManagedSinceReader reader = new ManagedSinceReader(jdbc);

    @Test
    void returnsTheEarliestConfirmedPlanPerGroupAndOmitsUnmanagedOnes() throws Exception {
        UUID managed = UUID.randomUUID();
        UUID never = UUID.randomUUID();
        Instant at = Instant.parse("2026-12-20T09:00:00Z");
        doAnswer(inv -> {
            ResultSet rs = mock(ResultSet.class);
            org.mockito.Mockito.when(rs.getObject(1, UUID.class)).thenReturn(managed);
            org.mockito.Mockito.when(rs.getTimestamp(2)).thenReturn(Timestamp.from(at));
            ((RowCallbackHandler) inv.getArgument(1)).processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));
        Map<UUID, Instant> out = reader.forGroups(List.of(managed, never));
        assertThat(out).containsOnlyKeys(managed).containsEntry(managed, at);
    }

    @Test
    void sharesItsPredicateWithTheSingleGroupSql() {
        assertThat(ManagedSinceReader.SINGLE_SQL).contains(ManagedSinceReader.MANAGED_PLAN)
                .contains("min(confirmed_at)");
        assertThat(ManagedSinceReader.MANAGED_PLAN).contains("'ENABLE', 'ADOPT'").contains("dry_run = false");
    }

    @Test
    void noGroupsMeansNoQuery() {
        assertThat(reader.forGroups(List.of())).isEmpty();
        verify(jdbc, never()).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));
    }
}

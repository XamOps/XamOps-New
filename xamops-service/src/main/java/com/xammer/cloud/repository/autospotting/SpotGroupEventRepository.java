package com.xammer.cloud.repository.autospotting;

import com.xammer.cloud.domain.autospotting.SpotGroupEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Finders for {@link SpotGroupEvent} (plan-phase-03.md task 3.2). {@code ux_sge_dedupe} keeps the
 * same fact idempotent; the recording writers arrive with the event pipelines in B5/B6.
 */
@Repository
public interface SpotGroupEventRepository extends JpaRepository<SpotGroupEvent, Long> {

    List<SpotGroupEvent> findByGroupIdOrderByOccurredAtDesc(UUID groupId);

    /**
     * Counts for the Analytics view (plan-phase-14.md task 14.2): rows of {@code [groupId, eventType,
     * instanceType, lifecycle, failureClass, count]} for the given groups in {@code [from, to)}.
     */
    @Query("select e.groupId, e.eventType, e.instanceType, e.lifecycle, e.failureClass, count(e) "
            + "from SpotGroupEvent e where e.groupId in :groupIds and e.occurredAt >= :from and e.occurredAt < :to "
            + "group by e.groupId, e.eventType, e.instanceType, e.lifecycle, e.failureClass")
    List<Object[]> countByGroupAndType(@Param("groupIds") Collection<UUID> groupIds,
                                       @Param("from") Instant from, @Param("to") Instant to);

    /**
     * Like {@link #countByGroupAndType} for the Analytics view, with two corrections: a row with no instance type takes
     * the type of the instance's LAUNCH row (an interruption carries only an instance id), and launches and launch
     * failures are counted only from the time XamOps managed the group (earliest confirmed, non-dry-run ENABLE or ADOPT
     * plan; a never-managed group counts none). Rows of {@code [groupId, eventType, instanceType, lifecycle,
     * failureClass, count, failureCode]}; the type stays null when no row records it.
     */
    @Query(value = "SELECT e.group_id, e.event_type,"
            + " COALESCE(e.instance_type, (SELECT l.instance_type FROM spot_group_event l WHERE l.group_id = e.group_id"
            + "   AND l.event_type = 'LAUNCH' AND l.instance_id = e.instance_id AND l.instance_type IS NOT NULL"
            + "   ORDER BY l.occurred_at DESC LIMIT 1)) AS itype, e.lifecycle, e.failure_class, count(*),"
            + " e.failure_code"
            + " FROM spot_group_event e WHERE e.group_id IN (:groupIds) AND e.occurred_at >= :from AND e.occurred_at < :to"
            + " AND (e.event_type NOT IN ('LAUNCH', 'LAUNCH_FAILED') OR e.occurred_at >="
            + "   (SELECT min(p.confirmed_at) FROM spot_plan p WHERE p.group_id = e.group_id"
            + "    AND p.kind IN ('ENABLE', 'ADOPT') AND p.confirmed_at IS NOT NULL AND p.dry_run = false))"
            + " GROUP BY e.group_id, e.event_type, itype, e.lifecycle, e.failure_class, e.failure_code", nativeQuery = true)
    List<Object[]> countByGroupAndResolvedType(@Param("groupIds") Collection<UUID> groupIds,
                                               @Param("from") Instant from, @Param("to") Instant to);

    /** The preemptions of a group since {@code from} (the GCP Preemptions figure, design-gcp.md §8.3). */
    long countByGroupIdAndEventTypeAndOccurredAtGreaterThanEqual(UUID groupId, String eventType, Instant from);

    /** True when the event pipeline has recorded anything for these groups, ever (a metric has a source). */
    boolean existsByGroupIdIn(Collection<UUID> groupIds);
}

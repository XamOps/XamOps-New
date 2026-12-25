package com.xammer.cloud.service.autospotting.core.reconcile;

import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.spi.GroupStatus;

/**
 * Whether the live group is the one XamOps manages or a new group that reuses its name (F-UAT-01). The row is matched
 * to the cloud group by name, so a group deleted and recreated between two sweeps would otherwise inherit the old
 * row's state, savings and history. A different stable id (the ASG ARN, which carries a new UUID) says it is new. For
 * a row that never stored an id, a cloud group created after the row itself is a new group.
 */
public final class GroupRecreation {
    public enum Verdict {
        /** Same group, or nothing to compare. */
        SAME,
        /** Same group and the row has no id yet: store it. */
        STORE_ID,
        /** A new group with the old one's name: the old row is GONE. */
        RECREATED
    }

    private GroupRecreation() {
    }

    public static Verdict check(SpotGroup group, GroupStatus status) {
        if (status == null || !status.found() || status.stableId() == null) {
            return Verdict.SAME;
        }
        String stored = group.getProviderStableId();
        if (stored != null) {
            return stored.equals(status.stableId()) ? Verdict.SAME : Verdict.RECREATED;
        }
        if (status.createdAt() != null && group.getCreatedAt() != null
                && status.createdAt().isAfter(group.getCreatedAt())) {
            return Verdict.RECREATED;
        }
        return Verdict.STORE_ID;
    }
}

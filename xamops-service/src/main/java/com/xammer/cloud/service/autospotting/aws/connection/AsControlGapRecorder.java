package com.xammer.cloud.service.autospotting.aws.connection;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.domain.FeatureConnectionControlGap;
import com.xammer.cloud.repository.FeatureConnectionControlGapRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.Optional;
/**
 * Records the periods in which XamOps cannot control an AutoSpotting-only account's groups, so the savings ledger
 * does not bill them (OQ-17, OQ-28, OQ-49). Uncontrolled means the role is missing, the stack is unreadable, or the
 * role is connected but its permission check failed. {@link #sync} is idempotent: it only looks at the connection
 * row, so a missed call is repaired by the next one. Gap rows are closed, never deleted.
 */
@Component
public class AsControlGapRecorder {
    private final FeatureConnectionControlGapRepository gaps;

    public AsControlGapRecorder(FeatureConnectionControlGapRepository gaps) {
        this.gaps = gaps;
    }

    /** The gap reason for this connection, or null while XamOps controls the groups (or there is no connection). */
    static String uncontrolledReason(FeatureConnection c) {
        AsConnectionState state = AsConnectionState.valueOf(c.getState());
        if (c.getCheckFailingSince() != null && state != AsConnectionState.PENDING
                && state != AsConnectionState.DISCONNECTED) {
            // A run of failed role checks counts as lost control from the first failure. If a later check
            // succeeds, the gap closes at that success, so the whole unknown stretch stays excluded.
            return FeatureConnectionControlGap.ROLE_MISSING;
        }
        return switch (state) {
            case ROLE_MISSING -> FeatureConnectionControlGap.ROLE_MISSING;
            case STACK_UNREADABLE -> FeatureConnectionControlGap.STACK_UNREADABLE;
            case CONNECTED -> Boolean.FALSE.equals(c.getPermissionsVerified())
                    ? FeatureConnectionControlGap.PERMISSIONS_DENIED : null;
            case PENDING, DISCONNECTED -> null;
        };
    }

    @Transactional
    public void sync(FeatureConnection c, Instant now) {
        if (c == null || c.getCloudAccountId() == null || c.getState() == null) {
            return;
        }
        String reason = uncontrolledReason(c);
        Long accountId = c.getCloudAccountId();
        String feature = c.getFeature();
        Optional<FeatureConnectionControlGap> open = gaps.findFirstByCloudAccountIdAndFeatureAndEndedAtIsNull(
                accountId, feature);
        if (reason == null) {
            open.ifPresent(g -> close(g, now));
            return;
        }
        Instant start = now;
        if (FeatureConnectionControlGap.ROLE_MISSING.equals(reason)) {
            if (c.getCheckFailingSince() != null) {
                start = c.getCheckFailingSince();
            } else if (c.getRoleMissingSince() != null) {
                start = c.getRoleMissingSince();
            }
        }
        if (open.isPresent()) {
            FeatureConnectionControlGap g = open.get();
            if (g.getReason().equals(reason)) {
                return;
            }
            Instant at = start.isBefore(g.getStartedAt()) ? g.getStartedAt() : start;
            close(g, at);
            gaps.flush();
            start = at;
        }
        FeatureConnectionControlGap n = new FeatureConnectionControlGap();
        n.setCloudAccountId(accountId);
        n.setFeature(feature);
        n.setReason(reason);
        n.setStartedAt(start);
        gaps.save(n);
    }

    /** The account is being deleted: close the open gap now; the gap rows themselves stay. */
    @Transactional
    public void closeOnDeletion(Long accountId, String feature, Instant now) {
        gaps.findFirstByCloudAccountIdAndFeatureAndEndedAtIsNull(accountId, feature).ifPresent(g -> close(g, now));
    }

    private void close(FeatureConnectionControlGap g, Instant at) {
        g.setEndedAt(at.isBefore(g.getStartedAt()) ? g.getStartedAt() : at);
        gaps.save(g);
    }
}

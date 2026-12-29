package com.xammer.cloud.service.autospotting.core;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.repository.autospotting.SpotGroupRepository;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService;
import com.xammer.cloud.service.autospotting.core.lifecycle.GroupLifecycleService.TransitionRequest;
import com.xammer.cloud.service.autospotting.notify.AutoSpottingNotificationService;
import com.xammer.cloud.service.autospotting.notify.NotificationEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
/**
 * What happens to an AutoSpotting-only account's groups when its role stays missing (FR-D5, OQ-28, OQ-49): once the
 * 30 days pass or the owner confirms the exit, every converted group becomes UNMANAGED with the transition effective
 * from the moment the role went missing, so the ledger stops measuring (and billing) from there. The customer's Auto
 * Scaling groups are left as they are: XamOps has no access to change them. Also sends the two notices.
 */
@Component
public class AsRoleMissingExit {
    private static final Logger log = LoggerFactory.getLogger(AsRoleMissingExit.class);
    static final String REASON = "ROLE_MISSING_EXIT";
    /** Groups that earn a fee or are still converted. APPLYING and REVERTING end by themselves (their steps fail). */
    static final Set<GroupState> RELEASED = EnumSet.of(GroupState.ACTIVE, GroupState.DEGRADED, GroupState.FALLBACK,
            GroupState.PAUSED, GroupState.FAILED);
    private final SpotGroupRepository groups;
    private final GroupLifecycleService lifecycle;
    private final AutoSpottingNotificationService notifications;
    public AsRoleMissingExit(SpotGroupRepository groups, GroupLifecycleService lifecycle,
                             AutoSpottingNotificationService notifications) {
        this.groups = groups;
        this.lifecycle = lifecycle;
        this.notifications = notifications;
    }
    /**
     * Marks the account's converted groups UNMANAGED, effective from {@code roleMissingSince}. One group failing does
     * not stop the others, but after all were tried the exit fails if any was left, so the caller keeps the connection
     * (ROLE_MISSING) and retries; groups already released are skipped on the retry.
     *
     * @return the number of groups released
     * @throws AutoSpottingApiException when at least one group could not be released
     */
    public int releaseGroups(CloudAccount account, Instant roleMissingSince, Instant now) {
        Instant effective = roleMissingSince == null ? now : roleMissingSince;
        int released = 0;
        int failed = 0;
        for (SpotGroup g : groups.findByCloudAccountId(account.getId())) {
            if (!RELEASED.contains(g.getState())) {
                continue;
            }
            try {
                lifecycle.transitionUnderRowLock(g, TransitionRequest.of(GroupState.UNMANAGED, REASON, Actor.system(),
                        null, effective));
                released++;
            } catch (RuntimeException e) {
                failed++;
                log.warn("role-missing exit: group {} not released ({})", g.getId(), e.getClass().getSimpleName());
            }
        }
        if (failed > 0) {
            throw new AutoSpottingApiException(HttpStatus.CONFLICT, "AS_ONLY_RELEASE_INCOMPLETE",
                    failed + " group(s) could not be released yet. Try again shortly.");
        }
        return released;
    }
    /** The notice that the role went missing (once per episode). Needs the caller's transaction. */
    public void noticeRoleMissing(CloudAccount account, Instant since) {
        record(NotificationEvent.AS_ROLE_MISSING, account, since, 0);
    }
    /** The notice that the groups were released (once per episode). Needs the caller's transaction. */
    public void noticeExit(CloudAccount account, Instant since, int released) {
        record(NotificationEvent.AS_ROLE_MISSING_EXIT, account, since, released);
    }
    /** The connection became active, first time or restored (once per change). Needs the caller's transaction. */
    public void noticeConnected(CloudAccount account, Instant at, boolean restored) {
        record(NotificationEvent.AS_CONNECTED, account, at, 0, restored ? "RESTORED" : "CONNECTED");
    }
    /**
     * The role works but is unusable: {@code reason} is {@code PERMISSIONS_MISSING} or {@code STACK_UNREADABLE}.
     * Once per entry into that condition. Needs the caller's transaction.
     */
    public void noticeRoleUnusable(CloudAccount account, Instant at, String reason) {
        record(NotificationEvent.AS_ROLE_UNUSABLE, account, at, 0, reason);
    }
    /** The owner or an administrator disconnected (once per disconnect). Needs the caller's transaction. */
    public void noticeDisconnected(CloudAccount account, Instant at) {
        record(NotificationEvent.AS_DISCONNECTED, account, at, 0);
    }
    private void record(NotificationEvent event, CloudAccount account, Instant since, int groupCount) {
        record(event, account, since, groupCount, null);
    }
    private void record(NotificationEvent event, CloudAccount account, Instant since, int groupCount, String reason) {
        if (account.getClient() == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("accountName", account.getAccountName());
        payload.put("roleMissingSince", since == null ? null : since.toString());
        payload.put("groupCount", groupCount);
        if (reason != null) {
            payload.put("reason", reason);
        }
        notifications.record(event, account.getClient().getId(), account.getId(), null, null,
                event.name().toLowerCase() + ":" + account.getId() + ":" + (since == null ? "" : since.getEpochSecond()),
                payload);
    }
}

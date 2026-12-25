package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffRow;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.HandoffStatus;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.OptIn;
import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.Trigger;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.autoscaling.model.CompleteLifecycleActionRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Creates the handoff rows from events and runs them on the bounded {@code stateful-handoff} executor
 * (design.md 9.1). The idempotency key makes a duplicate event harmless: {@code sfh:<LifecycleActionToken>},
 * {@code sfi:<event id>}. A group with no opt-in row is ignored with a DEBUG log. While the freeze, an account
 * switch or the record-only mode is engaged the event still arrives with {@code engaged=true} and the two
 * engaged properties decide what happens (design.md 9.1 switch table); the PD default {@code HANDLE_NORMALLY} /
 * {@code RUN} serves the hook so no instance or volume is ever stranded.
 */
@Service
public class StatefulHandoffService implements StatefulEventSink {

    private static final Logger log = LoggerFactory.getLogger(StatefulHandoffService.class);
    /** How long a rebalance row counts for donor choice is {@code event-lookback}; its row itself is short lived. */
    private static final Duration REBALANCE_ROW_DEADLINE = Duration.ofMinutes(10);

    private final StatefulStore store;
    private final StatefulProperties props;
    private final HandoffRunner runner;
    private final AwsStepServices services;
    private final Clock clock;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private volatile ThreadPoolExecutor pool;

    public StatefulHandoffService(StatefulStore store, StatefulProperties props, HandoffRunner runner, AwsStepServices services) {
        this.store = store;
        this.props = props;
        this.runner = runner;
        this.services = services;
        this.clock = Clock.systemUTC();
    }

    private ThreadPoolExecutor pool() {
        ThreadPoolExecutor p = pool;
        if (p == null) {
            synchronized (this) {
                if (pool == null) {
                    AtomicInteger n = new AtomicInteger();
                    ThreadPoolExecutor created = new ThreadPoolExecutor(props.handoffThreads(), props.handoffThreads(), 30,
                            TimeUnit.SECONDS, new ArrayBlockingQueue<>(256), r -> {
                        Thread t = new Thread(r, "stateful-handoff-" + n.incrementAndGet());
                        t.setDaemon(true);
                        return t;
                    });
                    created.allowCoreThreadTimeOut(true);
                    pool = created;
                }
                p = pool;
            }
        }
        return p;
    }

    @Override
    public boolean handle(StatefulEvent e) {
        if (!props.enabled()) {
            return false;
        }
        try {
            Optional<OptIn> optIn = store.optIn(e.groupId());
            if (optIn.isEmpty()) {
                log.debug("stateful event for a group with no opt-in row ignored: {}", e.kind());
                return false;
            }
            boolean background = e.kind() == StatefulEvent.Kind.INTERRUPTION || e.kind() == StatefulEvent.Kind.REBALANCE;
            if (e.engaged()) {
                if (background && props.engagedBackgroundBehavior() == StatefulProperties.EngagedBackground.RECORD_ONLY) {
                    if (e.kind() == StatefulEvent.Kind.INTERRUPTION) {
                        // Round-2 review #6: nothing is done, but the notice is recorded (a finished row, decision
                        // RECORDED) so a planned MOVE draining this donor stops waiting and fences at once.
                        store.insertHandoff(recorded(row(e)));
                    }
                    return false;
                }
                if (!background) {
                    switch (props.engagedHookBehavior()) {
                        case HOLD_TO_TIMEOUT -> {
                            return true;
                        }
                        case COMPLETE_WITH_DEFAULT -> {
                            completeWithDefault(e);
                            return true;
                        }
                        default -> { }
                    }
                }
            }
            HandoffRow row = row(e);
            if (store.insertHandoff(row)) {
                submit(row.id());
            }
            return true;
        } catch (RuntimeException ex) {
            log.warn("stateful event {} for group {} not handled: {}", e.kind(), e.groupId(), ex.toString());
            return false;
        }
    }

    /** {@code r} as a finished record of a notice that was not acted on (RECORD_ONLY), under its own key. */
    public static HandoffRow recorded(HandoffRow r) {
        String key = ("sfi-rec:" + r.eventId());
        key = key.length() > 64 ? key.substring(0, 64) : key;
        return new HandoffRow(r.id(), r.groupId(), r.cloudAccountId(), null, r.trigger(), RECORDED, null, r.donorInstanceId(), null,
                null, null, r.eventId(), null, key, HandoffStatus.SUCCEEDED, "FORWARD", 0, null, null, null, "SYSTEM",
                r.eventTime(), r.deadlineAt(), r.createdAt(), r.updatedAt(), r.createdAt(), 0L);
    }

    /** The decision of a handoff row that only records a notice (RECORD_ONLY); no step ever runs for it. */
    public static final String RECORDED = "RECORDED";

    /** Complete the action at once with the configured default result (engaged-hook-behavior=COMPLETE_WITH_DEFAULT). */
    private void completeWithDefault(StatefulEvent e) {
        CloudAccount account = services.account(e.cloudAccountId()).orElse(null);
        if (account == null) {
            return;
        }
        String result = e.kind() == StatefulEvent.Kind.TERMINATE_HOOK ? "CONTINUE"
                : props.launchHookDefault() == StatefulProperties.HookDefault.CONTINUE ? "CONTINUE" : "ABANDON";
        CompleteLifecycleActionRequest.Builder b = CompleteLifecycleActionRequest.builder().autoScalingGroupName(e.groupName())
                .lifecycleHookName(e.hookName()).instanceId(e.instanceId()).lifecycleActionResult(result);
        if (e.hookActionToken() != null) {
            b.lifecycleActionToken(e.hookActionToken());
        }
        services.stateful(account, e.region(), e.groupName()).completeLifecycleAction(b.build());
    }

    HandoffRow row(StatefulEvent e) {
        Instant now = clock.instant();
        Trigger trigger;
        String key;
        Instant deadline;
        String hook = null;
        String donor = null;
        String recipient = null;
        switch (e.kind()) {
            case LAUNCH_HOOK -> {
                trigger = Trigger.LAUNCH_HOOK;
                key = "sfh:" + (e.hookActionToken() != null ? e.hookActionToken() : "L-" + e.instanceId());
                deadline = now.plusSeconds(props.launchHookTimeoutSeconds());
                hook = e.hookName() == null ? LAUNCH_HOOK_NAME : e.hookName();
                recipient = e.instanceId();
            }
            case TERMINATE_HOOK -> {
                trigger = Trigger.TERMINATE_HOOK;
                key = "sfh:" + (e.hookActionToken() != null ? e.hookActionToken() : "T-" + e.instanceId());
                deadline = now.plusSeconds(props.termHookTimeoutSeconds());
                hook = e.hookName() == null ? TERMINATE_HOOK_NAME : e.hookName();
                donor = e.instanceId();
            }
            case INTERRUPTION -> {
                trigger = Trigger.INTERRUPTION;
                key = "sfi:" + e.eventId();
                deadline = (e.eventTime() == null ? now : e.eventTime()).plus(InterruptionBudget.NOTICE);
                donor = e.instanceId();
            }
            default -> {
                trigger = Trigger.REBALANCE;
                key = "sfi:" + e.eventId();
                deadline = now.plus(REBALANCE_ROW_DEADLINE);
                donor = e.instanceId();
            }
        }
        if (key.length() > 64) {
            key = key.substring(0, 64);
        }
        UUID id = UUID.randomUUID();
        return new HandoffRow(id, e.groupId(), e.cloudAccountId(), null, trigger, null, null, donor, recipient, hook,
                e.hookActionToken(), e.eventId(), null, key, HandoffStatus.QUEUED, "FORWARD", 0, null, null, null, "SYSTEM",
                e.eventTime(), deadline, now, now, null, 0L);
    }

    /** Run a handoff on the bounded executor; a handoff already running here is not submitted twice. */
    public void submit(UUID handoffId) {
        if (!inFlight.add(handoffId)) {
            return;
        }
        try {
            pool().execute(() -> {
                try {
                    runner.run(handoffId);
                } finally {
                    inFlight.remove(handoffId);
                }
            });
        } catch (RuntimeException rejected) {
            inFlight.remove(handoffId);
            log.warn("stateful handoff {} not queued, the reconciler picks it up: {}", handoffId, rejected.toString());
        }
    }

    /** Submit a recovery run: never waits for a lease. */
    public void submitResume(UUID handoffId) {
        if (!inFlight.add(handoffId)) {
            return;
        }
        try {
            pool().execute(() -> {
                try {
                    runner.resume(handoffId);
                } finally {
                    inFlight.remove(handoffId);
                }
            });
        } catch (RuntimeException rejected) {
            inFlight.remove(handoffId);
        }
    }

    /** True when this node is running the handoff now. */
    public boolean running(UUID handoffId) {
        return inFlight.contains(handoffId);
    }

    @PreDestroy
    void shutdown() {
        ThreadPoolExecutor p = pool;
        if (p != null) {
            p.shutdownNow();
        }
    }
}

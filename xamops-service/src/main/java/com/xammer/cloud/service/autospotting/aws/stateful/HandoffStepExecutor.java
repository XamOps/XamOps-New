package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.stateful.StatefulRecords.StepRow;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.AuditRecord;
import com.xammer.cloud.service.autospotting.core.lease.FencedTx;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.spi.Step;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The write-ahead protocol of design.md 9.2 for one handoff step, the same as {@code StepExecutor} but against
 * {@link StatefulStore} and a job lease (the {@code FencedTx} job branch):
 *
 * <ol>
 *   <li><b>Intent.</b> A step with no row records {@code INTENT_RECORDED} in a fenced transaction before any
 *       cloud call, and a mutating step stamps {@code first_mutation_seq}.</li>
 *   <li><b>Execute or probe.</b> A fresh step executes; a resumed {@code INTENT_RECORDED} step probes first
 *       (did the side effect already happen?) and re-issues {@code execute} with the same deterministic token
 *       only when the probe says no.</li>
 *   <li><b>Complete.</b> {@code Done} and {@code Failed} are written terminal, with an audit record in the same
 *       transaction. {@code InProgress} leaves the row {@code INTENT_RECORDED} for the next poll.</li>
 * </ol>
 *
 * <p>The idempotency token is {@code uuidv5(handoffId, seq)}; the handoff id travels in the
 * {@code operationId} field of {@link StepContext}.
 */
@Service
public class HandoffStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(HandoffStepExecutor.class);

    private final StatefulStore store;
    private final FencedTx fenced;
    private final StatefulAudit audit;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public HandoffStepExecutor(StatefulStore store, FencedTx fenced, StatefulAudit audit) {
        this(store, fenced, audit, Clock.systemUTC());
    }

    HandoffStepExecutor(StatefulStore store, FencedTx fenced, StatefulAudit audit, Clock clock) {
        this.store = store;
        this.fenced = fenced;
        this.audit = audit;
        this.clock = clock;
    }

    StepOutcome run(LeaseHandle handle, HandoffEnv env, Step step, int seq, Duration callTimeout) {
        StepContext ctx = new StepContext(env.handoffId, seq, handle, null, callTimeout);
        Optional<StepRow> existing = store.step(env.handoffId, seq);
        if (existing.isPresent()) {
            StepRow row = existing.get();
            switch (row.status()) {
                case "DONE", "SKIPPED" -> {
                    return new StepOutcome.Done(row.output(), List.of());
                }
                case "FAILED" -> {
                    return new StepOutcome.Failed(com.xammer.cloud.service.autospotting.spi.ErrorKind.CONFLICT,
                            "STEP_FAILED_EARLIER", "The step failed before the restart.");
                }
                default -> {
                    StepOutcome probed = step.probe(ctx);
                    if (probed instanceof StepOutcome.Done done) {
                        complete(handle, env, seq, step, "DONE", done.requestIds(), done.outputJson(), null);
                        return done;
                    }
                    fenced.run(handle, () -> store.bumpAttempt(env.handoffId, seq));
                    return executeAndComplete(handle, env, ctx, step, seq);
                }
            }
        }
        boolean mutating = step.mutates();
        String input = "{\"step\":\"" + step.name() + "\"}";
        fenced.run(handle, () -> store.insertIntent(env.handoffId, seq, step.name(), ctx.idempotencyToken(), input,
                handle.generation(), mutating, clock.instant()));
        return executeAndComplete(handle, env, ctx, step, seq);
    }

    private StepOutcome executeAndComplete(LeaseHandle handle, HandoffEnv env, StepContext ctx, Step step, int seq) {
        StepOutcome outcome = step.execute(ctx);
        if (outcome instanceof StepOutcome.Done done) {
            boolean skipped = done.outputJson() != null && done.outputJson().contains("\"skipped\"");
            complete(handle, env, seq, step, skipped ? "SKIPPED" : "DONE", done.requestIds(), done.outputJson(), null);
        } else if (outcome instanceof StepOutcome.Failed failed) {
            complete(handle, env, seq, step, "FAILED", List.of(),
                    "{\"errorKind\":\"" + failed.kind().name() + "\",\"code\":\"" + failed.code() + "\"}", failed.code());
        }
        return outcome;
    }

    private void complete(LeaseHandle handle, HandoffEnv env, int seq, Step step, String status, List<String> requestIds,
                          String outputJson, String errorCode) {
        fenced.run(handle, () -> {
            store.completeStep(env.handoffId, seq, status, requestIds, outputJson, clock.instant());
            audit.write("HANDOFF_STEP", "FAILED".equals(status) ? "FAILED" : "OK", env.handoffId, seq,
                    env.row().cloudAccountId(), env.groupId, env.groupName, null, errorCode,
                    "{\"step\":\"" + step.name() + "\",\"status\":\"" + status + "\"}");
        });
        if (log.isDebugEnabled()) {
            log.debug("handoff {} step {} {} {}", env.handoffId, seq, step.name(), status);
        }
    }
}

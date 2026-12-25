package com.xammer.cloud.service.autospotting.aws.steps;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.AwsProgram;
import com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver;
import com.xammer.cloud.service.autospotting.aws.AwsRolloutProperties;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;

import java.util.Optional;

/**
 * FALLBACK_ENTER of a stateful group only (stateful design 4.4, donor rule iii): read-only, keeps the operation live
 * while AWS replaces the Spot instances with On-Demand ones, so each replacement launch is a planned MOVE that takes
 * the slot from the Spot instance it replaces. Without it the operation ended at once and every replacement found no
 * planned operation and no free slot, and was abandoned (live test 2026-12-25). Done when no Spot instance is left
 * and every desired instance is healthy, or when the operation has used its planned handoff attempts (PD-34; a
 * FALLBACK_ENTER never compensates, so it stops waiting and the reconciler applies PD-12's pause). Never terminates
 * an instance.
 */
public final class StatefulFallbackDrainStep extends AwsStep {
    public static final String NAME = "WAIT_STATEFUL_SPOT_REPLACED";

    public StatefulFallbackDrainStep(AwsStepServices services, AwsProgram program) {
        super(services, program);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    StepOutcome doExecute(StepContext ctx) {
        CloudAccount account = account().orElse(null);
        if (account == null) {
            return failed(ErrorKind.VALIDATION, "ACCOUNT_MISSING", "The connected account could not be found.");
        }
        Optional<AwsRolloutObserver.Snapshot> snap = services.observer().observe(services.view(account, program.region()),
                program.groupName());
        if (snap.isEmpty()) {
            return failed(ErrorKind.NOT_FOUND, "GROUP_NOT_FOUND", "The Auto Scaling group no longer exists.");
        }
        AwsRolloutObserver.Snapshot s = snap.get();
        String progress = "{\"message\":\"Spot instances remaining: " + s.spotNow() + "\",\"spotRemaining\":" + s.spotNow()
                + ",\"healthyInService\":" + s.healthyInService() + ",\"desired\":" + s.desired() + "}";
        if (s.spotNow() == 0 && s.healthyInService() >= s.desired()) {
            return done(progress);
        }
        if (attemptsExhausted()) {
            return done("{\"message\":\"Stopped waiting: the stateful handoffs of this operation failed "
                    + services.statefulProperties().maxPlannedHandoffAttempts() + " times\",\"spotRemaining\":" + s.spotNow() + "}");
        }
        return new StepOutcome.InProgress(AwsRolloutProperties.POLL, progress);
    }

    private boolean attemptsExhausted() {
        var store = services.statefulStore();
        var props = services.statefulProperties();
        if (store == null || props == null) {
            return false;
        }
        try {
            return store.plannedAttempts(program.operationId()) >= props.maxPlannedHandoffAttempts();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    StepOutcome doProbe(StepContext ctx) {
        return notYet(); // every poll is a fresh read; execute is the probe
    }

    @Override
    public String describeIntent(StepContext ctx) {
        return "Watch the group until AWS has replaced every Spot instance, so each data volume moves with a planned "
                + "handoff. Nothing is terminated by hand.";
    }
}

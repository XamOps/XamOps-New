package com.xammer.cloud.service.autospotting.aws.steps;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.AwsProgram;
import com.xammer.cloud.service.autospotting.aws.AwsRolloutObserver;
import com.xammer.cloud.service.autospotting.aws.AwsRolloutProperties;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.core.FallbackProperties;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.FallbackSteps;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;

import java.time.Instant;
import java.util.Optional;

/**
 * FALLBACK_ENTER of a stateful group only (stateful design 4.4, donor rule iii): read-only, keeps the operation live
 * while AWS replaces the Spot instances with On-Demand ones, so each replacement launch is a planned MOVE that takes
 * the slot from the Spot instance it replaces (live test 2026-12-25).
 *
 * <p>Done as soon as no Spot instance is left (healthy capacity is WAIT_CAPACITY's job, which follows), when the
 * operation has used its planned handoff attempts (PD-34; a FALLBACK_ENTER never compensates), or when
 * {@code autospotting.aws.fallback.enter-wait} has passed since the step started. It writes {@code startedAt}, which
 * WAIT_CAPACITY reads from the same progress, so the enter-wait bound covers both steps. While it waits it reports
 * {@code capacity} and {@code degrade} like WAIT_CAPACITY, so the FALLBACK to DEGRADED rule applies. Never terminates
 * an instance.
 */
public final class StatefulFallbackDrainStep extends AwsStep {
    public static final String NAME = FallbackSteps.WAIT_STATEFUL_SPOT_REPLACED;
    /** The outcome when enter-wait ended with Spot still in the group. */
    public static final String SPOT_REPLACEMENT_PENDING = "SPOT_REPLACEMENT_PENDING";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final FallbackProperties fallback;

    public StatefulFallbackDrainStep(AwsStepServices services, AwsProgram program, FallbackProperties fallback) {
        super(services, program);
        this.fallback = fallback;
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
        Instant now = services.clock().instant();
        JsonNode prior = prior();
        Instant startedAt = instant(prior, "startedAt");
        if (startedAt == null) {
            startedAt = now;
        }
        boolean ok = s.healthyInService() >= s.desired();
        Instant shortSince = ok ? null : (instant(prior, FallbackSteps.SHORT_SINCE) == null ? now : instant(prior, FallbackSteps.SHORT_SINCE));
        ObjectNode out = JSON.createObjectNode();
        out.put("startedAt", startedAt.toString());
        out.put(FallbackSteps.CAPACITY, ok ? FallbackSteps.OK : FallbackSteps.SHORT);
        out.put(FallbackSteps.SHORT_SINCE, shortSince == null ? null : shortSince.toString());
        out.put("degrade", !ok && !startedAt.plus(fallback.stillShort()).isAfter(now));
        out.put("message", "Spot instances remaining: " + s.spotNow());
        out.put("spotRemaining", s.spotNow());
        out.put("healthyInService", s.healthyInService());
        out.put("desired", s.desired());
        if (s.spotNow() == 0) {
            return done(out.toString());
        }
        if (attemptsExhausted()) {
            out.put("outcome", "HANDOFF_ATTEMPTS_EXHAUSTED");
            return done(out.toString());
        }
        if (!startedAt.plus(fallback.enterWait()).isAfter(now)) {
            // Round-2 review #2: gave up with Spot still in the group. Its data volumes cannot move by planned handoff
            // any more, so the group is short of fallback capacity: report SHORT and degrade, which moves it to
            // DEGRADED (FallbackEffects; DEGRADED_LONG notifies), and FallbackEffects writes a FAILED audit row.
            out.put(FallbackSteps.CAPACITY, FallbackSteps.SHORT);
            out.put(FallbackSteps.SHORT_SINCE, shortSince == null ? startedAt.toString() : shortSince.toString());
            out.put("degrade", true);
            out.put("outcome", SPOT_REPLACEMENT_PENDING);
            return done(out.toString());
        }
        return new StepOutcome.InProgress(AwsRolloutProperties.POLL, out.toString());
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

    private JsonNode prior() {
        String json = services.facts().operationProgress(program.operationId()).orElse(null);
        if (json == null || json.isBlank()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(json);
        } catch (java.io.IOException e) {
            return JSON.createObjectNode();
        }
    }

    private static Instant instant(JsonNode n, String field) {
        String v = n.path(field).asText(null);
        if (v == null || v.isBlank() || "null".equals(v)) {
            return null;
        }
        try {
            return Instant.parse(v);
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    @Override
    StepOutcome doProbe(StepContext ctx) {
        return notYet(); // every poll is a fresh read; execute is the probe
    }

    @Override
    public String describeIntent(StepContext ctx) {
        return "Watch the group until AWS has replaced every Spot instance, so each data volume moves with a planned "
                + "handoff, for up to " + fallback.enterWait().toMinutes() + " minutes. Nothing is terminated by hand.";
    }
}

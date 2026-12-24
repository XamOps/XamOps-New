package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.service.autospotting.aws.AwsErrors;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.Step;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;

/**
 * The shell of one handoff step: the shared {@link HandoffEnv}, and one place that turns an SDK failure into a
 * {@link StepOutcome.Failed} that carries only the AWS error code and never provider text (FR-SEC-06). A
 * {@code LeaseLostException} is never caught here, so the runner sees it and stops.
 */
abstract class HandoffStep implements Step {

    protected final HandoffEnv env;

    HandoffStep(HandoffEnv env) {
        this.env = env;
    }

    @Override
    public final StepOutcome execute(StepContext ctx) {
        try {
            return doExecute(ctx);
        } catch (SdkException e) {
            return fail(e);
        }
    }

    @Override
    public final StepOutcome probe(StepContext ctx) {
        try {
            return doProbe(ctx);
        } catch (SdkException e) {
            // A failed probe proves nothing; the runner re-issues execute with the same token.
            return new StepOutcome.InProgress(java.time.Duration.ZERO, null);
        }
    }

    abstract StepOutcome doExecute(StepContext ctx);

    /** Read only: has this step's effect already happened? Done if so, else a non-Done outcome. */
    StepOutcome doProbe(StepContext ctx) {
        return notYet();
    }

    @Override
    public String describeIntent(StepContext ctx) {
        return name();
    }

    static StepOutcome notYet() {
        return new StepOutcome.InProgress(java.time.Duration.ZERO, null);
    }

    static StepOutcome.Done done(String json) {
        return new StepOutcome.Done(json, java.util.List.of());
    }

    static StepOutcome.Failed failed(ErrorKind kind, String code, String message) {
        return new StepOutcome.Failed(kind, code, message);
    }

    /** Masks provider strings (FR-SEC-06); only the AWS error code is ever kept, never the message. */
    private static final com.xammer.cloud.service.autospotting.core.audit.AuditRedactor REDACTOR =
            new com.xammer.cloud.service.autospotting.core.audit.AuditRedactor(new com.fasterxml.jackson.databind.ObjectMapper());

    static StepOutcome.Failed fail(SdkException e) {
        String code = e instanceof AwsServiceException a && a.awsErrorDetails() != null
                ? REDACTOR.redactMessage(a.awsErrorDetails().errorCode()) : null;
        String stable = code == null ? "AWS_CALL_FAILED" : "AWS_" + code.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(java.util.Locale.ROOT);
        return new StepOutcome.Failed(AwsErrors.classify(e), stable,
                "AWS rejected or could not complete the request" + (code == null ? "." : " (" + code + ")."));
    }
}

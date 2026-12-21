package com.xammer.cloud.service.autospotting.aws.steps;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.AwsFingerprint;
import com.xammer.cloud.service.autospotting.aws.AwsGroupFacts;
import com.xammer.cloud.service.autospotting.aws.AwsMaintenancePolicy;
import com.xammer.cloud.service.autospotting.aws.AwsProgram;
import com.xammer.cloud.service.autospotting.aws.AwsReadOnlyView;
import com.xammer.cloud.service.autospotting.aws.AwsStepServices;
import com.xammer.cloud.service.autospotting.spi.ErrorKind;
import com.xammer.cloud.service.autospotting.spi.StepContext;
import com.xammer.cloud.service.autospotting.spi.StepOutcome;
import software.amazon.awssdk.services.autoscaling.model.AutoScalingGroup;
import java.util.Optional;
/**
 * The only step of an ACCEPT_BASELINE op (design-core.md 5.2, {@code FINALIZE_BASELINE}). DB only: it reads the group
 * and checks that the live configuration is still the one the plan showed, so XamOps never accepts a change the
 * customer did not see. Nothing is written to AWS; the runner records the accepted configuration when the op ends.
 */
public final class FinalizeBaselineStep extends AwsStep {
    public static final String NAME = "FINALIZE_BASELINE";
    public FinalizeBaselineStep(AwsStepServices services, AwsProgram program) {
        super(services, program);
    }
    @Override
    public String name() {
        return NAME;
    }
    @Override
    StepOutcome doExecute(StepContext ctx) {
        Optional<CloudAccount> account = account();
        if (account.isEmpty()) {
            return failed(ErrorKind.VALIDATION, "ACCOUNT_MISSING", "The connected account could not be found.");
        }
        AwsReadOnlyView view = services.view(account.get(), program.region());
        Optional<AutoScalingGroup> raw = services.statusReader().describeGroup(view, program.groupName());
        if (raw.isEmpty()) {
            return failed(ErrorKind.NOT_FOUND, "GROUP_NOT_FOUND", "The Auto Scaling group no longer exists.");
        }
        String live = AwsFingerprint.of(AwsGroupFacts.from(program.region(), raw.get()),
                AwsMaintenancePolicy.owns(program.config()));
        Optional<String> planned = services.facts().planLiveFingerprint(program.planId());
        if (planned.isEmpty() || !planned.get().equals(live)) {
            return failed(ErrorKind.VALIDATION, "PLAN_STALE",
                    "The group changed after this plan was made. Review a fresh plan.");
        }
        return done("{\"fingerprint\":\"" + live + "\"}");
    }
    @Override
    StepOutcome doProbe(StepContext ctx) {
        return notYet(); // read-only: re-running is the check
    }
    @Override
    public String describeIntent(StepContext ctx) {
        return "Check that the group still has the configuration shown in the plan, then keep it as the new "
                + "baseline. Nothing is changed in AWS.";
    }
}

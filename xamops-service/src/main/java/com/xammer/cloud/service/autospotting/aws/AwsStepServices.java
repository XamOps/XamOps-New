package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.audit.AuditRedactor;
import com.xammer.cloud.service.autospotting.core.ops.OperationFacts;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Optional;

/**
 * The collaborators the AWS conversion steps share (design-aws.md §2.1), bundled so a step takes one
 * argument. The only way a step reaches the write-mode client is {@link #mutating}, which first
 * re-checks {@link AwsProviderGate}: a second lock behind the confirm path's switch (p).
 */
@Component
public class AwsStepServices {

    private final CloudAccountRepository accounts;
    private final AwsViewSource views;
    private final AwsMutatingSource mutatingSource;
    private final AwsProviderGate gate;
    private final AwsEligibilityEvaluator evaluator;
    private final AwsPlanReader reader;
    private final AwsGroupStatusReader statusReader;
    private final AwsSnapshotStore snapshots;
    private final OperationFacts facts;
    private final AuditRedactor redactor;
    private final AwsRolloutObserver observer;
    private final AwsRolloutEvaluator rollout;
    private final AwsLaunchEventRecorder events;
    private final Clock clock;
    // Stateful data preservation collaborators. Optional and setter-injected so a build or test without the
    // feature, and every existing constructor call, stays unchanged (flag off means no new path, AC-SF-01).
    private com.xammer.cloud.service.autospotting.aws.AwsStatefulSource statefulSource;
    private com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties statefulProperties;
    private com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore statefulStore;
    private com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties eventProperties;

    @org.springframework.beans.factory.annotation.Autowired
    public AwsStepServices(CloudAccountRepository accounts, AwsViewSource views, AwsMutatingSource mutatingSource,
                           AwsProviderGate gate, AwsEligibilityEvaluator evaluator, AwsPlanReader reader,
                           AwsGroupStatusReader statusReader, AwsSnapshotStore snapshots, OperationFacts facts,
                           AuditRedactor redactor, AwsRolloutObserver observer, AwsRolloutEvaluator rollout,
                           AwsLaunchEventRecorder events) {
        this(accounts, views, mutatingSource, gate, evaluator, reader, statusReader, snapshots, facts, redactor,
                observer, rollout, events, Clock.systemUTC());
    }

    /** Test seam: an explicit clock. Not a Spring constructor (the public one is the only wired one). */
    AwsStepServices(CloudAccountRepository accounts, AwsViewSource views, AwsMutatingSource mutatingSource,
                    AwsProviderGate gate, AwsEligibilityEvaluator evaluator, AwsPlanReader reader,
                    AwsGroupStatusReader statusReader, AwsSnapshotStore snapshots, OperationFacts facts,
                    AuditRedactor redactor, AwsRolloutObserver observer, AwsRolloutEvaluator rollout,
                    AwsLaunchEventRecorder events, Clock clock) {
        this.accounts = accounts;
        this.views = views;
        this.mutatingSource = mutatingSource;
        this.gate = gate;
        this.evaluator = evaluator;
        this.reader = reader;
        this.statusReader = statusReader;
        this.snapshots = snapshots;
        this.facts = facts;
        this.redactor = redactor;
        this.observer = observer;
        this.rollout = rollout;
        this.events = events;
        this.clock = clock;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStateful(com.xammer.cloud.service.autospotting.aws.AwsStatefulSource source,
                     com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties properties,
                     com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore store,
                     com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties events) {
        this.statefulSource = source;
        this.statefulProperties = properties;
        this.statefulStore = store;
        this.eventProperties = events;
    }

    /** True when the listener consumes lifecycle events in non-record-only mode (design.md 7.2, EVENT_PATH). */
    public boolean eventPathActive() {
        return eventProperties != null && eventProperties.enabled() && !eventProperties.queueUrl().isBlank()
                && !eventProperties.recordOnly();
    }

    /** Test seam for the stateful collaborators. */
    public void useStateful(AwsStatefulSource source, com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties properties,
                            com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore store,
                            com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties events) {
        setStateful(source, properties, store, events);
    }

    /**
     * The stateful client of one group. Refuses unless every AWS mutation switch is on and the stateful flag is
     * on: a second lock behind the opt-in (design.md 11, "the flag gates every new path").
     */
    public AwsStatefulClient stateful(CloudAccount account, String region, String groupName) {
        gate.requireOpen();
        if (statefulSource == null || statefulProperties == null || !statefulProperties.enabled()) {
            throw new AutoSpottingApiException(org.springframework.http.HttpStatus.CONFLICT, "AS_STATEFUL_NOT_ENABLED",
                    "Stateful data preservation is not enabled.");
        }
        return statefulSource.statefulClient(account, region, groupName);
    }

    public com.xammer.cloud.service.autospotting.aws.stateful.StatefulProperties statefulProperties() {
        return statefulProperties;
    }

    public com.xammer.cloud.service.autospotting.aws.stateful.StatefulStore statefulStore() {
        return statefulStore;
    }

    private com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver identityResolver;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIdentityResolver(
            com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver identityResolver) {
        this.identityResolver = identityResolver;
    }

    /**
     * Who signs writes for the account (design 5.3). Without a resolver (unit tests) the stored access type decides.
     */
    public com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity identity(CloudAccount account) {
        if (identityResolver != null) {
            return identityResolver.resolve(account);
        }
        boolean rw = account.getAccessType() != null && "read-write".equalsIgnoreCase(account.getAccessType().trim());
        return rw ? new com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity(
                com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity.Kind.FULL,
                account.getRoleArn(), null, account.getStackTemplateVersion(),
                com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity.FAMILY_RW)
                : com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity.readOnlyIdentity();
    }

    /** The role ARN to simulate: the AutoSpotting role for an AutoSpotting-only identity, else the stored role. */
    public String simulateTarget(CloudAccount account) {
        String target = identity(account).simulateTargetArn();
        return target != null ? target : account.getRoleArn();
    }

    /** The simulation scope of a group; null (today's behaviour) unless the identity is AutoSpotting-only. */
    public AwsPlanReader.SimulationScope scope(CloudAccount account, AwsGroupFacts group, String region) {
        return identity(account).autoSpottingOnly()
                ? new AwsPlanReader.SimulationScope(group.arn(), region, group.tags()) : null;
    }

    public Optional<CloudAccount> account(Long id) {
        return id == null ? Optional.empty() : accounts.findById(id);
    }

    public AwsReadOnlyView view(CloudAccount account, String region) {
        return views.view(account, region);
    }

    /** The write-mode client; refuses unless every AWS mutation switch is on. */
    public AwsMutatingClient mutating(CloudAccount account, String region) {
        gate.requireOpen();
        return mutatingSource.mutatingClient(account, region);
    }

    /**
     * Whether a launch template version still exists: {@code TRUE}, {@code FALSE} when AWS says the template or
     * the version is gone, {@code null} when the read failed for any other reason (unknown is never treated as
     * gone). The error code goes through the redactor like every provider string (FR-SEC-06).
     */
    public Boolean templateVersionExists(AwsReadOnlyView view, AwsGroupFacts.LtSpec spec) {
        if (spec == null) {
            return Boolean.FALSE;
        }
        String version = spec.version() == null || spec.version().isBlank() ? "$Default" : spec.version();
        try {
            software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplateVersionsRequest.Builder rb =
                    software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplateVersionsRequest.builder().versions(version);
            if (spec.id() != null) {
                rb.launchTemplateId(spec.id());
            } else {
                rb.launchTemplateName(spec.name());
            }
            return !view.ec2().describeLaunchTemplateVersions(rb.build()).launchTemplateVersions().isEmpty();
        } catch (software.amazon.awssdk.awscore.exception.AwsServiceException e) {
            String code = e.awsErrorDetails() == null ? "" : redactor.redactMessage(e.awsErrorDetails().errorCode());
            return code != null && code.startsWith("InvalidLaunchTemplate") && code.contains("NotFound")
                    ? Boolean.FALSE : null;
        } catch (software.amazon.awssdk.core.exception.SdkException e) {
            return null;
        }
    }

    public AwsEligibilityEvaluator evaluator() {
        return evaluator;
    }

    public AwsPlanReader reader() {
        return reader;
    }

    public AwsGroupStatusReader statusReader() {
        return statusReader;
    }

    public AwsSnapshotStore snapshots() {
        return snapshots;
    }

    public OperationFacts facts() {
        return facts;
    }

    public AuditRedactor redactor() {
        return redactor;
    }

    public AwsRolloutObserver observer() {
        return observer;
    }

    public AwsRolloutEvaluator rollout() {
        return rollout;
    }

    public AwsLaunchEventRecorder events() {
        return events;
    }

    public Clock clock() {
        return clock;
    }
}

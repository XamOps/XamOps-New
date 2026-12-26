package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventStore;
import org.junit.jupiter.api.Test;

import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentityResolver;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties;
import com.xammer.cloud.service.autospotting.core.JobRunner;
import com.xammer.cloud.service.autospotting.core.lease.LeaseProperties;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.Output;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import software.amazon.awssdk.services.eventbridge.model.DescribeRuleRequest;
import software.amazon.awssdk.services.eventbridge.model.DescribeRuleResponse;
import software.amazon.awssdk.services.eventbridge.model.RuleState;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** AC-EVT-04: only COVERED passes; MISSING, SKIPPED, UNKNOWN and an unreadable table all block. */
class AwsCoverageJobTest {

    private static CloudAccount account() {
        CloudAccount a = new CloudAccount();
        a.setId(5L);
        return a;
    }

    private static AwsRegionCoverage with(String status) {
        AwsEventStore store = mock(AwsEventStore.class);
        when(store.coverageStatus(5L, "ap-south-1")).thenReturn(Optional.ofNullable(status));
        return new AwsRegionCoverage(store);
    }

    @Test
    void onlyCoveredPasses() {
        assertThat(with("COVERED").covered(account(), "ap-south-1")).isTrue();
        assertThat(with("MISSING").covered(account(), "ap-south-1")).isFalse();
        assertThat(with("SKIPPED").covered(account(), "ap-south-1")).isFalse();
        assertThat(with("UNKNOWN").covered(account(), "ap-south-1")).isFalse();
        assertThat(with(null).covered(account(), "ap-south-1")).isFalse();
    }

    @Test
    void anUnreadableTableFailsClosed() {
        AwsEventStore store = mock(AwsEventStore.class);
        when(store.coverageStatus(5L, "ap-south-1")).thenThrow(new IllegalStateException("db down"));
        assertThat(new AwsRegionCoverage(store).covered(account(), "ap-south-1")).isFalse();
        assertThat(new AwsRegionCoverage().covered(account(), "ap-south-1")).isFalse();
    }

    @Test
    void stackOutputsSplitIntoRegions() {
        assertThat(AwsCoverageJob.split("ap-south-1, us-east-1,us-east-1")).containsExactly("ap-south-1", "us-east-1");
        assertThat(AwsCoverageJob.split("none")).isEmpty();
        assertThat(AwsCoverageJob.split(null)).isEmpty();
        assertThat(AwsCoverageJob.split("bad region,eu-west-2")).isEqualTo(List.of("eu-west-2"));
    }

    // ---- the identity names the events stack (design 5.3, section 17 OQ-13) ----

    private static final String OWN_STACK = "arn:aws:cloudformation:ap-south-1:111122223333:stack/read-only/1";
    private static final String AS_STACK = "arn:aws:cloudformation:ap-south-1:111122223333:stack/as/2";

    private final FakeAws aws = new FakeAws();
    private final CloudAccountRepository accounts = mock(CloudAccountRepository.class);
    private final AwsEventStore store = mock(AwsEventStore.class);
    private final AutoSpottingIdentityResolver resolver = mock(AutoSpottingIdentityResolver.class);

    private AwsCoverageJob job() {
        AwsEventProperties props = new AwsEventProperties(false, true,
                "https://sqs.ap-south-1.amazonaws.com/982534352845/xamops-autospotting-events-uat.fifo", false);
        AwsCoverageJob job = new AwsCoverageJob(accounts, (a, r) -> aws.view(), store, props, mock(JobRunner.class),
                mock(LeaseProperties.class));
        job.setIdentityResolver(resolver);
        return job;
    }

    private CloudAccount readOnlyAccount(String ownStackId) {
        CloudAccount a = FakeAws.account();
        a.setId(5L);
        a.setStatus("CONNECTED");
        a.setStackId(ownStackId);
        a.setStackRegion("ap-south-1");
        when(accounts.findByProvider("AWS")).thenReturn(List.of(a));
        return a;
    }

    private void identity(CloudAccount a, AutoSpottingIdentity.Kind kind, AutoSpottingIdentity.StackRef stack) {
        when(resolver.resolve(a)).thenReturn(new AutoSpottingIdentity(kind, "arn:aws:iam::1:role/r", stack, null,
                kind == AutoSpottingIdentity.Kind.FULL ? "rw" : "as"));
        when(store.coverage(5L)).thenReturn(List.of());
    }

    private void stackWithOutputs(Output... outputs) {
        when(aws.cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().stackId(AS_STACK).outputs(outputs).build()).build());
        when(aws.events.describeRule(any(DescribeRuleRequest.class))).thenReturn(
                DescribeRuleResponse.builder().state(RuleState.ENABLED).build());
    }

    private static Output out(String k, String v) {
        return Output.builder().outputKey(k).outputValue(v).build();
    }

    @Test
    void runDueSkipsAReadOnlyAccountWithNoEventsStack() {
        CloudAccount a = readOnlyAccount(OWN_STACK);
        identity(a, AutoSpottingIdentity.Kind.READ_ONLY, null);
        assertThat(job().runDue()).isZero();
        verify(store, never()).upsertCoverage(anyLong(), anyString(), anyString(), any(), any());
    }

    @Test
    void runDueChecksAnAutoSpottingOnlyAccountWhoseOwnStackIdIsBlank() {
        CloudAccount a = readOnlyAccount(null);
        identity(a, AutoSpottingIdentity.Kind.AUTOSPOTTING_ONLY, new AutoSpottingIdentity.StackRef(AS_STACK, "ap-south-1"));
        stackWithOutputs(out("AutoSpottingEventRegions", "ap-south-1"), out("AutoSpottingForwarderRoleId", "AROAEXAMPLEEXAMPLE1"));
        assertThat(job().runDue()).isEqualTo(1);
        verify(store).upsertCoverage(eq(5L), eq("ap-south-1"), eq("COVERED"), any(), any());
        verify(store).storeForwarderRoleId(5L, "AROAEXAMPLEEXAMPLE1");
        // the stack read named the identity's stack, not the account's own
        org.mockito.ArgumentCaptor<DescribeStacksRequest> req = org.mockito.ArgumentCaptor.forClass(DescribeStacksRequest.class);
        verify(aws.cfn).describeStacks(req.capture());
        assertThat(req.getValue().stackName()).isEqualTo(AS_STACK);
    }

    @Test
    void anAutoSpottingOnlyStackWithoutTheEventPathBlocksLikeUnknownNeverEventsOff() {
        CloudAccount a = readOnlyAccount(null);
        identity(a, AutoSpottingIdentity.Kind.AUTOSPOTTING_ONLY, new AutoSpottingIdentity.StackRef(AS_STACK, "ap-south-1"));
        when(store.coverage(5L)).thenReturn(List.of(new AwsEventStore.CoverageRow("ap-south-1", "COVERED", "[]",
                java.time.Instant.EPOCH, null)));
        stackWithOutputs(out("AutoSpottingStatus", "disabled"));
        job().checkAccount(a);
        verify(store).upsertCoverage(eq(5L), eq("ap-south-1"), eq("UNKNOWN"), any(), any());
        verify(store, never()).deleteCoverageNotIn(anyLong(), anyList());
    }

    @Test
    void checkAccountWritesNothingWhenNoEventsStackIsKnown() {
        CloudAccount a = readOnlyAccount(null);
        identity(a, AutoSpottingIdentity.Kind.AUTOSPOTTING_ONLY, null);
        job().checkAccount(a);
        verify(store, never()).upsertCoverage(anyLong(), anyString(), anyString(), any(), any());
        verify(store, never()).deleteCoverageNotIn(anyLong(), anyList());
    }

    @Test
    void aFullAccountStillUsesItsOwnStack() {
        CloudAccount a = readOnlyAccount(OWN_STACK);
        a.setAccessType("read-write");
        identity(a, AutoSpottingIdentity.Kind.FULL, new AutoSpottingIdentity.StackRef(OWN_STACK, "ap-south-1"));
        stackWithOutputs(out("AutoSpottingEventRegions", "ap-south-1"));
        assertThat(job().runDue()).isEqualTo(1);
        org.mockito.ArgumentCaptor<DescribeStacksRequest> req = org.mockito.ArgumentCaptor.forClass(DescribeStacksRequest.class);
        verify(aws.cfn).describeStacks(req.capture());
        assertThat(req.getValue().stackName()).isEqualTo(OWN_STACK);
    }
}

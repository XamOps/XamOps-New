package com.xammer.cloud.service.autospotting.aws.connection;

import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.dto.autospotting.v2.AsConnectionDto;
import com.xammer.cloud.dto.autospotting.v2.AsQuickCreateDto;
import com.xammer.cloud.repository.FeatureConnectionRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.autospotting.aws.AwsAutoSpottingClientFactory;
import com.xammer.cloud.service.autospotting.aws.AwsCoverageJob;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader;
import com.xammer.cloud.service.autospotting.aws.AwsPlanReader.PermissionCheck;
import com.xammer.cloud.service.autospotting.aws.AwsReadOnlyView;
import com.xammer.cloud.service.autospotting.aws.AwsViewSource;
import com.xammer.cloud.service.autospotting.aws.events.AwsEventProperties;
import com.xammer.cloud.service.autospotting.core.AccountDeletionGuard;
import com.xammer.cloud.service.autospotting.core.AsRoleMissingExit;
import com.xammer.cloud.service.autospotting.core.AutoSpottingApiException;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.ConnectionAction;
import com.xammer.cloud.service.autospotting.core.AutoSpottingAuthorization.Decision;
import com.xammer.cloud.service.autospotting.core.audit.AuditRedactor;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter;
import com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.Actor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.Output;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import software.amazon.awssdk.services.iam.IamClient;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.AssumedRoleUser;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The connection service with fake STS, CloudFormation and IAM clients and an in-memory repository: no AWS call,
 * no database (design section 12).
 */
class AsConnectionServiceTest {
    static final String AWS_ID = "111122223333";
    static final String ROLE = "arn:aws:iam::" + AWS_ID + ":role/XamOpsAutoSpottingRole";
    static final String ASSUMED = "arn:aws:sts::" + AWS_ID + ":assumed-role/XamOpsAutoSpottingRole/xamops-autospotting";
    static final String STACK_ID = "arn:aws:cloudformation:ap-south-1:" + AWS_ID + ":stack/XamOps-AutoSpotting-acme/abc";

    /** A fixed clock the tests move. */
    static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-12-28T10:00:00Z");

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    final Map<Long, FeatureConnection> rows = new HashMap<>();
    final FeatureConnectionRepository repo = mock(FeatureConnectionRepository.class);
    final StsClient sts = sdkMock(StsClient.class);
    final CloudFormationClient cfn = sdkMock(CloudFormationClient.class);
    final IamClient iam = sdkMock(IamClient.class);
    final AwsViewSource views = mock(AwsViewSource.class);
    final AwsPlanReader reader = mock(AwsPlanReader.class);
    final AutoSpottingIdentityResolver resolver = mock(AutoSpottingIdentityResolver.class);
    final AwsAutoSpottingClientFactory factory = mock(AwsAutoSpottingClientFactory.class);
    final AwsClientProvider provider = mock(AwsClientProvider.class);
    final AwsCoverageJob coverage = mock(AwsCoverageJob.class);
    final AutoSpottingAuthorization authorization = mock(AutoSpottingAuthorization.class);
    final AccountDeletionGuard guard = mock(AccountDeletionGuard.class);
    final AutoSpottingAuditWriter audit = mock(AutoSpottingAuditWriter.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final MovableClock clock = new MovableClock();
    final AsRoleMissingExit roleExit = mock(AsRoleMissingExit.class);
    final AsControlGapRecorder gapRecorder = mock(AsControlGapRecorder.class);
    final ClientUserDetails user = mock(ClientUserDetails.class);
    AwsEventProperties eventProps = new AwsEventProperties(false, true,
            "https://sqs.ap-south-1.amazonaws.com/982534352845/xamops-autospotting-events-uat.fifo", false);
    AsConnectionService service;
    CloudAccount account;
    Stack stack;

    @SuppressWarnings("unchecked")
    static <T> T sdkMock(Class<T> type) {
        return Mockito.mock(type, inv -> {
            if (inv.getMethod().isDefault() && inv.getArguments().length == 1
                    && inv.getArguments()[0] instanceof Consumer) {
                return inv.callRealMethod();
            }
            return Mockito.RETURNS_DEFAULTS.answer(inv);
        });
    }

    static AsConnectionProperties props(boolean enabled, String allow) {
        return new AsConnectionProperties(enabled, allow, "https://b.s3.ap-south-1.amazonaws.com/o.yml",
                "https://b.s3.ap-south-1.amazonaws.com/n.yaml", "ap-south-1",
                "arn:aws:iam::999999999999:role/xamops-backend", "XamOpsAutoSpottingRole", "", "",
                Duration.ofHours(24), Duration.ofDays(7), Duration.ofDays(30), Duration.ofSeconds(10), 3, 3);
    }

    @BeforeEach
    void setUp() {
        when(repo.findByCloudAccountIdAndFeature(any(), anyString())).thenAnswer(inv ->
                Optional.ofNullable(rows.get((Long) inv.getArgument(0))));
        when(repo.save(any(FeatureConnection.class))).thenAnswer(inv -> {
            FeatureConnection c = inv.getArgument(0);
            rows.put(c.getCloudAccountId(), c);
            return c;
        });
        when(repo.findByFeatureAndStateIn(anyString(), any())).thenAnswer(inv -> {
            java.util.Collection<String> states = inv.getArgument(1);
            return rows.values().stream().filter(r -> states.contains(r.getState())).toList();
        });
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Decision ok = new Decision(true, AutoSpottingAuthorization.Role.CLIENT_OWNER, Actor.user(9L, "ROLE_USER"),
                false, null, null, null);
        when(authorization.authorizeConnectionManagement(any(), any(), any(), any())).thenReturn(ok);
        when(guard.check(any())).thenReturn(new AccountDeletionGuard.Check(List.of(), List.of(), "/p"));
        when(views.view(any(), anyString())).thenReturn(new AwsReadOnlyView("ap-south-1", null, null, null, cfn,
                null, null, null, null, iam));
        when(repo.findByCloudAccountIdInAndFeature(any(), anyString())).thenAnswer(inv -> {
            java.util.Collection<Long> ids = inv.getArgument(0);
            return rows.values().stream().filter(r -> ids.contains(r.getCloudAccountId())).toList();
        });
        when(user.getId()).thenReturn(9L);
        Client client = new Client();
        client.setId(77L);
        account = new CloudAccount();
        account.setId(5L);
        account.setClient(client);
        account.setProvider("AWS");
        account.setStatus("CONNECTED");
        account.setAccessType("read-only");
        account.setRoleArn("arn:aws:iam::" + AWS_ID + ":role/XamOpsReadOnly");
        account.setAwsAccountId(AWS_ID);
        account.setAccountName("Acme Prod");
        stack = stack("CREATE_COMPLETE", "as-2026.12.1");
        stubStack(stack);
        when(reader.checkPermissions(any(), anyString(), any(), any())).thenReturn(PermissionCheck.ok());
        build(props(true, "*"));
        assumeSucceeds();
    }

    private void build(AsConnectionProperties properties) {
        service = new AsConnectionService(repo, properties, sts, new AsStackLookup(views), views, reader, resolver,
                factory, provider, coverage, eventProps, authorization, guard, audit,
                new AuditRedactor(new com.fasterxml.jackson.databind.ObjectMapper()), events, tm(), roleExit, gapRecorder, clock);
    }

    private static PlatformTransactionManager tm() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return tm;
    }

    static Stack stack(String status, String version) {
        return Stack.builder().stackId(STACK_ID).stackName("XamOps-AutoSpotting-AcmeProd").stackStatus(status)
                .outputs(Output.builder().outputKey("AutoSpottingRoleArn").outputValue(ROLE).build(),
                        Output.builder().outputKey("TemplateVersion").outputValue(version).build(),
                        Output.builder().outputKey("AutoSpottingForwarderRoleId").outputValue("AROAEXAMPLEEXAMPLE1").build())
                .parameters(Parameter.builder().parameterKey("AllowedRegions").parameterValue("eu-west-1,us-east-1").build(),
                        Parameter.builder().parameterKey("RequireOptInTag").parameterValue("true").build())
                .build();
    }

    private void stubStack(Stack s) {
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(
                DescribeStacksResponse.builder().stacks(s).build());
    }

    /** A lookup by name fails like CloudFormation does for a missing stack; a listing returns no stacks. */
    private void stubNoStack() {
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenAnswer(inv -> {
            DescribeStacksRequest r = inv.getArgument(0);
            if (r.stackName() != null) {
                throw AwsServiceException.builder().statusCode(400).message("does not exist").build();
            }
            return DescribeStacksResponse.builder().stacks(List.of()).build();
        });
    }

    private void assumeSucceeds() {
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenReturn(AssumeRoleResponse.builder()
                .assumedRoleUser(AssumedRoleUser.builder().arn(ASSUMED).assumedRoleId("x:xamops-autospotting").build())
                .build());
    }

    private void assumeDenied() {
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenThrow(
                AwsServiceException.builder().statusCode(403).message("not authorized").build());
    }

    private FeatureConnection pending() {
        service.createQuickCreate(account, user);
        return rows.get(5L);
    }

    private FeatureConnection connected() {
        pending();
        clock.advance(Duration.ofSeconds(30));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("CONNECTED");
        return rows.get(5L);
    }

    // ---- quick-create ----

    @Test
    void quickCreateIssuesAPendingRowWithAnExpiringUuidAndAComputedRoleArn() {
        AsQuickCreateDto dto = service.createQuickCreate(account, user);
        FeatureConnection c = rows.get(5L);
        assertThat(c.getState()).isEqualTo("PENDING");
        assertThat(c.getExternalId()).hasSize(36);
        assertThat(c.getRoleArn()).isEqualTo(ROLE);
        assertThat(c.getPendingExpiresAt()).isEqualTo(clock.now.plus(Duration.ofHours(24)));
        assertThat(dto.url()).contains("param_ExternalId=" + c.getExternalId());
        assertThat(dto.stackName()).isEqualTo("XamOps-AutoSpotting-AcmeProd");
        assertThat(dto.capabilitiesNote()).contains("xamops:never-touch");
        verify(audit).write(any());
    }

    @Test
    void aSecondQuickCreateWhilePendingReturnsTheSameLink() {
        String first = service.createQuickCreate(account, user).url();
        String second = service.createQuickCreate(account, user).url();
        assertThat(second).isEqualTo(first);
    }

    @Test
    void anExpiredPendingLinkGetsANewExternalId() {
        pending();
        String old = rows.get(5L).getExternalId();
        clock.advance(Duration.ofHours(25));
        service.createQuickCreate(account, user);
        assertThat(rows.get(5L).getExternalId()).isNotEqualTo(old);
        assertThat(rows.get(5L).getPendingExpiresAt()).isAfter(clock.now);
    }

    @Test
    void quickCreateIsRefusedWhileConnectedAndNoRotationHappens() {
        connected();
        String id = rows.get(5L).getExternalId();
        assertThatThrownBy(() -> service.createQuickCreate(account, user)).isInstanceOfSatisfying(
                AutoSpottingApiException.class, e -> assertThat(e.getCode()).isEqualTo("AS_ONLY_ALREADY_CONNECTED"));
        assertThat(rows.get(5L).getExternalId()).isEqualTo(id);
    }

    @Test
    void quickCreateAfterDisconnectResetsTheRowWithANewExternalId() {
        FeatureConnection c = connected();
        String old = c.getExternalId();
        service.disconnect(account, user, "bye", false);
        assertThat(rows.get(5L).getExternalId()).isNull();
        service.createQuickCreate(account, user);
        FeatureConnection again = rows.get(5L);
        assertThat(again.getState()).isEqualTo("PENDING");
        assertThat(again.getExternalId()).isNotNull().isNotEqualTo(old);
        assertThat(again.getStackId()).isNull();
        assertThat(again.getTemplateVersion()).isNull();
        assertThat(again.getPermissionsVerified()).isNull();
        assertThat(again.getConnectedAt()).isNull();
    }

    @Test
    void quickCreateRefusalsFollowTheDocumentedOrder() {
        // flag first
        build(props(false, "*"));
        assertCode(() -> service.createQuickCreate(account, user), "AS_ONLY_NOT_AVAILABLE");
        build(props(true, "*"));
        // authorization before the account checks
        when(authorization.authorizeConnectionManagement(any(), any(), any(), any())).thenThrow(
                new AutoSpottingApiException(HttpStatus.FORBIDDEN, "AS_FORBIDDEN_ROLE", "no"));
        account.setProvider("GCP");
        assertCode(() -> service.createQuickCreate(account, user), "AS_FORBIDDEN_ROLE");
        Decision ok = new Decision(true, AutoSpottingAuthorization.Role.CLIENT_OWNER, Actor.user(9L, "R"), false,
                null, null, null);
        Mockito.doReturn(ok).when(authorization).authorizeConnectionManagement(any(), any(), any(), any());
        assertCode(() -> service.createQuickCreate(account, user), "AS_PROVIDER_NOT_READY");
        account.setProvider("AWS");
        account.setStatus("PENDING");
        assertCode(() -> service.createQuickCreate(account, user), "AUTOSPOTTING_CONNECTION_NOT_VERIFIED");
        account.setStatus("CONNECTED");
        account.setAccessType("read-write");
        assertCode(() -> service.createQuickCreate(account, user), "AS_ONLY_NOT_NEEDED");
        account.setAccessType("read-only");
        account.setCspManaged(true);
        assertCode(() -> service.createQuickCreate(account, user), "AS_ONLY_NOT_AVAILABLE");
        account.setCspManaged(false);
        build(props(true, "1,2"));
        assertCode(() -> service.createQuickCreate(account, user), "AS_ONLY_NOT_AVAILABLE");
    }

    @Test
    void quickCreateNeedsEventsConfiguration() {
        eventProps = new AwsEventProperties(false, false, "", false);
        build(props(true, "*"));
        assertCode(() -> service.createQuickCreate(account, user), "AS_ONLY_EVENTS_NOT_CONFIGURED");
    }

    @Test
    void quickCreateIsRateLimitedPerHour() {
        for (int i = 0; i < 3; i++) {
            service.createQuickCreate(account, user);
        }
        assertThatThrownBy(() -> service.createQuickCreate(account, user)).isInstanceOfSatisfying(
                AutoSpottingApiException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("AS_RATE_LIMITED");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                });
        clock.advance(Duration.ofMinutes(61));
        service.createQuickCreate(account, user);
    }

    // ---- live-test defects (AutoSpotting-only connection) ----
    @Test
    void d1AStackStillCreatingWithoutOutputsIsFoundByItsName() {
        pending();
        stubStack(Stack.builder().stackId(STACK_ID).stackName("XamOps-AutoSpotting-AcmeProd")
                .stackStatus("CREATE_IN_PROGRESS").build());
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("PENDING");
        assertThat(dto.failureCode()).isEqualTo("STACK_CREATING");
    }
    @Test
    void d9ARecreatedStackIsFoundByNameWhenTheStoredStackIsDeleted() {
        FeatureConnection c = connected();
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(clock.now);
        Stack deleted = Stack.builder().stackId(STACK_ID).stackName("XamOps-AutoSpotting-AcmeProd")
                .stackStatus("DELETE_COMPLETE").build();
        Stack recreated = stack("CREATE_COMPLETE", "as-2026.12.1").toBuilder()
                .stackId(STACK_ID.replace("/abc", "/def")).build();
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenAnswer(inv -> {
            DescribeStacksRequest r = inv.getArgument(0);
            Stack hit = STACK_ID.equals(r.stackName()) ? deleted : recreated;
            return DescribeStacksResponse.builder().stacks(hit).build();
        });
        clock.advance(Duration.ofMinutes(15));
        assertThat(service.verify(account, user).state()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getStackId()).endsWith("/def");
    }
    @Test
    void d4XamOpsOwnExpiredCredentialsAreNotTheCustomersRoleFailing() {
        connected();
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenThrow(AwsServiceException.builder().statusCode(403)
                .awsErrorDetails(software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder()
                        .errorCode("ExpiredToken").build()).message("expired").build());
        clock.advance(Duration.ofMinutes(1));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.failureCode()).isEqualTo("PROBE_UNAVAILABLE");
        assertThat(dto.state()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getConsecutiveFailures()).isZero();
    }
    @Test
    void d7ARotationExternalIdStopsWorkingWhenItsWindowEnds() {
        FeatureConnection c = connected();
        String old = c.getExternalId();
        String next = service.rotate(account, user).newExternalId();
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenAnswer(inv -> {
            AssumeRoleRequest r = inv.getArgument(0);
            if (next.equals(r.externalId())) {
                throw AwsServiceException.builder().statusCode(403).message("not authorized").build();
            }
            return AssumeRoleResponse.builder().assumedRoleUser(AssumedRoleUser.builder().arn(ASSUMED)
                    .assumedRoleId("x:xamops-autospotting").build()).build();
        });
        clock.advance(Duration.ofHours(1));
        service.verify(account, user);
        // a healthy probe inside the window keeps the window
        assertThat(rows.get(5L).getNextExternalId()).isEqualTo(next);
        assertThat(rows.get(5L).getPendingExpiresAt()).isNotNull();
        clock.advance(Duration.ofHours(25));
        service.verify(account, user);
        assertThat(rows.get(5L).getNextExternalId()).isNull();
        assertThat(rows.get(5L).getExternalId()).isEqualTo(old);
    }
    // ---- D-8 role-missing exit and D-10 hide-only flag ----
    @Test
    void d8EnteringRoleMissingTellsTheOwner() {
        connected();
        assumeDenied();
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        verify(roleExit).noticeRoleMissing(any(), any());
        verify(roleExit, never()).releaseGroups(any(), any(), any());
    }
    @Test
    void d8AConfirmedExitReleasesTheGroupsFromTheDayTheRoleWentMissing() {
        connected();
        FeatureConnection c = rows.get(5L);
        Instant since = clock.now.minus(Duration.ofDays(3));
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(since);
        when(roleExit.releaseGroups(any(), any(), any())).thenReturn(2);
        service.disconnect(account, user, "gone", true);
        verify(roleExit).releaseGroups(any(), org.mockito.ArgumentMatchers.eq(since), any());
        verify(roleExit).noticeExit(any(), org.mockito.ArgumentMatchers.eq(since), org.mockito.ArgumentMatchers.eq(2));
        assertThat(rows.get(5L).getState()).isEqualTo("DISCONNECTED");
    }
    @Test
    void d8TheThirtyDayExpiryReleasesTheGroups() {
        connected();
        FeatureConnection c = rows.get(5L);
        Instant since = clock.now.minus(Duration.ofDays(31));
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(since);
        service.runHealthPass(ids -> List.of(account), 10);
        verify(roleExit).releaseGroups(any(), org.mockito.ArgumentMatchers.eq(since), any());
        verify(roleExit).noticeExit(any(), org.mockito.ArgumentMatchers.eq(since), org.mockito.ArgumentMatchers.anyInt());
        assertThat(rows.get(5L).getState()).isEqualTo("DISCONNECTED");
    }
    @Test
    void d8AFailedGroupReleaseKeepsTheConnectionRoleMissingForARetry() {
        connected();
        FeatureConnection c = rows.get(5L);
        Instant since = clock.now.minus(Duration.ofDays(31));
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(since);
        when(roleExit.releaseGroups(any(), any(), any())).thenThrow(new AutoSpottingApiException(
                org.springframework.http.HttpStatus.CONFLICT, "AS_ONLY_RELEASE_INCOMPLETE", "x"));
        service.runHealthPass(ids -> List.of(account), 10);
        assertThat(rows.get(5L).getState()).isEqualTo("ROLE_MISSING");
        assertThat(rows.get(5L).getRoleMissingSince()).isEqualTo(since);
        verify(roleExit, never()).noticeExit(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.disconnect(account, user, "gone", true))
                .isInstanceOf(AutoSpottingApiException.class);
        assertThat(rows.get(5L).getState()).isEqualTo("ROLE_MISSING");
    }
    @Test
    void theControlGapFollowsEveryStateChangeOfTheConnection() {
        connected();
        org.mockito.Mockito.clearInvocations(gapRecorder);
        assumeDenied();
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        org.mockito.ArgumentCaptor<FeatureConnection> seen = org.mockito.ArgumentCaptor.forClass(FeatureConnection.class);
        verify(gapRecorder, org.mockito.Mockito.atLeast(3)).sync(seen.capture(), any());
        assertThat(seen.getValue().getState()).isEqualTo("ROLE_MISSING");
        service.disconnect(account, user, "gone", true);
        verify(gapRecorder, org.mockito.Mockito.atLeast(4)).sync(any(), any());
    }
    @Test
    void deletingTheAccountClosesTheOpenGapBeforeTheRowGoes() {
        connected();
        service.onAccountDeleted(5L, AWS_ID);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(gapRecorder, repo);
        order.verify(gapRecorder).closeOnDeletion(org.mockito.ArgumentMatchers.eq(5L), anyString(), any());
        order.verify(repo).deleteByCloudAccountId(5L);
    }
    @Test
    void releaseForDeletionMarksTheGroupsFromTheDayTheRoleWentMissing() {
        connected();
        FeatureConnection c = rows.get(5L);
        Instant since = clock.now.minus(Duration.ofDays(40));
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(since);
        when(roleExit.releaseGroups(any(), any(), any())).thenReturn(3);
        service.releaseGroupsForDeletion(account);
        verify(roleExit).releaseGroups(any(), org.mockito.ArgumentMatchers.eq(since), any());
        verify(roleExit).noticeExit(any(), org.mockito.ArgumentMatchers.eq(since), org.mockito.ArgumentMatchers.eq(3));
    }
    @Test
    void releaseForDeletionFailureIsNotSwallowed() {
        connected();
        rows.get(5L).setState("ROLE_MISSING");
        when(roleExit.releaseGroups(any(), any(), any())).thenThrow(new AutoSpottingApiException(
                org.springframework.http.HttpStatus.CONFLICT, "AS_ONLY_RELEASE_INCOMPLETE", "x"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.releaseGroupsForDeletion(account))
                .isInstanceOf(AutoSpottingApiException.class);
    }
    // ---- OQ-32 notices: connected, unusable, disconnected ----
    @Test
    void oq32FirstConnectTellsTheOwnerOnceAndAReProbeDoesNot() {
        connected();
        verify(roleExit).noticeConnected(any(), any(), org.mockito.ArgumentMatchers.eq(false));
        clock.advance(Duration.ofMinutes(15));
        service.verify(account, user);
        verify(roleExit, org.mockito.Mockito.times(1)).noticeConnected(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(roleExit, never()).noticeRoleUnusable(any(), any(), any());
    }
    @Test
    void oq32ARestoreAfterTheRoleWentMissingIsNoticedAsRestored() {
        FeatureConnection c = connected();
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(clock.now);
        org.mockito.Mockito.clearInvocations(roleExit);
        clock.advance(Duration.ofMinutes(15));
        service.verify(account, user);
        verify(roleExit).noticeConnected(any(), any(), org.mockito.ArgumentMatchers.eq(true));
    }
    @Test
    void oq32DeniedPermissionsAreNoticedOnceNotOnEveryProbe() {
        connected();
        org.mockito.Mockito.clearInvocations(roleExit);
        when(reader.checkPermissions(any(), anyString(), any(), any())).thenReturn(
                new PermissionCheck(List.of("autoscaling:DeleteTags"), false));
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        verify(roleExit, org.mockito.Mockito.times(1)).noticeRoleUnusable(any(), any(),
                org.mockito.ArgumentMatchers.eq("PERMISSIONS_MISSING"));
        verify(roleExit, never()).noticeConnected(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }
    @Test
    void oq32AnUnreadableStackIsNoticedOnce() {
        connected();
        org.mockito.Mockito.clearInvocations(roleExit);
        stubNoStack();
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        assertThat(rows.get(5L).getState()).isEqualTo("STACK_UNREADABLE");
        verify(roleExit, org.mockito.Mockito.times(1)).noticeRoleUnusable(any(), any(),
                org.mockito.ArgumentMatchers.eq("STACK_UNREADABLE"));
    }
    @Test
    void oq32ADisconnectIsNoticedButAPendingCancelAndTheRoleGoneExitAreNot() {
        connected();
        service.disconnect(account, user, "bye", false);
        verify(roleExit).noticeDisconnected(any(), any());
        org.mockito.Mockito.clearInvocations(roleExit);
        pending();
        service.disconnect(account, user, "never mind", false);
        FeatureConnection c = rows.get(5L);
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(clock.now.minus(Duration.ofDays(2)));
        service.disconnect(account, user, "gone", true);
        verify(roleExit, never()).noticeDisconnected(any(), any());
    }
    @Test
    void oq32ANoticeThatFailsToRecordDoesNotFailTheStateChange() {
        pending();
        org.mockito.Mockito.doThrow(new IllegalStateException("outbox down")).when(roleExit)
                .noticeConnected(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        clock.advance(Duration.ofSeconds(30));
        assertThat(service.verify(account, user).state()).isEqualTo("CONNECTED");
    }
    @Test
    void theUpdateGuideIsAuthorizedAndAnAuthorizationFailureReturnsNothing() {
        connected();
        org.assertj.core.api.Assertions.assertThat(service.updateGuide(account, user).templateUrl()).isNotBlank();
        verify(authorization).authorizeConnectionManagement(user, account,
                AutoSpottingAuthorization.ConnectionAction.UPDATE_GUIDE, null);
        when(authorization.authorizeConnectionManagement(any(), any(), org.mockito.ArgumentMatchers.eq(
                AutoSpottingAuthorization.ConnectionAction.UPDATE_GUIDE), any())).thenThrow(new AutoSpottingApiException(
                org.springframework.http.HttpStatus.FORBIDDEN, "AS_FORBIDDEN_ROLE", "no"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateGuide(account, user))
                .isInstanceOf(AutoSpottingApiException.class);
    }
    @Test
    void d9QuickCreateOnRoleMissingKeepsTheStoredStackName() {
        FeatureConnection c = connected();
        c.setState("ROLE_MISSING");
        c.setRoleMissingSince(clock.now);
        c.setStackName("my-renamed-stack");
        service.createQuickCreate(account, user);
        assertThat(rows.get(5L).getStackName()).isEqualTo("my-renamed-stack");
    }
    @Test
    void d9ARecoveryAfterRoleMissingIsAuditedAsRestoredEvenViaStackUnreadable() {
        FeatureConnection c = connected();
        c.setState("STACK_UNREADABLE");
        c.setRoleMissingSince(clock.now);
        clock.advance(Duration.ofMinutes(15));
        service.verify(account, user);
        assertThat(rows.get(5L).getState()).isEqualTo("CONNECTED");
        org.mockito.ArgumentCaptor<com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.AuditRecord> e =
                org.mockito.ArgumentCaptor.forClass(
                        com.xammer.cloud.service.autospotting.core.audit.AutoSpottingAuditWriter.AuditRecord.class);
        verify(audit, org.mockito.Mockito.atLeastOnce()).write(e.capture());
        assertThat(e.getAllValues()).anyMatch(x -> "AS_CONNECTION_RESTORED".equals(x.action()));
    }
    @Test
    void d8AnOrdinaryDisconnectDoesNotReleaseGroups() {
        connected();
        service.disconnect(account, user, "bye", false);
        verify(roleExit, never()).releaseGroups(any(), any(), any());
    }
    @Test
    void d10FlagOffOnlyClosesNewSetupAnExistingConnectionStaysViewableAndDisconnectable() {
        connected();
        build(props(false, "*"));
        assertThat(service.describe(account, user).state()).isEqualTo("CONNECTED");
        assertThat(service.describe(account, user).available()).isTrue();
        assertThat(service.verify(account, user).state()).isEqualTo("CONNECTED");
        assertCode(() -> service.createQuickCreate(account, user), "AS_ONLY_NOT_AVAILABLE");
        assertThat(service.disconnect(account, user, "bye", false).state()).isEqualTo("DISCONNECTED");
        assertCode(() -> service.describe(account, user), "AS_ONLY_NOT_AVAILABLE");
    }
    // ---- probe ----

    @Test
    void aStackStillBeingCreatedIsSettingUpNotAFailure() {
        pending();
        stubStack(stack("CREATE_IN_PROGRESS", "as-2026.12.1"));
        // The role already exists (IAM creates it first), so the assume works while the stack is still creating.
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("PENDING");
        assertThat(dto.failureCode()).isEqualTo("STACK_CREATING");
        assertThat(dto.setupStatus()).isEqualTo("SETTING_UP");
        assertThat(rows.get(5L).getConsecutiveFailures()).isZero();
        // and it connects once the stack settles
        stubStack(stack("CREATE_COMPLETE", "as-2026.12.1"));
        clock.advance(Duration.ofSeconds(20));
        assertThat(service.verify(account, user).state()).isEqualTo("CONNECTED");
    }

    @Test
    void aRoleNotYetAssumableWhileTheStackIsCreatingIsStillSettingUp() {
        pending();
        assumeDenied();
        stubStack(stack("CREATE_IN_PROGRESS", "as-2026.12.1"));
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.failureCode()).isEqualTo("STACK_CREATING");
        assertThat(dto.state()).isEqualTo("PENDING");
    }

    @Test
    void aFailedStackIsReportedAsStackFailed() {
        pending();
        assumeDenied();
        stubStack(stack("ROLLBACK_COMPLETE", "as-2026.12.1"));
        clock.advance(Duration.ofSeconds(20));
        assertThat(service.verify(account, user).failureCode()).isEqualTo("STACK_FAILED");
    }

    @Test
    void aMissingRoleOnAPendingRowIsRoleNotAssumable() {
        pending();
        assumeDenied();
        stubNoStack();
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.failureCode()).isEqualTo("ROLE_NOT_ASSUMABLE");
        assertThat(dto.state()).isEqualTo("PENDING");
    }

    @Test
    void theProbeUsesTheAssumedRoleUserArnWithNoSecondStsCall() {
        connected();
        verify(sts, never()).getCallerIdentity();
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenReturn(AssumeRoleResponse.builder().assumedRoleUser(
                AssumedRoleUser.builder().arn("arn:aws:sts::999999999999:assumed-role/Other/xamops-autospotting").build())
                .build());
        clock.advance(Duration.ofMinutes(1));
        service.verify(account, user);
        assertThat(rows.get(5L).getConsecutiveFailures()).isEqualTo(1);
        assertThat(rows.get(5L).getFailureCode()).isEqualTo("ROLE_NOT_ASSUMABLE");
    }

    @Test
    void connectingRecordsTheStackAndEvictsCachesAndChecksCoverage() {
        FeatureConnection c = connected();
        assertThat(c.getStackId()).isEqualTo(STACK_ID);
        assertThat(c.getTemplateVersion()).isEqualTo("as-2026.12.1");
        assertThat(c.getForwarderRoleId()).isEqualTo("AROAEXAMPLEEXAMPLE1");
        assertThat(c.getPermissionsVerified()).isTrue();
        assertThat(c.getExternalId()).isNotBlank();
        assertThat(c.getPendingExpiresAt()).isNull();
        verify(resolver, Mockito.atLeastOnce()).invalidate(5L);
        verify(factory).evictAccount(AWS_ID);
        verify(provider).evictAccount(AWS_ID);
        verify(coverage).checkAccount(account);
        verify(events).publishEvent(any(AsConnectionConnectedEvent.class));
    }

    @Test
    void theScopeOfTheProbeSimulationComesFromTheStackParameters() {
        connected();
        ArgumentCapture.assertScope(reader);
    }

    /** Small holder so the captor stays out of the test body. */
    static final class ArgumentCapture {
        static void assertScope(AwsPlanReader reader) {
            org.mockito.ArgumentCaptor<AwsPlanReader.SimulationScope> cap =
                    org.mockito.ArgumentCaptor.forClass(AwsPlanReader.SimulationScope.class);
            verify(reader).checkPermissions(any(), anyString(), any(), cap.capture());
            assertThat(cap.getValue().region()).isEqualTo("eu-west-1");
            assertThat(cap.getValue().groupArn()).contains(":eu-west-1:" + AWS_ID + ":autoScalingGroup:")
                    .endsWith("autoScalingGroupName/xamops-probe");
            assertThat(cap.getValue().groupTags()).containsEntry("xamops:autospotting", "enabled");
        }
    }

    @Test
    void aDeniedSimulationSetsPermissionsVerifiedFalseWithTheMissingActions() {
        pending();
        when(reader.checkPermissions(any(), anyString(), any(), any())).thenReturn(
                new PermissionCheck(List.of("autoscaling:DeleteTags"), false));
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("CONNECTED");
        assertThat(dto.permissionsVerified()).isFalse();
        assertThat(dto.failureCode()).isEqualTo("PERMISSIONS_MISSING");
        assertThat(dto.missingActions()).containsExactly("autoscaling:DeleteTags");
        assertThat(dto.recheckAvailable()).isTrue();
    }

    @Test
    void permissionsMissingIsFixedByTheNextProbe() {
        pending();
        when(reader.checkPermissions(any(), anyString(), any(), any())).thenReturn(
                new PermissionCheck(List.of("autoscaling:DeleteTags"), false));
        clock.advance(Duration.ofSeconds(20));
        service.verify(account, user);
        when(reader.checkPermissions(any(), anyString(), any(), any())).thenReturn(PermissionCheck.ok());
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.permissionsVerified()).isTrue();
        assertThat(dto.failureCode()).isNull();
        assertThat(dto.missingActions()).isEmpty();
    }

    @Test
    void anUnavailableSimulationLeavesPermissionsUnknownButConnects() {
        pending();
        when(reader.checkPermissions(any(), anyString(), any(), any())).thenReturn(PermissionCheck.notChecked());
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("CONNECTED");
        assertThat(dto.permissionsVerified()).isNull();
    }

    @Test
    void aStackThatCannotBeFoundIsConnectedButBlocked() {
        pending();
        stubNoStack();
        // no stack in this region or the probe regions: the search finds nothing
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("STACK_UNREADABLE");
        assertThat(dto.failureCode()).isEqualTo("STACK_NOT_FOUND");
        assertThat(dto.versionStatus()).isEqualTo("UNVERIFIED");
    }

    @Test
    void aRenamedStackInAnotherRegionIsFoundByTheListingSearch() {
        pending();
        // by name: not found; the listing search then returns the stack (matched by its AutoSpottingRoleArn output)
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenAnswer(inv -> {
            DescribeStacksRequest r = inv.getArgument(0);
            if (r.stackName() != null) {
                throw AwsServiceException.builder().statusCode(400).message("does not exist").build();
            }
            return DescribeStacksResponse.builder().stacks(stack("CREATE_COMPLETE", "as-2026.12.1")).build();
        });
        clock.advance(Duration.ofSeconds(20));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.state()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getStackId()).isEqualTo(STACK_ID);
    }

    @Test
    void theProbeIsThrottled() {
        pending();
        clock.advance(Duration.ofSeconds(20));
        service.verify(account, user);
        Mockito.clearInvocations(sts);
        clock.advance(Duration.ofSeconds(3));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.throttled()).isTrue();
        verify(sts, never()).assumeRole(any(AssumeRoleRequest.class));
    }

    @Test
    void anExpiredPendingLinkIsReportedAndNotProbed() {
        pending();
        clock.advance(Duration.ofHours(25));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.failureCode()).isEqualTo("LINK_EXPIRED");
        assertThat(dto.state()).isEqualTo("PENDING");
        verify(sts, never()).assumeRole(any(AssumeRoleRequest.class));
    }

    @Test
    void anStsOutageIsProbeUnavailableAndDoesNotCount() {
        connected();
        when(sts.assumeRole(any(AssumeRoleRequest.class))).thenThrow(
                AwsServiceException.builder().statusCode(503).message("down").build());
        clock.advance(Duration.ofMinutes(1));
        AsConnectionDto dto = service.verify(account, user);
        assertThat(dto.failureCode()).isEqualTo("PROBE_UNAVAILABLE");
        assertThat(dto.state()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getConsecutiveFailures()).isZero();
    }

    @Test
    void theFirstFailedCheckStartsTheGapAndASuccessBeforeRoleMissingClearsIt() {
        connected();
        assumeDenied();
        clock.advance(Duration.ofMinutes(15));
        Instant first = clock.instant();
        service.verify(account, user);
        assertThat(rows.get(5L).getState()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getCheckFailingSince()).isEqualTo(first);
        clock.advance(Duration.ofMinutes(15));
        service.verify(account, user);
        assertThat(rows.get(5L).getCheckFailingSince()).isEqualTo(first);
        assumeSucceeds();
        clock.advance(Duration.ofMinutes(15));
        service.verify(account, user);
        assertThat(rows.get(5L).getState()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getCheckFailingSince()).isNull();
    }
    @Test
    void threeFailuresMoveConnectedToRoleMissingAndASuccessRestoresIt() {
        connected();
        assumeDenied();
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        FeatureConnection c = rows.get(5L);
        assertThat(c.getState()).isEqualTo("ROLE_MISSING");
        assertThat(c.getRoleMissingSince()).isNotNull();
        assertThat(c.getExternalId()).isNotNull();
        assumeSucceeds();
        clock.advance(Duration.ofMinutes(15));
        assertThat(service.verify(account, user).state()).isEqualTo("CONNECTED");
        assertThat(rows.get(5L).getRoleMissingSince()).isNull();
    }

    // ---- rotate, disconnect, expiry ----

    @Test
    void rotateIssuesANextExternalIdAndPromotesItWhenTheRoleAcceptsIt() {
        FeatureConnection c = connected();
        String old = c.getExternalId();
        AsQuickCreateDto dto = service.rotate(account, user);
        assertThat(dto.newExternalId()).hasSize(36).isNotEqualTo(old);
        assertThat(rows.get(5L).getExternalId()).isEqualTo(old);
        clock.advance(Duration.ofMinutes(1));
        service.verify(account, user);
        assertThat(rows.get(5L).getExternalId()).isEqualTo(dto.newExternalId());
        assertThat(rows.get(5L).getNextExternalId()).isNull();
    }

    @Test
    void disconnectClearsTheExternalIdAndEvictsCaches() {
        connected();
        AsConnectionDto dto = service.disconnect(account, user, "no longer needed", false);
        FeatureConnection c = rows.get(5L);
        assertThat(c.getState()).isEqualTo("DISCONNECTED");
        assertThat(c.getExternalId()).isNull();
        assertThat(c.getDisconnectedAt()).isNotNull();
        assertThat(c.getStackId()).isEqualTo(STACK_ID);
        assertThat(dto.deleteStackUrl()).contains("filteringText=XamOps-AutoSpotting-AcmeProd");
        verify(factory, Mockito.atLeast(2)).evictAccount(AWS_ID);
    }

    @Test
    void disconnectIsRefusedWhileGroupsAreConverted() {
        connected();
        when(guard.check(5L)).thenReturn(new AccountDeletionGuard.Check(List.of(),
                List.of(new com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException.ManagedGroup(
                        java.util.UUID.randomUUID(), "eu-west-1/a", "PAUSED")), "/p"));
        assertThatThrownBy(() -> service.disconnect(account, user, null, false))
                .isInstanceOf(AsConnectionService.GroupsManagedException.class);
        assertThat(rows.get(5L).getState()).isEqualTo("CONNECTED");
    }

    @Test
    void aPendingConnectionCanAlwaysBeDisconnected() {
        pending();
        when(guard.check(5L)).thenReturn(new AccountDeletionGuard.Check(List.of(), List.of(), "/p"));
        assertThat(service.disconnect(account, user, null, false).state()).isEqualTo("DISCONNECTED");
    }

    @Test
    void roleMissingMayDisconnectWithConfirmationOrAfterThirtyDaysDespiteConvertedGroups() {
        connected();
        assumeDenied();
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        when(guard.check(5L)).thenReturn(new AccountDeletionGuard.Check(
                List.of(new com.xammer.cloud.service.autospotting.core.AccountHasManagedGroupsException.ManagedGroup(
                        java.util.UUID.randomUUID(), "eu-west-1/a", "ACTIVE")), List.of(), "/p"));
        assertThatThrownBy(() -> service.disconnect(account, user, null, false))
                .isInstanceOf(AsConnectionService.GroupsManagedException.class);
        assertThat(service.disconnect(account, user, null, true).state()).isEqualTo("DISCONNECTED");
    }

    @Test
    void theHealthPassExpiresUnusedLinksAndClearsTheirExternalId() {
        pending();
        clock.advance(Duration.ofHours(25));
        service.runHealthPass(ids -> List.of(account), 50);
        FeatureConnection c = rows.get(5L);
        assertThat(c.getState()).isEqualTo("DISCONNECTED");
        assertThat(c.getExternalId()).isNull();
        assertThat(c.getFailureCode()).isEqualTo("LINK_EXPIRED");
    }

    @Test
    void theHealthPassExpiresARoleMissingExternalIdAfterThirtyDays() {
        connected();
        assumeDenied();
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofMinutes(15));
            service.verify(account, user);
        }
        clock.advance(Duration.ofDays(31));
        service.runHealthPass(ids -> List.of(account), 50);
        assertThat(rows.get(5L).getState()).isEqualTo("DISCONNECTED");
        assertThat(rows.get(5L).getExternalId()).isNull();
    }

    @Test
    void theHealthPassProbesConnectedRowsAndIsBounded() {
        connected();
        clock.advance(Duration.ofHours(6));
        assertThat(service.runHealthPass(ids -> List.of(account), 50)).isEqualTo(1);
        assertThat(service.runHealthPass(ids -> List.of(account), 0)).isZero();
    }

    // ---- reads for other packages ----

    @Test
    void accessReflectsTheConnection() {
        assertThat(service.accessFor(5L)).isEqualTo(AutoSpottingAccess.READ_ONLY);
        connected();
        assertThat(service.accessFor(5L)).isEqualTo(AutoSpottingAccess.AUTOSPOTTING_ONLY);
        rows.get(5L).setPermissionsVerified(false);
        assertThat(service.accessByAccountIds(List.of(5L)).get(5L)).isEqualTo(AutoSpottingAccess.READ_ONLY);
    }

    @Test
    void deletionRuleFollowsTheState() {
        assertThat(service.deletionRule(5L)).isEqualTo(AsConnectionService.DeletionRule.STANDARD);
        connected();
        assertThat(service.deletionRule(5L)).isEqualTo(AsConnectionService.DeletionRule.NO_CONVERTED_GROUPS);
        rows.get(5L).setState("ROLE_MISSING");
        rows.get(5L).setRoleMissingSince(clock.now);
        assertThat(service.deletionRule(5L)).isEqualTo(AsConnectionService.DeletionRule.NO_CONVERTED_GROUPS);
        clock.advance(Duration.ofDays(31));
        assertThat(service.deletionRule(5L)).isEqualTo(AsConnectionService.DeletionRule.ROLE_GONE);
        rows.get(5L).setState("DISCONNECTED");
        assertThat(service.deletionRule(5L)).isEqualTo(AsConnectionService.DeletionRule.STANDARD);
    }

    @Test
    void onAccountDeletedRemovesTheRowAndEvictsCaches() {
        service.onAccountDeleted(5L, AWS_ID);
        verify(repo).deleteByCloudAccountId(5L);
        verify(resolver).invalidate(5L);
        verify(factory).evictAccount(AWS_ID);
        verify(provider).evictAccount(AWS_ID);
    }

    @Test
    void describeNeverCarriesTheExternalId() {
        pending();
        AsConnectionDto dto = service.describe(account, user);
        assertThat(dto.toString()).doesNotContain(rows.get(5L).getExternalId());
        assertThat(dto.state()).isEqualTo("PENDING");
        assertThat(dto.available()).isTrue();
    }

    @Test
    void describeOfAnAccountWithNoConnectionHasNoState() {
        AsConnectionDto dto = service.describe(account, user);
        assertThat(dto.state()).isNull();
        assertThat(dto.access()).isEqualTo("READ_ONLY");
    }

    @Test
    void thePrincipalIsDerivedFromTheAssumedRoleCallerArn() {
        assertThat(AsConnectionService.derivePrincipal("arn:aws:sts::999999999999:assumed-role/xamops-backend/i-0abc"))
                .isEqualTo("arn:aws:iam::999999999999:role/xamops-backend");
        assertThat(AsConnectionService.derivePrincipal("arn:aws:iam::999999999999:user/dev")).isNull();
        assertThat(AsConnectionService.derivePrincipal(null)).isNull();
    }

    @Test
    void connectionManagementIsAuthorizedForEveryAction() {
        service.createQuickCreate(account, user);
        verify(authorization).authorizeConnectionManagement(user, account, ConnectionAction.ENABLE, null);
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AutoSpottingApiException.class,
                e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @SuppressWarnings("unused")
    private List<String> unused() {
        return new ArrayList<>();
    }
}

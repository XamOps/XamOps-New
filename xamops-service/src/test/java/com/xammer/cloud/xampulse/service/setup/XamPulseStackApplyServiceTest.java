package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.dto.XpStackApplyResult;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.Change;
import software.amazon.awssdk.services.cloudformation.model.ChangeSetNotFoundException;
import software.amazon.awssdk.services.cloudformation.model.ChangeSetStatus;
import software.amazon.awssdk.services.cloudformation.model.CloudFormationException;
import software.amazon.awssdk.services.cloudformation.model.CreateChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DeleteChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeChangeSetResponse;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.ExecuteChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.ExecutionStatus;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.ResourceChange;
import software.amazon.awssdk.services.cloudformation.model.Stack;
import software.amazon.awssdk.services.cloudformation.model.StackStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** One-click target updates: what XamOps sends to AWS, and when it refuses and sends the customer to the console. */
class XamPulseStackApplyServiceTest {

    private static final String STACK_ID = "arn:aws:cloudformation:ap-south-1:605134457560:stack/XamOpsXamPulse-uat-605134457560/abc";
    private static final String REDIS = "i-09e0d0e2039cce0cd";
    private static final String NEW = "i-056a54676c53bbd0f";

    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private final AuditService audit = mock(AuditService.class);
    private final CloudFormationClient cfn = mock(CloudFormationClient.class);
    private XamPulseStackApplyService service;
    private CloudAccount account;
    private XpAccountRegion row;

    @BeforeEach
    void setUp() {
        XamPulseProperties props = new XamPulseProperties();
        props.getSetup().setUat(true);
        props.getSetup().setTemplateBaseUrl("https://templates.example.com");
        XamPulseTemplateService templates = new XamPulseTemplateService(props);
        service = new XamPulseStackApplyService(configs, regions, aws, templates, audit,
                Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC), millis -> { }, 0);

        account = new CloudAccount();
        account.setId(7L);
        account.setAwsAccountId("605134457560");
        account.setRoleArn("arn:aws:iam::605134457560:role/XamOpsReadOnlyRole");
        XpAccountConfig cfg = new XpAccountConfig();
        cfg.setCloudAccountId(7L);
        cfg.setHomeRegion("ap-south-1");
        cfg.setStackName("XamOpsXamPulse-uat-605134457560");
        when(configs.findByCloudAccountId(7L)).thenReturn(Optional.of(cfg));

        row = new XpAccountRegion();
        row.setCloudAccountId(7L);
        row.setRegion("ap-south-1");
        row.setKind("GLOBAL");
        row.setStackName("XamOpsXamPulse-uat-605134457560");
        row.setStackId(STACK_ID);
        row.setState("OK");
        row.setTargetMode("TAG");
        row.setObserveTagKey("xamops:observe");
        row.setObserveTagValue("true");
        row.setTargetInstanceIdsJson("[\"" + REDIS + "\",\"" + NEW + "\"]");
        when(regions.findByCloudAccountIdAndRegion(7L, "ap-south-1")).thenReturn(Optional.of(row));
        when(aws.getCloudFormationClient(account, "ap-south-1")).thenReturn(cfn);

        Map<String, String> deployed = new LinkedHashMap<>();
        deployed.put("XamOpsAccountId", "111111111111");
        deployed.put("PulseExternalId", "****");
        deployed.put("BucketName", "xamops-xampulse-605134457560");
        deployed.put("TargetMode", "Tag");
        deployed.put("ObserveTagKey", "xamops:observe");
        deployed.put("ObserveTagValue", "true");
        deployed.put("InstanceIds", REDIS);
        deployed.put("XamOpsConnectionRoleName", "XamOpsReadOnlyRole");
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder().stacks(Stack.builder()
                .stackId(STACK_ID).stackName("XamOpsXamPulse-uat-605134457560").stackStatus(StackStatus.UPDATE_COMPLETE)
                .parameters(deployed.entrySet().stream().map(e -> Parameter.builder().parameterKey(e.getKey()).parameterValue(e.getValue()).build()).toList())
                .build()).build());
    }

    private void changeSet(ChangeSetStatus status, String reason, ResourceChange... changes) {
        when(cfn.describeChangeSet(any(DescribeChangeSetRequest.class))).thenReturn(DescribeChangeSetResponse.builder()
                .status(status).statusReason(reason)
                .changes(java.util.Arrays.stream(changes).map(rc -> Change.builder().resourceChange(rc).build()).toList()).build());
    }

    private static ResourceChange rc(String action, String logicalId, String type) {
        return ResourceChange.builder().action(action).logicalResourceId(logicalId).resourceType(type).build();
    }

    private static CloudFormationException awsError(int status, String code, String message) {
        return (CloudFormationException) CloudFormationException.builder().statusCode(status).message(message)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage(message).build()).build();
    }

    @Test
    void anInstallJobOnlyChangeIsAppliedWithTheConnectionRolesOwnPermissionsAndOnlyTheTargetParameters() {
        changeSet(ChangeSetStatus.CREATE_COMPLETE, null, rc("Modify", "AssociationIds1", "AWS::SSM::Association"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", null, null, "10.0.0.1");

        assertEquals(XpStackApplyResult.APPLYING, result.status());
        assertEquals(List.of(new XpStackApplyResult.Change("AssociationIds1", "Modify", "the install job for instances added by ID (list 1)")),
                result.changes());
        ArgumentCaptor<CreateChangeSetRequest> created = ArgumentCaptor.forClass(CreateChangeSetRequest.class);
        verify(cfn).createChangeSet(created.capture());
        CreateChangeSetRequest req = created.getValue();
        assertNull(req.roleARN(), "never a service role: the change runs with exactly the TargetUpdateManagedPolicy permissions");
        assertTrue(req.changeSetName().startsWith("xamops-xampulse-"), "TargetUpdateManagedPolicy only covers change sets with this prefix");
        assertEquals("https://templates.example.com/xamops-xampulse-uat.yml", req.templateURL());
        assertEquals(STACK_ID, req.stackName());
        Map<String, Parameter> byKey = new LinkedHashMap<>();
        req.parameters().forEach(p -> byKey.put(p.parameterKey(), p));
        assertEquals("Tag", byKey.get("TargetMode").parameterValue());
        assertEquals("xamops:observe", byKey.get("ObserveTagKey").parameterValue());
        assertEquals(REDIS + "," + NEW, byKey.get("InstanceIds").parameterValue(), "existing ids first, the new one last");
        assertEquals("", byKey.get("InstanceIds2").parameterValue(), "unused id lists are cleared");
        assertTrue(byKey.get("PulseExternalId").usePreviousValue(), "the ExternalId is never rewritten");
        assertTrue(byKey.get("XamOpsConnectionRoleName").usePreviousValue(), "the grant itself is only ever changed by a person in AWS");
        assertTrue(byKey.get("BucketName").usePreviousValue(), "storage settings keep the stack's values");
        verify(cfn).executeChangeSet(eq(ExecuteChangeSetRequest.builder().stackName(STACK_ID).changeSetName(req.changeSetName()).build()));
        verify(cfn, never()).deleteChangeSet(any(DeleteChangeSetRequest.class));
        verify(audit).record(null, 7L, "setup.stack-apply", "region=ap-south-1 changes=1", "10.0.0.1");
    }

    @Test
    void aChangeToTheInstallDocumentOrAPermissionIsNeverAppliedFromXamOps() {
        changeSet(ChangeSetStatus.CREATE_COMPLETE, null,
                rc("Modify", "AssociationIds1", "AWS::SSM::Association"),
                rc("Modify", "LinuxInstallDocument", "AWS::SSM::Document"),
                rc("Add", "TargetUpdateManagedPolicy", "AWS::IAM::ManagedPolicy"),
                rc("Remove", "TargetUpdatePolicy", "AWS::IAM::Policy"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", null, null, "ip");

        assertEquals(XpStackApplyResult.APPROVE_IN_AWS, result.status());
        assertTrue(result.reason().contains("the install document (LinuxInstallDocument)"), result.reason());
        assertTrue(result.reason().contains("XamOps' own permission (TargetUpdateManagedPolicy)"), result.reason());
        assertTrue(result.reason().contains("XamOps' own permission (TargetUpdatePolicy)"),
                "the first update to a newer template removes the old inline grant: " + result.reason());
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
        verify(cfn).deleteChangeSet(any(DeleteChangeSetRequest.class));
        assertEquals("UPDATE", result.stackLink().action());
        assertEquals("XamOpsReadOnlyRole", result.stackLink().parameters().get("XamOpsConnectionRoleName"),
                "approving the console update also grants one-click for later changes");
        assertEquals(REDIS + "," + NEW, result.stackLink().parameters().get("InstanceIds"));
        assertFalse(result.stackLink().parameters().containsKey("ObserveTagKey") && result.stackLink().parameters().get("ObserveTagKey").isEmpty());
        assertEquals("https://templates.example.com/xamops-xampulse-uat.yml", result.stackLink().templateUrl());
    }

    @Test
    void withoutTheGrantAwsRefusesAndTheCustomerApprovesOnceInTheConsole() {
        when(cfn.createChangeSet(any(CreateChangeSetRequest.class)))
                .thenThrow(awsError(403, "AccessDenied", "User: arn:aws:sts::605134457560:assumed-role/XamOpsReadOnlyRole/x is not authorized to perform: cloudformation:CreateChangeSet"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", null, null, "ip");

        assertEquals(XpStackApplyResult.APPROVE_IN_AWS, result.status());
        assertTrue(result.reason().contains("Approve this update in AWS once"), result.reason());
        assertTrue(result.reason().contains("XamOpsConnectionRoleName set to XamOpsReadOnlyRole"), result.reason());
        assertEquals("XamOpsReadOnlyRole", result.stackLink().parameters().get("XamOpsConnectionRoleName"));
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
    }

    @Test
    void aStackThatAlreadyRunsTheTargetIsLeftAlone() {
        changeSet(ChangeSetStatus.FAILED, "The submitted information didn't contain changes. Submit different information to create a change set.");

        XpStackApplyResult result = service.apply(account, "ap-south-1", null, null, "ip");

        assertEquals(XpStackApplyResult.ALREADY_APPLIED, result.status());
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
        verify(cfn).deleteChangeSet(any(DeleteChangeSetRequest.class));
    }

    @Test
    void aRefusedRunIsCleanedUpAndSentToTheConsole() {
        changeSet(ChangeSetStatus.CREATE_COMPLETE, null, rc("Add", "AssociationIds1", "AWS::SSM::Association"));
        when(cfn.executeChangeSet(any(ExecuteChangeSetRequest.class)))
                .thenThrow(awsError(403, "AccessDenied", "not authorized to perform: cloudformation:ExecuteChangeSet"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", null, null, "ip");

        assertEquals(XpStackApplyResult.APPROVE_IN_AWS, result.status());
        verify(cfn).deleteChangeSet(any(DeleteChangeSetRequest.class));
    }

    @Test
    void aBusyOrMissingStackIsAClearConflictAndNothingIsSentToAws() {
        row.setState("DEPLOYING");
        XamPulseException busy = assertThrows(XamPulseException.class, () -> service.apply(account, "ap-south-1", null, null, "ip"));
        assertTrue(busy.getMessage().contains("still updating"), busy.getMessage());
        row.setState("NONE");
        XamPulseException none = assertThrows(XamPulseException.class, () -> service.apply(account, "ap-south-1", null, null, "ip"));
        assertTrue(none.getMessage().contains("Create it in AWS"), none.getMessage());
        verify(cfn, never()).createChangeSet(any(CreateChangeSetRequest.class));
    }

    @Test
    void aRegionalStackHasNoGrantParameterAndPointsAtTheHomeStackForOneClick() {
        XpAccountRegion regional = new XpAccountRegion();
        regional.setCloudAccountId(7L);
        regional.setRegion("us-east-1");
        regional.setKind("REGIONAL");
        regional.setStackName("XamOpsXamPulseRegion-uat-605134457560-us-east-1");
        regional.setStackId("arn:aws:cloudformation:us-east-1:605134457560:stack/XamOpsXamPulseRegion-uat-605134457560-us-east-1/def");
        regional.setState("OK");
        regional.setTargetMode("INSTANCES");
        regional.setTargetInstanceIdsJson("[\"i-0aaaaaaaaaaaaaaaa\"]");
        when(regions.findByCloudAccountIdAndRegion(7L, "us-east-1")).thenReturn(Optional.of(regional));
        when(aws.getCloudFormationClient(account, "us-east-1")).thenReturn(cfn);
        when(cfn.createChangeSet(any(CreateChangeSetRequest.class))).thenThrow(awsError(403, "AccessDenied", "denied"));

        XpStackApplyResult result = service.apply(account, "us-east-1", null, null, "ip");

        assertEquals(XpStackApplyResult.APPROVE_IN_AWS, result.status());
        assertFalse(result.stackLink().parameters().containsKey("XamOpsConnectionRoleName"));
        assertTrue(result.reason().contains("home region's XamPulse stack"), result.reason());
        assertEquals("https://templates.example.com/xamops-xampulse-region-uat.yml", result.stackLink().templateUrl());
    }

    @Test
    void desiredTargetNeverAsksForAnEmptyTagKeyOutsideATagRule() {
        row.setTargetMode("INSTANCES");
        row.setObserveTagKey(null);
        Map<String, String> desired = XamPulseStackApplyService.desiredTarget(row);
        assertEquals("InstanceIds", desired.get("TargetMode"));
        assertFalse(desired.containsKey("ObserveTagKey"), "the template's pattern rejects an empty tag key");
        assertEquals(REDIS + "," + NEW, desired.get("InstanceIds"));
        assertEquals("", desired.get("InstanceIds10"));
    }

    @Test
    void connectionRoleNameIsTheLastPathSegmentOfTheRoleArn() {
        CloudAccount a = new CloudAccount();
        a.setRoleArn("arn:aws:iam::605134457560:role/service/XamOps-Role_1");
        assertEquals("XamOps-Role_1", XamPulseStackApplyService.connectionRoleName(a));
        a.setRoleArn(null);
        assertEquals("", XamPulseStackApplyService.connectionRoleName(a));
        a.setRoleArn("arn:aws:iam::605134457560:user/someone");
        assertEquals("", XamPulseStackApplyService.connectionRoleName(a));
    }

    @Test
    void theGlobalTemplatesDeclareTheGrantWithAnEmptyDefault() {
        XamPulseProperties props = new XamPulseProperties();
        for (boolean uat : new boolean[]{true, false}) {
            props.getSetup().setUat(uat);
            Map<String, Boolean> declared = XamPulseStackApplyService.declaredParameters(new XamPulseTemplateService(props).template(false).content());
            assertEquals(Boolean.TRUE, declared.get("XamOpsConnectionRoleName"), "uat=" + uat);
            assertNull(XamPulseStackApplyService.declaredParameters(new XamPulseTemplateService(props).template(true).content())
                    .get("XamOpsConnectionRoleName"), "regional stacks hold no IAM");
        }
    }

    // ---- preparing takes longer than one browser request: the caller asks again with the change set's name ----

    private static final String EARLIER = "xamops-xampulse-1796810000000";

    private void earlierChangeSet(ExecutionStatus execution, String instanceIds, ResourceChange... changes) {
        when(cfn.describeChangeSet(any(DescribeChangeSetRequest.class))).thenReturn(DescribeChangeSetResponse.builder()
                .status(ChangeSetStatus.CREATE_COMPLETE).executionStatus(execution)
                .parameters(Parameter.builder().parameterKey("TargetMode").parameterValue("Tag").build(),
                        Parameter.builder().parameterKey("InstanceIds").parameterValue(instanceIds).build(),
                        Parameter.builder().parameterKey("PulseExternalId").usePreviousValue(true).build())
                .changes(java.util.Arrays.stream(changes).map(rc -> Change.builder().resourceChange(rc).build()).toList()).build());
    }

    @Test
    void whenAwsIsStillPreparingTheCallerGetsTheChangeSetToAskAgainWithAndNothingRuns() {
        changeSet(ChangeSetStatus.CREATE_IN_PROGRESS, null);

        XpStackApplyResult result = service.apply(account, "ap-south-1", null, null, "ip");

        assertEquals(XpStackApplyResult.PREPARING, result.status());
        assertEquals("xamops-xampulse-" + Instant.parse("2026-12-09T10:00:00Z").toEpochMilli(), result.changeSet());
        verify(cfn, times(XamPulseStackApplyService.WAIT_POLLS + 1)).describeChangeSet(any(DescribeChangeSetRequest.class));
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
        verify(cfn, never()).deleteChangeSet(any(DeleteChangeSetRequest.class));
    }

    @Test
    void askingAgainRunsThatChangeSetOnceAwsHasPreparedIt() {
        earlierChangeSet(ExecutionStatus.AVAILABLE, REDIS + "," + NEW, rc("Modify", "AssociationIds1", "AWS::SSM::Association"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", EARLIER, null, "ip");

        assertEquals(XpStackApplyResult.APPLYING, result.status());
        assertEquals(1, result.changes().size());
        verify(cfn, never()).createChangeSet(any(CreateChangeSetRequest.class));
        verify(cfn).executeChangeSet(eq(ExecuteChangeSetRequest.builder().stackName(STACK_ID).changeSetName(EARLIER).build()));
        verify(audit).record(null, 7L, "setup.stack-apply", "region=ap-south-1 changes=1", "ip");
    }

    @Test
    void aChangeSetPreparedForAnOlderTargetIsRemovedAndTheCurrentTargetPreparedInstead() {
        earlierChangeSet(ExecutionStatus.AVAILABLE, REDIS, rc("Modify", "AssociationIds1", "AWS::SSM::Association"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", EARLIER, null, "ip");

        assertEquals(XpStackApplyResult.PREPARING, result.status());
        assertNotEquals(EARLIER, result.changeSet());
        verify(cfn).deleteChangeSet(eq(DeleteChangeSetRequest.builder().stackName(STACK_ID).changeSetName(EARLIER).build()));
        ArgumentCaptor<CreateChangeSetRequest> created = ArgumentCaptor.forClass(CreateChangeSetRequest.class);
        verify(cfn).createChangeSet(created.capture());
        assertEquals(result.changeSet(), created.getValue().changeSetName());
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
    }

    @Test
    void anAnswerLostAfterAwsStartedTheChangeIsReportedAndNeverRunTwice() {
        row.setState("DEPLOYING");
        earlierChangeSet(ExecutionStatus.EXECUTE_IN_PROGRESS, REDIS + "," + NEW, rc("Modify", "AssociationIds1", "AWS::SSM::Association"));

        XpStackApplyResult result = service.apply(account, "ap-south-1", EARLIER, null, "ip");

        assertEquals(XpStackApplyResult.APPLYING, result.status());
        assertEquals("the install job for instances added by ID (list 1)", result.changes().get(0).what());
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
        verify(cfn, never()).createChangeSet(any(CreateChangeSetRequest.class));
        verifyNoInteractions(audit);
    }

    @Test
    void aChangeSetAwsNoLongerHasIsPreparedAgain() {
        when(cfn.describeChangeSet(any(DescribeChangeSetRequest.class)))
                .thenThrow(ChangeSetNotFoundException.builder().message("ChangeSet [" + EARLIER + "] does not exist").build());

        XpStackApplyResult result = service.apply(account, "ap-south-1", EARLIER, null, "ip");

        assertEquals(XpStackApplyResult.PREPARING, result.status());
        assertNotEquals(EARLIER, result.changeSet());
        verify(cfn).createChangeSet(any(CreateChangeSetRequest.class));
        verify(cfn, never()).deleteChangeSet(any(DeleteChangeSetRequest.class));
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
    }

    @Test
    void onlyXamOpsOwnChangeSetsCanBeContinued() {
        assertThrows(XamPulseException.class, () -> service.apply(account, "ap-south-1", "someone-elses-change", null, "ip"));
        assertThrows(XamPulseException.class, () -> service.apply(account, "ap-south-1", "xamops-xampulse-1;x", null, "ip"));
        verifyNoInteractions(cfn);
    }
}

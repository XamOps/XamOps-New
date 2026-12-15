package com.xammer.cloud.service.stack;

import com.xammer.cloud.domain.AwsBillingSource;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.cloudformation.CloudFormationClient;
import software.amazon.awssdk.services.cloudformation.model.Change;
import software.amazon.awssdk.services.cloudformation.model.CreateChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.CreateChangeSetResponse;
import software.amazon.awssdk.services.cloudformation.model.DescribeChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeChangeSetResponse;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksRequest;
import software.amazon.awssdk.services.cloudformation.model.DescribeStacksResponse;
import software.amazon.awssdk.services.cloudformation.model.ExecuteChangeSetRequest;
import software.amazon.awssdk.services.cloudformation.model.Parameter;
import software.amazon.awssdk.services.cloudformation.model.Stack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the applyAll orchestration: whether the connection change set is executed is decided
 * by the change set id, while the CUR half always runs through {@link CurStackService} (which
 * is mocked here, since its own behaviour is covered by {@link CurStackServiceTest}).
 */
class StackUpdateServiceTest {

    private final AwsClientProvider awsClientProvider = mock(AwsClientProvider.class);
    private final StackDiagnosisService diagnosisService = mock(StackDiagnosisService.class);
    private final CurStackService curStackService = mock(CurStackService.class);
    private final CloudFormationClient cfn = mock(CloudFormationClient.class);

    private StackUpdateService service;

    @BeforeEach
    void setUp() {
        service = new StackUpdateService(awsClientProvider, diagnosisService, curStackService,
                "", "https://s3.example/ro.yml", "https://s3.example/rw.yml", "ap-south-1");
        when(awsClientProvider.getCloudFormationClient(any(CloudAccount.class), any())).thenReturn(cfn);
    }

    private CloudAccount account() {
        CloudAccount account = new CloudAccount("Acme Prod", "ext-1", "read-only", mock(Client.class));
        account.setAwsAccountId("111122223333");
        return account;
    }

    @Test
    void applyAll_executesConnectionChangeSet_whenChangeSetIdPresent() {
        CurStackService.CurApplyResult curResult = new CurStackService.CurApplyResult(
                CurStackService.CurStatus.CREATE_IN_PROGRESS, "XamOps-CUR-AcmeProd", "Creating.");
        when(curStackService.applyAsync(any(CloudAccount.class), anyBoolean())).thenReturn(curResult);

        StackUpdateService.ApplyResult result = service.applyAll(account(), "cs-123");

        assertThat(result.connectionStarted()).isTrue();
        assertThat(result.cur()).isEqualTo(curResult);
        verify(cfn).executeChangeSet(any(ExecuteChangeSetRequest.class));
        verify(curStackService).applyAsync(any(CloudAccount.class), org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void applyAll_skipsConnectionChangeSet_whenChangeSetIdNull() {
        CurStackService.CurApplyResult curResult = new CurStackService.CurApplyResult(
                CurStackService.CurStatus.UPDATE_IN_PROGRESS, "XamOps-CUR-AcmeProd", "Updating.");
        when(curStackService.applyAsync(any(CloudAccount.class), anyBoolean())).thenReturn(curResult);

        StackUpdateService.ApplyResult result = service.applyAll(account(), null);

        assertThat(result.connectionStarted()).isFalse();
        assertThat(result.cur()).isEqualTo(curResult);
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
        verify(curStackService).applyAsync(any(CloudAccount.class), org.mockito.ArgumentMatchers.eq(false));
    }

    @Test
    void applyAll_skipsConnectionChangeSet_whenChangeSetIdBlank() {
        when(curStackService.applyAsync(any(CloudAccount.class), anyBoolean()))
                .thenReturn(new CurStackService.CurApplyResult(
                        CurStackService.CurStatus.SKIPPED, "XamOps-CUR-AcmeProd", "Skipped."));

        StackUpdateService.ApplyResult result = service.applyAll(account(), "   ");

        assertThat(result.connectionStarted()).isFalse();
        verify(cfn, never()).executeChangeSet(any(ExecuteChangeSetRequest.class));
    }

    // ---------------- CurS3Bucket: the rule ----------------

    private static final Map<String, Boolean> DECLARES_CUR = Map.of("ExternalId", false, "CurS3Bucket", true);
    private static final StackUpdateService.CurChange CUR_UPDATE =
            new StackUpdateService.CurChange("Update", "XamOps-CUR-AcmeProd", "us-east-1", "PRESENT");
    private static final StackUpdateService.CurChange CUR_CREATE =
            new StackUpdateService.CurChange("Create", "XamOps-CUR-AcmeProd", "us-east-1", "ABSENT");

    private static Map<String, String> existing(String curS3Bucket) {
        Map<String, String> values = new HashMap<>();
        values.put("ExternalId", "ext-1");
        if (curS3Bucket != null) {
            values.put("CurS3Bucket", curS3Bucket);
        }
        return values;
    }

    /**
     * Every stored value × every billing source, with a CUR stack in the Apply. Only a blank (or
     * absent, or whitespace) value on an account that would own its report is filled in.
     */
    @ParameterizedTest(name = "[{index}] CurS3Bucket=''{0}'' source={1} -> {2}")
    @CsvSource(value = {
            // blank / absent / whitespace — filled for every source that reads its own report
            "'',            ,                   AUTO",
            "'',            COST_EXPLORER_ONLY, AUTO",
            "'',            OWN_CUR,            AUTO",
            "'   ',         COST_EXPLORER_ONLY, AUTO",
            "<absent>,      COST_EXPLORER_ONLY, AUTO",
            "<absent>,      OWN_CUR,            AUTO",
            // blank, but the account does not read its own report — left alone
            "'',            XAMMER_MPA_CUR,     <none>",
            "'',            EXISTING_CUR,       <none>",
            "<absent>,      XAMMER_MPA_CUR,     <none>",
            // a value somebody chose — never rewritten, whatever the source
            "AUTO,          COST_EXPLORER_ONLY, <none>",
            "AUTO,          OWN_CUR,            <none>",
            "customer-cur,  COST_EXPLORER_ONLY, <none>",
            "customer-cur,  EXISTING_CUR,       <none>",
            "auto,          OWN_CUR,            <none>",
    })
    void curBucketOverride_fillsOnlyABlankOnAnAccountThatOwnsItsReport(String stored, AwsBillingSource source,
                                                                       String expected) {
        String value = "<absent>".equals(stored) ? null : (stored == null ? "" : stored);
        Map<String, String> values = "<absent>".equals(stored) ? existing(null) : existing(value);
        AwsBillingSource resolved = source == null ? AwsBillingSource.COST_EXPLORER_ONLY : source;

        String result = StackUpdateService.curBucketOverride(DECLARES_CUR, values, CUR_UPDATE, resolved);

        assertThat(result).isEqualTo("<none>".equals(expected) ? null : expected);
    }

    @Test
    void curBucketOverride_fillsBlank_whenTheCurStackIsBeingCreated() {
        assertThat(StackUpdateService.curBucketOverride(DECLARES_CUR, existing(""), CUR_CREATE,
                AwsBillingSource.COST_EXPLORER_ONLY)).isEqualTo("AUTO");
    }

    @Test
    void curBucketOverride_leavesBlank_whenThereIsNoCurHalf() {
        // No CUR template in this environment: no report will exist, so nothing to grant read on.
        assertThat(StackUpdateService.curBucketOverride(DECLARES_CUR, existing(""), null,
                AwsBillingSource.OWN_CUR)).isNull();
    }

    @Test
    void curBucketOverride_passesNothing_whenTheTemplateDoesNotDeclareIt() {
        // Passing a parameter the template does not declare fails the whole change set.
        assertThat(StackUpdateService.curBucketOverride(Map.of("ExternalId", false), existing(""),
                CUR_UPDATE, AwsBillingSource.OWN_CUR)).isNull();
    }

    // ---------------- CurS3Bucket: through preview ----------------

    private static final String STACK_ID =
            "arn:aws:cloudformation:ap-south-1:111122223333:stack/XamOps-Connection-AcmeProd/abc";

    private static final String TEMPLATE = String.join("\n",
            "Parameters:",
            "  ExternalId:",
            "    Type: String",
            "  CurS3Bucket:",
            "    Type: String",
            "    Default: ''",
            "Conditions:",
            "  HasCurBucket: !Not [!Equals [!Ref CurS3Bucket, '']]",
            "Resources: {}");

    private StackUpdateService previewReady(String storedCurS3Bucket, CurStackService.State curState) {
        StackUpdateService spied = spy(service);
        doReturn(TEMPLATE).when(spied).fetchTemplate(anyString());
        when(diagnosisService.diagnose(any(CloudAccount.class))).thenReturn(new StackDiagnosisService.Diagnosis(
                StackDiagnosisService.Verdict.HEALTHY, STACK_ID, "XamOps-Connection-AcmeProd", "ap-south-1",
                "UPDATE_COMPLETE", true, "ok", null));

        List<Parameter> params = new java.util.ArrayList<>();
        params.add(Parameter.builder().parameterKey("ExternalId").parameterValue("ext-1").build());
        if (storedCurS3Bucket != null) {
            params.add(Parameter.builder().parameterKey("CurS3Bucket").parameterValue(storedCurS3Bucket).build());
        }
        when(cfn.describeStacks(any(DescribeStacksRequest.class))).thenReturn(DescribeStacksResponse.builder()
                .stacks(Stack.builder().stackName("XamOps-Connection-AcmeProd").stackId(STACK_ID)
                        .parameters(params).build())
                .build());
        when(curStackService.detect(any(CloudAccount.class)))
                .thenReturn(new CurStackService.DetectResult(curState, "XamOps-CUR-AcmeProd"));
        when(cfn.createChangeSet(any(CreateChangeSetRequest.class)))
                .thenReturn(CreateChangeSetResponse.builder().id("cs-arn").build());
        when(cfn.describeChangeSet(any(DescribeChangeSetRequest.class))).thenReturn(DescribeChangeSetResponse.builder()
                .changeSetId("cs-arn").status("CREATE_COMPLETE")
                .changes(Change.builder().resourceChange(software.amazon.awssdk.services.cloudformation.model
                        .ResourceChange.builder().logicalResourceId("XamOpsReadOnlyRole")
                        .resourceType("AWS::IAM::Role").action("Modify").replacement("False").build()).build())
                .build());
        return spied;
    }

    private Map<String, Parameter> sentParameters() {
        ArgumentCaptor<CreateChangeSetRequest> captor = ArgumentCaptor.forClass(CreateChangeSetRequest.class);
        verify(cfn).createChangeSet(captor.capture());
        Map<String, Parameter> byKey = new HashMap<>();
        captor.getValue().parameters().forEach(p -> byKey.put(p.parameterKey(), p));
        return byKey;
    }

    @Test
    void preview_setsCurS3BucketAuto_andShowsIt_whenTheStackHasItBlank() {
        // The DTPL / KENSTAR / DigiLion case: CUR stack present, CurS3Bucket blank, CE-only account.
        StackUpdateService spied = previewReady("", CurStackService.State.PRESENT);

        StackUpdateService.Preview preview = spied.preview(account());

        Map<String, Parameter> sent = sentParameters();
        assertThat(sent.get("CurS3Bucket").parameterValue()).isEqualTo("AUTO");
        assertThat(sent.get("CurS3Bucket").usePreviousValue()).isNull();
        // ExternalId is still carried over untouched — rewriting it would disconnect the account.
        assertThat(sent.get("ExternalId").usePreviousValue()).isTrue();
        assertThat(preview.parameterChanges())
                .containsExactly(new StackUpdateService.ParameterChange("CurS3Bucket", "", "AUTO"));
        assertThat(preview.curChange()).isNotNull();
    }

    @Test
    void preview_keepsCurS3Bucket_whenItIsAlreadyAuto() {
        StackUpdateService spied = previewReady("AUTO", CurStackService.State.PRESENT);

        StackUpdateService.Preview preview = spied.preview(account());

        assertThat(sentParameters().get("CurS3Bucket").usePreviousValue()).isTrue();
        assertThat(preview.parameterChanges()).isEmpty();
    }

    @Test
    void preview_addsCurS3Bucket_whenTheStackPredatesTheParameter() {
        // An older stack whose template had no CurS3Bucket: it is new in the template, and blank by default.
        StackUpdateService spied = previewReady(null, CurStackService.State.ABSENT);

        StackUpdateService.Preview preview = spied.preview(account());

        assertThat(sentParameters().get("CurS3Bucket").parameterValue()).isEqualTo("AUTO");
        assertThat(preview.parameterChanges())
                .containsExactly(new StackUpdateService.ParameterChange("CurS3Bucket", null, "AUTO"));
    }

    @Test
    void preview_leavesCurS3Bucket_forAnAccountUnderAXamOpsPayer() {
        StackUpdateService spied = previewReady("", CurStackService.State.PRESENT);
        CloudAccount account = account();
        account.setAwsBillingSource(AwsBillingSource.XAMMER_MPA_CUR);

        StackUpdateService.Preview preview = spied.preview(account);

        assertThat(sentParameters().get("CurS3Bucket").usePreviousValue()).isTrue();
        assertThat(preview.parameterChanges()).isEmpty();
    }

    @Test
    void preview_leavesCurS3Bucket_whenTheEnvironmentHasNoCurTemplate() {
        StackUpdateService spied = previewReady("", CurStackService.State.NOT_APPLICABLE);

        StackUpdateService.Preview preview = spied.preview(account());

        assertThat(sentParameters().get("CurS3Bucket").usePreviousValue()).isTrue();
        assertThat(preview.curChange()).isNull();
        assertThat(preview.parameterChanges()).isEmpty();
    }
}

package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.service.inventory.InventoryProjectionService;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpInstanceCandidate;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** An Azure account's candidates are its VMs as Azure listed them, never an EC2 read. */
class InstanceCandidateAzureTest {

    private static final String SUB = "11111111-2222-3333-4444-555555555555";
    private static final String VM_A = "aaaaaaaa-0000-0000-0000-000000000001";
    private static final String VM_B = "bbbbbbbb-0000-0000-0000-000000000002";

    private final InventoryProjectionService inventory = mock(InventoryProjectionService.class);
    private final AwsClientProvider aws = mock(AwsClientProvider.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final AzureVmDirectory vms = mock(AzureVmDirectory.class);
    private final InstanceCandidateService service = new InstanceCandidateService(inventory, aws, agents, regions);
    private final CloudAccount account = new CloudAccount();

    @BeforeEach
    void setUp() {
        account.setId(8L);
        account.setProvider("Azure");
        account.setAzureSubscriptionId(SUB);
    }

    @Test
    void whileAzureIsOffAnAzureAccountHasNoCandidatesAndNothingIsRead() {
        assertThat(service.candidates(account)).isEmpty();
        verifyNoInteractions(inventory, aws, agents, regions);
    }

    @Test
    void theVmsAreListedWithTheirPowerStatePlanAndAgent() {
        service.setAzureVms(vms);
        when(vms.list(account)).thenReturn(new AzureVmDirectory.VmList(List.of(
                new AzureVm(VM_A, "web-1", "rg-app", "centralindia", "Standard_B2s", "Linux", "/x", Map.of("env", "prod"), "running"),
                new AzureVm(VM_B, "win-1", "rg-app", "centralindia", "Standard_B2s", "Windows", "/y", Map.of(), null),
                new AzureVm("not-a-guid", "odd", "rg-app", "centralindia", "Standard_B2s", "Linux", "/z", Map.of(), "running")),
                Instant.parse("2026-12-17T10:00:00Z"), true, null));
        XpAccountRegion row = new XpAccountRegion();
        row.setCloudAccountId(8L);
        row.setRegion("centralindia");
        row.setTargetMode("INSTANCES");
        row.setTargetInstanceIdsJson("[\"az-" + VM_A + "\"]");
        when(regions.findByCloudAccountId(8L)).thenReturn(List.of(row));
        XpAgent agent = new XpAgent();
        agent.setCloudAccountId(8L);
        agent.setInstanceId("az-" + VM_A);
        agent.setCollectionLevel("T2");
        when(agents.findByCloudAccountId(8L)).thenReturn(List.of(agent));

        List<XpInstanceCandidate> out = service.candidates(account);

        assertThat(out).hasSize(2);
        XpInstanceCandidate a = out.get(0);
        assertThat(a.instanceId()).isEqualTo("az-" + VM_A);
        assertThat(a.name()).isEqualTo("web-1");
        assertThat(a.region()).isEqualTo("centralindia");
        assertThat(a.platform()).isEqualTo("LINUX");
        assertThat(a.state()).isEqualTo("running");
        assertThat(a.tags()).containsEntry("env", "prod");
        assertThat(a.ssmManaged()).isNull();
        assertThat(a.inScope()).isTrue();
        assertThat(a.collectionLevel()).isEqualTo("T2");
        assertThat(a.agent().status()).isNotEqualTo("NONE");

        XpInstanceCandidate b = out.get(1);
        assertThat(b.instanceId()).isEqualTo("az-" + VM_B);
        assertThat(b.platform()).isEqualTo("WINDOWS");
        assertThat(b.state()).isEqualTo("unknown");
        assertThat(b.inScope()).isFalse();
        assertThat(b.collectionLevel()).isEqualTo("T1");
        assertThat(b.agent().status()).isEqualTo("NONE");
        verifyNoInteractions(inventory, aws);
    }

    @Test
    void plannedAndEnrolledVmsStayRowsWhileAzureCannotBeRead() {
        // Collection changes look their row up here: without these rows they would fail while the list is missing.
        service.setAzureVms(vms);
        when(vms.list(account)).thenReturn(new AzureVmDirectory.VmList(List.of(), null, false,
                new AzureVmDirectory.ReadProblem("SIGN_IN", "XamOps could not sign in to Azure.", Instant.parse("2026-12-17T10:00:00Z"))));
        XpAccountRegion row = new XpAccountRegion();
        row.setCloudAccountId(8L);
        row.setRegion("centralindia");
        row.setTargetMode("INSTANCES");
        row.setTargetInstanceIdsJson("[\"az-" + VM_A + "\"]");
        when(regions.findByCloudAccountId(8L)).thenReturn(List.of(row));
        XpAgent planned = new XpAgent();
        planned.setInstanceId("az-" + VM_A);
        planned.setCollectionLevel("T0");
        XpAgent leftOver = new XpAgent();
        leftOver.setInstanceId("az-" + VM_B);
        leftOver.setRegion("southindia");
        when(agents.findByCloudAccountId(8L)).thenReturn(List.of(planned, leftOver));

        List<XpInstanceCandidate> out = service.candidates(account);

        assertThat(out).extracting(XpInstanceCandidate::instanceId).containsExactly("az-" + VM_A, "az-" + VM_B);
        assertThat(out.get(0).inScope()).isTrue();
        assertThat(out.get(0).region()).isEqualTo("centralindia");
        assertThat(out.get(0).collectionLevel()).isEqualTo("T0");
        assertThat(out.get(0).state()).isEqualTo("unknown");
        assertThat(out.get(1).inScope()).isFalse();
        assertThat(out.get(1).region()).isEqualTo("southindia");
    }

    @Test
    void azurePlatformIsLinuxWindowsOrUnknown() {
        assertThat(InstanceCandidateService.azurePlatform("Linux")).isEqualTo("LINUX");
        assertThat(InstanceCandidateService.azurePlatform("windows")).isEqualTo("WINDOWS");
        assertThat(InstanceCandidateService.azurePlatform(null)).isNull();
        assertThat(InstanceCandidateService.azurePlatform("Other")).isNull();
    }
}

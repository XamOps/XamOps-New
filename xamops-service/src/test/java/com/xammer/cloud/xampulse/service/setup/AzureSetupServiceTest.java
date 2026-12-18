package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAzurePlanRequest;
import com.xammer.cloud.xampulse.dto.XpAzureSetup;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Azure Setup: the VM list, the plan rows it writes, and the commands it gives the customer. */
class AzureSetupServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");
    private static final String SUB = "11111111-2222-4333-8444-555555555555";
    private static final String TENANT = "99999999-8888-4777-8666-555555555555";
    private static final String WEB = "0a1b2c3d-0000-4000-8000-00000000abcd";
    private static final String DB = "0a1b2c3d-0000-4000-8000-00000000beef";
    private static final String WIN = "0a1b2c3d-0000-4000-8000-00000000cafe";
    private static final String GONE = "0a1b2c3d-0000-4000-8000-000000000000";

    private final XpAccountConfigRepository configs = mock(XpAccountConfigRepository.class);
    private final XpAccountRegionRepository regions = mock(XpAccountRegionRepository.class);
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final AzureVmDirectory vms = mock(AzureVmDirectory.class);
    private final LogSourceService sources = mock(LogSourceService.class);
    private final ReleaseRolloutService releases = mock(ReleaseRolloutService.class);
    private final AuditService audit = mock(AuditService.class);
    private final List<XpAccountRegion> rows = new ArrayList<>();
    private AzureSetupService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        XamPulseProperties props = new XamPulseProperties();
        props.getSetup().setApiBaseUrl("https://uat.example.com/");
        service = new AzureSetupService(configs, regions, agents, vms, new XamPulseTemplateService(props), sources, releases,
                audit, Clock.fixed(NOW, ZoneOffset.UTC));
        account = new CloudAccount();
        account.setId(8L);
        account.setProvider("Azure");
        account.setAzureSubscriptionId(SUB);
        account.setAzureTenantId(TENANT);
        Client client = new Client();
        client.setId(3L);
        account.setClient(client);
        when(regions.findByCloudAccountId(8L)).thenAnswer(i -> List.copyOf(rows));
        when(regions.save(any())).thenAnswer(i -> i.getArgument(0));
        when(configs.save(any())).thenAnswer(i -> i.getArgument(0));
        when(agents.findByCloudAccountId(8L)).thenReturn(List.of());
        when(sources.list(8L)).thenReturn(List.of());
        when(releases.azureVersion()).thenReturn("1.9.0");
        listed(vm(WEB, "web-1", "rg-app", "centralindia", "Linux"), vm(DB, "db-1", "rg-data", "southindia", "Linux"),
                vm(WIN, "win-1", "rg-app", "centralindia", "Windows"));
    }

    private static AzureVm vm(String id, String name, String rg, String location, String os) {
        return new AzureVm(id, name, rg, location, "Standard_B2s", os,
                "/subscriptions/" + SUB + "/resourceGroups/" + rg + "/providers/Microsoft.Compute/virtualMachines/" + name,
                Map.of(), "running");
    }

    private void listed(AzureVm... list) {
        when(vms.list(account)).thenReturn(new AzureVmDirectory.VmList(List.of(list), NOW.minusSeconds(30), true, null));
    }

    private XpAccountRegion row(String location, String... hostIds) {
        XpAccountRegion r = new XpAccountRegion();
        r.setCloudAccountId(8L);
        r.setRegion(location);
        r.setKind("AZURE");
        r.setState("NONE");
        r.setTargetMode("INSTANCES");
        r.setTargetInstanceIdsJson("[" + String.join(",", java.util.Arrays.stream(hostIds).map(h -> "\"" + h + "\"").toList()) + "]");
        rows.add(r);
        return r;
    }

    private XpAccountConfig config(String state) {
        XpAccountConfig c = new XpAccountConfig();
        c.setCloudAccountId(8L);
        c.setState(state);
        c.setBucketMode("NONE");
        c.setHomeRegion("centralindia");
        when(configs.findByCloudAccountId(8L)).thenReturn(Optional.of(c));
        when(configs.findByCloudAccountIdForUpdate(8L)).thenReturn(Optional.of(c));
        return c;
    }

    // ------------------------------------------------------------------ what Setup shows

    @Test
    void beforeAnyPlanEveryVmIsListedAndThereIsNothingToRun() {
        XpAzureSetup s = service.setup(account);
        assertEquals("NOT_SET_UP", s.state().name());
        assertEquals(3, s.vms().size());
        assertTrue(s.vms().stream().noneMatch(XpAzureSetup.Vm::planned));
        assertNull(s.commands(), "no VM chosen: no command");
        assertEquals("1.9.0", s.agentRelease());
        XpAzureSetup.Vm web = s.vms().get(0);
        assertEquals("az-" + WEB, web.hostId());
        assertEquals("https://portal.azure.com/#@" + TENANT + "/resource/subscriptions/" + SUB
                + "/resourceGroups/rg-app/providers/Microsoft.Compute/virtualMachines/web-1/overview", web.portalUrl());
        assertEquals("NONE", web.agent().status());
    }

    @Test
    void theCloudShellCommandInstallsOnThePlannedLinuxVmsOnly() {
        config("PLANNED");
        row("centralindia", "az-" + WEB);
        XpAzureSetup.Commands c = service.setup(account).commands();
        assertEquals("https://uat.example.com/agentinstall/xampulse-azure.sh", c.scriptUrl());
        assertTrue(c.cloudShell().startsWith("az account set --subscription '" + SUB + "'\n"));
        assertTrue(c.cloudShell().contains("for vm in 'rg-app/web-1'; do"), c.cloudShell());
        assertFalse(c.cloudShell().contains("db-1"), "not in the plan");
        assertTrue(c.cloudShell().contains("--command-id RunShellScript"));
        assertTrue(c.cloudShell().contains("--scripts \"curl -fsSL 'https://uat.example.com/agentinstall/xampulse-azure.sh'"
                + " -o /tmp/xampulse-azure.sh && bash /tmp/xampulse-azure.sh\""), "downloaded to a file, so the re-check can keep a copy");
        assertEquals("curl -fsSL 'https://uat.example.com/agentinstall/xampulse-azure.sh' -o xampulse-azure.sh && sudo bash xampulse-azure.sh",
                c.onVm());
        assertTrue(c.uninstall().contains("xampulse-recheck.timer") && c.uninstall().contains("/usr/local/lib/xampulse"),
                "the uninstall command removes the re-check too");
        assertEquals(List.of(), c.notInCommand());
    }

    @Test
    void aNameAzureWouldNotAllowIsLeftOutOfTheCommandNotQuoted() {
        // Names outside Azure's character set never reach a shell.
        XpAzureSetup.Commands c = service.commands(SUB, List.of(vm(WEB, "web-1'; rm -rf /; '", "rg-app", "centralindia", "Linux"),
                vm(DB, "db-1", "rg $(id)", "southindia", "Linux")), List.of());
        assertNull(c.cloudShell(), "nothing safe to run");
        assertNotNull(c.onVm());
        assertEquals(List.of("web-1'; rm -rf /; '", "db-1"), c.notInCommand(), "named, so Setup can say which VMs need the one-VM command");
    }

    @Test
    void aPlannedVmAzureNoLongerListsIsStillShownSoItCanBeTakenOut() {
        config("CONNECTED");
        row("centralindia", "az-" + WEB, "az-" + GONE);
        XpAzureSetup s = service.setup(account);
        XpAzureSetup.Vm gone = s.vms().stream().filter(v -> v.hostId().equals("az-" + GONE)).findFirst().orElseThrow();
        assertTrue(gone.planned());
        assertNull(gone.name());
        assertEquals("centralindia", gone.location());
        assertEquals(List.of(GONE), s.commands().notInCommand(), "the Cloud Shell command cannot name it");
        assertTrue(s.commands().cloudShell().contains("'rg-app/web-1'"));
    }

    @Test
    void aFailedReadIsShownWithItsReason() {
        when(vms.list(account)).thenReturn(new AzureVmDirectory.VmList(List.of(), null, false,
                new AzureVmDirectory.ReadProblem("SIGN_IN", "XamOps could not sign in to Azure", NOW)));
        XpAzureSetup s = service.setup(account);
        assertEquals("SIGN_IN", s.problem().code());
        assertNull(s.listedAt());
        assertTrue(s.vms().isEmpty());
    }

    // ------------------------------------------------------------------ saving the plan

    @Test
    void savingThePlanWritesOneRowPerLocationAndMovesTheAccountToPlanned() {
        XpAzureSetup s = service.plan(account, new XpAzurePlanRequest(List.of(WEB, DB.toUpperCase())), null, "10.0.0.1");

        ArgumentCaptor<XpAccountConfig> cfg = ArgumentCaptor.forClass(XpAccountConfig.class);
        verify(configs).save(cfg.capture());
        assertEquals("PLANNED", cfg.getValue().getState());
        assertEquals("NONE", cfg.getValue().getBucketMode(), "no S3 archive on Azure");
        assertEquals("centralindia", cfg.getValue().getHomeRegion());
        assertEquals(3L, cfg.getValue().getClientId());
        assertEquals(14, cfg.getValue().getHotDays());

        ArgumentCaptor<XpAccountRegion> saved = ArgumentCaptor.forClass(XpAccountRegion.class);
        verify(regions, times(2)).save(saved.capture());
        XpAccountRegion central = saved.getAllValues().get(0);
        assertEquals("centralindia", central.getRegion());
        assertEquals("AZURE", central.getKind());
        assertEquals("NONE", central.getState());
        assertEquals("INSTANCES", central.getTargetMode());
        assertEquals("[\"az-" + WEB + "\"]", central.getTargetInstanceIdsJson());
        assertEquals("[\"az-" + DB + "\"]", saved.getAllValues().get(1).getTargetInstanceIdsJson(), "vmIds are lower-cased");
        verify(sources).replace(eq(8L), any());
        verify(audit).record(isNull(), eq(8L), eq("setup.azure-plan"), eq("vms=2 locations=[centralindia, southindia]"), eq("10.0.0.1"));
        assertNotNull(s);
    }

    @Test
    void aLocationWithNoVmLeftIsRemovedAndAConnectedAccountStaysConnected() {
        config("CONNECTED");
        XpAccountRegion south = row("southindia", "az-" + DB);
        XpAccountRegion central = row("centralindia", "az-" + WEB);
        service.plan(account, new XpAzurePlanRequest(List.of(WEB)), null, null);
        verify(regions).delete(south);
        verify(regions).save(central);
        ArgumentCaptor<XpAccountConfig> cfg = ArgumentCaptor.forClass(XpAccountConfig.class);
        verify(configs).save(cfg.capture());
        assertEquals("CONNECTED", cfg.getValue().getState());
    }

    @Test
    void onlyLinuxVmsAzureListsCanBeAdded() {
        XamPulseException e = assertThrows(XamPulseException.class,
                () -> service.plan(account, new XpAzurePlanRequest(List.of(WIN, GONE, "i-0123456789abcdef0")), null, null));
        @SuppressWarnings("unchecked")
        List<String> errors = (List<String>) e.getDetails().get("errors");
        assertEquals(List.of("i-0123456789abcdef0 is not an Azure VM id."), errors, "bad ids are refused before anything is read");
        e = assertThrows(XamPulseException.class, () -> service.plan(account, new XpAzurePlanRequest(List.of(WIN, GONE)), null, null));
        @SuppressWarnings("unchecked")
        List<String> second = (List<String>) e.getDetails().get("errors");
        assertEquals(List.of("win-1 is not a Linux VM. XamPulse runs on Linux VMs for now.",
                GONE + " is not a VM of this subscription, as Azure listed it."), second);
        verify(regions, never()).save(any());
        verify(configs, never()).save(any());
    }

    @Test
    void aVmAlreadyInThePlanStaysEvenWhenAzureNoLongerListsIt() {
        config("CONNECTED");
        row("centralindia", "az-" + WEB, "az-" + GONE);
        service.plan(account, new XpAzurePlanRequest(List.of(WEB, GONE)), null, null);
        ArgumentCaptor<XpAccountRegion> saved = ArgumentCaptor.forClass(XpAccountRegion.class);
        verify(regions).save(saved.capture());
        assertEquals("[\"az-" + GONE + "\",\"az-" + WEB + "\"]", saved.getValue().getTargetInstanceIdsJson());
    }

    @Test
    void nothingIsSavedBeforeAzureHasBeenRead() {
        when(vms.list(account)).thenReturn(new AzureVmDirectory.VmList(List.of(), null, false, null));
        XamPulseException e = assertThrows(XamPulseException.class,
                () -> service.plan(account, new XpAzurePlanRequest(List.of(WEB)), null, null));
        assertEquals(409, e.getHttpStatus());
        verify(configs, never()).save(any());
    }

    @Test
    void aPlanCanBeTrimmedWhileAzureCannotBeRead() {
        config("CONNECTED");
        row("centralindia", "az-" + WEB, "az-" + GONE);
        when(vms.list(account)).thenReturn(new AzureVmDirectory.VmList(List.of(), null, false,
                new AzureVmDirectory.ReadProblem("SIGN_IN", "XamOps could not sign in to Azure.", NOW)));
        service.plan(account, new XpAzurePlanRequest(List.of(WEB)), null, null);
        ArgumentCaptor<XpAccountRegion> saved = ArgumentCaptor.forClass(XpAccountRegion.class);
        verify(regions).save(saved.capture());
        assertEquals("[\"az-" + WEB + "\"]", saved.getValue().getTargetInstanceIdsJson());

        // Adding a VM still needs the list: Azure must have said it is a Linux VM of this subscription.
        XamPulseException e = assertThrows(XamPulseException.class,
                () -> service.plan(account, new XpAzurePlanRequest(List.of(WEB, DB)), null, null));
        assertEquals(409, e.getHttpStatus());
    }

    @Test
    void planningAgainAfterADisconnectLetsTheVmsEnrolAgain() {
        config("DISCONNECTED");
        XpAgent revoked = new XpAgent();
        revoked.setInstanceId("az-" + WEB);
        revoked.setState("REVOKED");
        revoked.setPendingCommand("UNINSTALL");
        when(agents.findByCloudAccountId(8L)).thenReturn(List.of(revoked));
        service.plan(account, new XpAzurePlanRequest(List.of(WEB)), null, null);
        assertEquals("PENDING", revoked.getState());
        assertNull(revoked.getPendingCommand());
    }

    @Test
    void anEmptyPlanOrOneWithoutAClientIsRefused() {
        assertThrows(XamPulseException.class, () -> service.plan(account, new XpAzurePlanRequest(List.of()), null, null));
        assertThrows(XamPulseException.class, () -> service.plan(account, null, null, null));
        account.setClient(null);
        assertThrows(XamPulseException.class, () -> service.plan(account, new XpAzurePlanRequest(List.of(WEB)), null, null));
        verify(configs, never()).save(any());
        verify(audit, never()).record(any(), any(), anyString(), anyString(), any());
    }
}

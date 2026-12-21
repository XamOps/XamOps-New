package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** An Azure VM's facts by host id, from the subscription's cached VM list; empty whenever that list cannot answer. */
class AzureHostFactsTest {

    private static final String VM = "A1C2DA5E-6FB0-4EE5-9686-F36DE5768F6D";

    private static CloudAccount azure() {
        CloudAccount a = new CloudAccount();
        a.setProvider("Azure");
        a.setAzureSubscriptionId("11111111-2222-3333-4444-555555555555");
        return a;
    }

    private static AzureVmDirectory.AzureVm vm(String vmId, String name) {
        return new AzureVmDirectory.AzureVm(vmId, name, "XAMPULSE-TEST-RG", "centralindia", "Standard_B2s", "Linux",
                "/subscriptions/x/resourceGroups/g/providers/Microsoft.Compute/virtualMachines/" + name, Map.of("env", "test"), "deallocated");
    }

    private static AzureHostFacts facts(CloudAccount account, AzureVmDirectory.VmList list) {
        AzureVmDirectory vms = mock(AzureVmDirectory.class);
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        when(accounts.findById(7L)).thenReturn(Optional.ofNullable(account));
        when(vms.list(any())).thenReturn(list);
        AzureHostFacts f = new AzureHostFacts();
        f.setAzure(vms, accounts);
        return f;
    }

    @Test
    void theVmsOfTheSubscriptionAreKeyedByTheirHostId() {
        AzureHostFacts f = facts(azure(), new AzureVmDirectory.VmList(List.of(vm(VM, "xp-test-1"), vm("not-a-guid", "odd")),
                Instant.parse("2026-12-21T10:00:00Z"), true, null));

        Map<String, AzureVmDirectory.AzureVm> m = f.byHostId(7L);

        assertEquals(1, m.size(), "a vmId that is not a GUID has no host id");
        AzureVmDirectory.AzureVm v = m.get("az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d");
        assertNotNull(v, "keyed lower-cased, as XamOps stores the host id");
        assertEquals("xp-test-1", v.name());
        assertEquals("Standard_B2s", v.size());
        assertEquals("deallocated", v.powerState());
    }

    @Test
    void anAccountThatIsNotAnAzureSubscriptionHasNoFacts() {
        CloudAccount aws = new CloudAccount();
        aws.setAwsAccountId("605134457560");
        assertEquals(Map.of(), facts(aws, new AzureVmDirectory.VmList(List.of(vm(VM, "x")), Instant.now(), true, null)).byHostId(7L));
        assertEquals(Map.of(), facts(null, new AzureVmDirectory.VmList(List.of(vm(VM, "x")), Instant.now(), true, null)).byHostId(7L));
    }

    @Test
    void noListYetOrAFailedReadGivesNoFacts() {
        assertEquals(Map.of(), facts(azure(), new AzureVmDirectory.VmList(List.of(), null, false, null)).byHostId(7L));
        assertEquals(Map.of(), facts(azure(), null).byHostId(7L));

        AzureVmDirectory vms = mock(AzureVmDirectory.class);
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        when(accounts.findById(7L)).thenReturn(Optional.of(azure()));
        when(vms.list(any())).thenThrow(new IllegalStateException("Azure down"));
        AzureHostFacts f = new AzureHostFacts();
        f.setAzure(vms, accounts);
        assertEquals(Map.of(), f.byHostId(7L), "a failure never breaks the screen or alert that asked");
    }

    @Test
    void withAzureOffNothingIsRead() {
        AzureHostFacts f = new AzureHostFacts();
        assertEquals(Map.of(), f.byHostId(7L));
        CloudAccountRepository accounts = mock(CloudAccountRepository.class);
        AzureHostFacts g = new AzureHostFacts();
        g.setAzure(null, accounts);
        assertEquals(Map.of(), g.byHostId(7L));
        verifyNoInteractions(accounts);
    }
}

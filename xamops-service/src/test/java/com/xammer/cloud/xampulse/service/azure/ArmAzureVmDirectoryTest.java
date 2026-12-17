package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** One VM list per account for five minutes; a miss reads it again once it is a minute old; failures say "later". */
class ArmAzureVmDirectoryTest {

    private static final String VM = "0a1b2c3d-0000-4000-8000-00000000abcd";
    private static final String NEW_VM = "0a1b2c3d-0000-4000-8000-00000000beef";

    private final List<AzureVmDirectory.AzureVm> listed = new ArrayList<>();
    private final AtomicInteger reads = new AtomicInteger();
    private RuntimeException failure;
    private final Instant[] now = {Instant.parse("2026-12-17T08:00:00Z")};
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now[0]; }
    };
    private ArmAzureVmDirectory directory;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        directory = new ArmAzureVmDirectory(a -> {
            reads.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return List.copyOf(listed);
        }, clock);
        account = new CloudAccount();
        account.setId(9L);
        account.setProvider("Azure");
        account.setAzureSubscriptionId("11111111-2222-4333-8444-555555555555");
        listed.add(vm(VM));
    }

    private static AzureVmDirectory.AzureVm vm(String id) {
        return new AzureVmDirectory.AzureVm(id, "web-1", "rg", "centralindia", "Standard_B2s", "Linux", "/subscriptions/x/vm", Map.of());
    }

    @Test
    void oneListAnswersEveryLookupForFiveMinutes() {
        assertEquals("centralindia", directory.find(account, VM).orElseThrow().location());
        assertEquals("web-1", directory.find(account, VM.toUpperCase()).orElseThrow().name(), "vmIds in either case");
        assertEquals(1, reads.get());
        now[0] = now[0].plus(ArmAzureVmDirectory.KEEP).plusSeconds(1);
        directory.find(account, VM);
        assertEquals(2, reads.get(), "read again once the list is five minutes old");
    }

    @Test
    void aJustCreatedVmIsFoundOnceTheListIsAMinuteOld() {
        directory.find(account, VM);
        listed.add(vm(NEW_VM));
        assertTrue(directory.find(account, NEW_VM).isEmpty(), "the list is fresh: no second read");
        assertEquals(1, reads.get());
        now[0] = now[0].plus(Duration.ofSeconds(61));
        assertTrue(directory.find(account, NEW_VM).isPresent());
        assertEquals(2, reads.get());
        assertTrue(directory.find(account, "0a1b2c3d-0000-4000-8000-000000000000").isEmpty());
        assertEquals(2, reads.get(), "a VM Azure does not have does not make every lookup list again");
    }

    @Test
    void azureNotAnsweringIsUnavailableAndNotRemembered() {
        failure = new IllegalStateException("AADSTS7000215: invalid client secret");
        assertThrows(AzureVmDirectory.Unavailable.class, () -> directory.find(account, VM));
        failure = null;
        assertTrue(directory.find(account, VM).isPresent());
    }

    @Test
    void accountsDoNotShareLists() {
        directory.find(account, VM);
        CloudAccount other = new CloudAccount();
        other.setId(10L);
        other.setProvider("Azure");
        other.setAzureSubscriptionId("22222222-2222-4333-8444-555555555555");
        directory.find(other, VM);
        assertEquals(2, reads.get());
    }

    @Test
    void nothingIsAskedForSomethingThatCannotBeAVm() {
        assertTrue(directory.find(account, "i-0123456789abcdef0").isEmpty());
        assertTrue(directory.find(account, null).isEmpty());
        assertTrue(directory.find(null, VM).isEmpty());
        CloudAccount noSubscription = new CloudAccount();
        noSubscription.setId(11L);
        assertTrue(directory.find(noSubscription, VM).isEmpty());
        assertEquals(0, reads.get());
    }
}

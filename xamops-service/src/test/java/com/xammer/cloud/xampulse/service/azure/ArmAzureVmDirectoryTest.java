package com.xammer.cloud.xampulse.service.azure;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.Found;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.Missing;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.NotYet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The VM list is read in the background, one read at a time per account and at most once a minute; a VM is answered
 * from it, ruled missing only after a later complete list, and Azure failing means "not yet".
 */
class ArmAzureVmDirectoryTest {

    private static final String VM = "0a1b2c3d-0000-4000-8000-00000000abcd";
    private static final String NEW_VM = "0a1b2c3d-0000-4000-8000-00000000beef";
    private static final String GONE_VM = "0a1b2c3d-0000-4000-8000-000000000000";

    private final List<AzureVmDirectory.AzureVm> listed = new ArrayList<>();
    private final List<ArmAzureVmDirectory.Target> reads = new ArrayList<>();
    private final Deque<Runnable> background = new ArrayDeque<>();
    private RuntimeException failure;
    private boolean complete = true;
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
        directory = new ArmAzureVmDirectory(t -> {
            reads.add(t);
            if (failure != null) {
                throw failure;
            }
            return new ArmAzureVmDirectory.Listing(List.copyOf(listed), complete);
        }, background::add, clock);
        account = azureAccount(9L, "11111111-2222-4333-8444-555555555555", "client-a");
        listed.add(vm(VM));
    }

    private static CloudAccount azureAccount(long id, String subscription, String clientId) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setProvider("Azure");
        a.setAzureSubscriptionId(subscription);
        a.setAzureTenantId("tenant-" + id);
        a.setAzureClientId(clientId);
        a.setAzureClientSecret("secret-of-" + clientId);
        return a;
    }

    private static AzureVmDirectory.AzureVm vm(String id) {
        return new AzureVmDirectory.AzureVm(id, "web-1", "rg", "centralindia", "Standard_B2s", "Linux", "/subscriptions/x/vm", Map.of(), "running");
    }

    private void runBackground() {
        while (!background.isEmpty()) {
            background.poll().run();
        }
    }

    private void later(Duration d) {
        now[0] = now[0].plus(d);
    }

    /** Asks, lets the background read finish, and asks again. */
    private AzureVmDirectory.Lookup settled(String vmId) {
        directory.lookup(account, vmId);
        runBackground();
        return directory.lookup(account, vmId);
    }

    @Test
    void azureIsNeverAskedOnTheCallersThread() {
        assertInstanceOf(NotYet.class, directory.lookup(account, VM), "no list yet: try again later");
        assertTrue(reads.isEmpty(), "the read waits for the background thread");
        assertEquals(1, background.size());
        runBackground();
        Found f = assertInstanceOf(Found.class, directory.lookup(account, VM));
        assertEquals("centralindia", f.vm().location());
        assertEquals(1, reads.size());
    }

    @Test
    void oneListAnswersEveryLookupForFiveMinutesAndIsThenReadAgainBehindTheAnswer() {
        assertInstanceOf(Found.class, settled(VM));
        assertEquals("web-1", assertInstanceOf(Found.class, directory.lookup(account, VM.toUpperCase())).vm().name(), "vmIds in either case");
        later(ArmAzureVmDirectory.KEEP);
        assertInstanceOf(Found.class, directory.lookup(account, VM));
        assertTrue(background.isEmpty(), "still fresh at exactly five minutes");
        later(Duration.ofSeconds(1));
        assertInstanceOf(Found.class, directory.lookup(account, VM), "the older list still answers");
        assertEquals(1, background.size(), "while a new one is read");
        runBackground();
        assertEquals(2, reads.size());
    }

    @Test
    void aVmFoundInAnOlderListIsAnsweredForAnHourEvenIfAzureStopsAnswering() {
        assertInstanceOf(Found.class, settled(VM));
        failure = new IllegalStateException("AADSTS7000215: invalid client secret");
        later(Duration.ofMinutes(30));
        assertInstanceOf(Found.class, settled(VM), "a VM's location does not change");
        later(Duration.ofMinutes(31));
        assertInstanceOf(NotYet.class, settled(VM), "past an hour without a list nothing is answered");
    }

    @Test
    void aJustCreatedVmIsFoundOnTheNextReadAMinuteLater() {
        assertInstanceOf(Found.class, settled(VM));
        listed.add(vm(NEW_VM));
        assertInstanceOf(NotYet.class, settled(NEW_VM));
        assertEquals(1, reads.size(), "the list is less than a minute old: not read again");
        later(Duration.ofSeconds(61));
        assertInstanceOf(Found.class, settled(NEW_VM));
        assertEquals(2, reads.size());
    }

    @Test
    void aVmAzureDoesNotListIsMissingOnlyAfterALaterCompleteListAndThenCostsNoReads() {
        assertInstanceOf(Found.class, settled(VM));
        assertInstanceOf(NotYet.class, settled(GONE_VM), "first asked now: Azure gets a minute");
        later(Duration.ofSeconds(61));
        assertInstanceOf(Missing.class, settled(GONE_VM), "a list started after that minute does not have it");
        assertEquals(2, reads.size());
        for (int i = 0; i < 9; i++) {
            later(Duration.ofMinutes(1));
            assertInstanceOf(Missing.class, settled(GONE_VM));
        }
        assertEquals(2, reads.size(), "an agent retrying every minute for a deleted VM does not list the subscription each time");
        later(Duration.ofMinutes(1).plusSeconds(1));
        assertInstanceOf(NotYet.class, settled(GONE_VM), "after ten minutes it is looked for again");
    }

    @Test
    void aVmThatAppearsAfterBeingRuledMissingIsFound() {
        assertInstanceOf(Found.class, settled(VM));
        settled(GONE_VM);
        later(Duration.ofSeconds(61));
        assertInstanceOf(Missing.class, settled(GONE_VM));
        listed.add(vm(GONE_VM));
        later(ArmAzureVmDirectory.KEEP.plusSeconds(1));
        directory.lookup(account, VM); // another agent's lookup refreshes the list
        runBackground();
        assertInstanceOf(Found.class, directory.lookup(account, GONE_VM));
    }

    @Test
    void aListCutOffAtTheLimitNeverRulesAVmMissingAndMissesDoNotReadAgain() {
        complete = false;
        assertInstanceOf(Found.class, settled(VM));
        for (int i = 0; i < 4; i++) {
            later(Duration.ofSeconds(61));
            assertInstanceOf(NotYet.class, settled(GONE_VM));
        }
        assertEquals(1, reads.size(), "only an old list is read again");
        later(Duration.ofMinutes(2));
        assertInstanceOf(NotYet.class, settled(GONE_VM));
        assertEquals(2, reads.size());
    }

    @Test
    void azureNotAnsweringIsNotYetAndIsTriedAgainAfterAMinute() {
        failure = new IllegalStateException("throttled");
        assertInstanceOf(NotYet.class, settled(VM));
        assertInstanceOf(NotYet.class, settled(VM));
        assertEquals(1, reads.size(), "a failed read is not repeated at once");
        failure = null;
        later(Duration.ofSeconds(61));
        assertInstanceOf(Found.class, settled(VM));
        assertEquals(2, reads.size());
    }

    @Test
    void oneReadAtATimePerAccount() {
        directory.lookup(account, VM);
        later(Duration.ofSeconds(61));
        directory.lookup(account, VM);
        assertEquals(1, background.size(), "the first read has not finished: no second one");
    }

    @Test
    void eachAccountListsWithItsOwnServicePrincipal() {
        CloudAccount other = azureAccount(10L, account.getAzureSubscriptionId(), "client-b");
        settled(VM);
        directory.lookup(other, VM);
        runBackground();
        assertEquals(2, reads.size(), "same subscription, two connections: two lists");
        assertEquals("client-a", reads.get(0).clientId());
        assertEquals("client-b", reads.get(1).clientId());
        assertEquals("secret-of-client-b", reads.get(1).clientSecret());
        assertFalse(reads.get(1).toString().contains("secret"), "the secret never reaches a log line");
    }

    @Test
    void nothingIsAskedForSomethingThatCannotBeAVm() {
        assertInstanceOf(Missing.class, directory.lookup(account, "i-0123456789abcdef0"));
        assertInstanceOf(Missing.class, directory.lookup(account, null));
        assertInstanceOf(Missing.class, directory.lookup(null, VM));
        CloudAccount noSubscription = new CloudAccount();
        noSubscription.setId(11L);
        assertInstanceOf(Missing.class, directory.lookup(noSubscription, VM));
        assertTrue(background.isEmpty());
    }

    // ------------------------------------------------------------------ the whole list, for Setup

    @Test
    void setupGetsTheListOnceItIsReadAndNeverWaitsForIt() {
        AzureVmDirectory.VmList first = directory.list(account);
        assertTrue(first.vms().isEmpty());
        assertNull(first.readAt(), "no list yet");
        assertNull(first.problem());
        assertEquals(1, background.size(), "the read runs in the background");
        runBackground();
        AzureVmDirectory.VmList read = directory.list(account);
        assertEquals(List.of(VM), read.vms().stream().map(AzureVmDirectory.AzureVm::vmId).toList());
        assertEquals(now[0], read.readAt());
        assertTrue(read.complete());
        assertTrue(background.isEmpty(), "a fresh list is not read again");
    }

    @Test
    void aFailedReadSaysWhyAndKeepsTheOlderList() {
        directory.list(account);
        runBackground();
        later(Duration.ofMinutes(6));
        failure = new RuntimeException("boom");
        directory.list(account);
        runBackground();
        AzureVmDirectory.VmList afterFailure = directory.list(account);
        assertEquals(1, afterFailure.vms().size(), "the older list is still shown");
        assertEquals("UNAVAILABLE", afterFailure.problem().code());
        failure = null;
        later(Duration.ofSeconds(61));
        directory.list(account);
        runBackground();
        assertNull(directory.list(account).problem(), "a read that works clears the problem");
    }

    @Test
    void theProblemNamesWhatTheCustomerCanFixWithoutRepeatingAzuresMessage() {
        Instant at = Instant.parse("2026-12-17T08:00:00Z");
        assertEquals("SIGN_IN", ArmAzureVmDirectory.problemOf(
                new com.azure.core.exception.ClientAuthenticationException("AADSTS7000222: secret expired for tenant t-123", null), at).code());
        assertEquals("SIGN_IN", ArmAzureVmDirectory.problemOf(http(401), at).code());
        AzureVmDirectory.ReadProblem denied = ArmAzureVmDirectory.problemOf(new RuntimeException("wrapped", http(403)), at);
        assertEquals("ACCESS", denied.code(), "the cause is looked at too");
        assertTrue(denied.message().contains("Reader"));
        assertEquals("THROTTLED", ArmAzureVmDirectory.problemOf(http(429), at).code());
        assertEquals("UNAVAILABLE", ArmAzureVmDirectory.problemOf(http(500), at).code());
        AzureVmDirectory.ReadProblem signIn = ArmAzureVmDirectory.problemOf(
                new com.azure.core.exception.ClientAuthenticationException("AADSTS7000222: secret expired for tenant t-123", null), at);
        assertFalse(signIn.message().contains("t-123"), "Azure's own text can name the tenant: never shown");
        assertEquals(at, signIn.at());
    }

    private static com.azure.core.exception.HttpResponseException http(int status) {
        com.azure.core.http.HttpResponse response = org.mockito.Mockito.mock(com.azure.core.http.HttpResponse.class);
        org.mockito.Mockito.when(response.getStatusCode()).thenReturn(status);
        return new com.azure.core.exception.HttpResponseException("status " + status, response);
    }

    @Test
    void thePowerStateComesFromTheStatusListAzureReturns() throws Exception {
        assertEquals("running", ArmAzureVmDirectory.powerState(inner(
                "[{\"code\":\"ProvisioningState/succeeded\"},{\"code\":\"PowerState/running\",\"displayStatus\":\"VM running\"}]")));
        assertEquals("deallocated", ArmAzureVmDirectory.powerState(inner("[{\"code\":\"PowerState/Deallocated\"}]")));
        assertNull(ArmAzureVmDirectory.powerState(inner("[{\"code\":\"ProvisioningState/succeeded\"}]")));
        assertNull(ArmAzureVmDirectory.powerState(inner(null)), "no instance view: no power state");
    }

    /** A VM as Resource Manager's list answers it, read by the SDK's own deserializer. */
    private static com.azure.resourcemanager.compute.fluent.models.VirtualMachineInner inner(String statuses) throws Exception {
        String json = "{\"id\":\"/subscriptions/s/resourceGroups/rg/providers/Microsoft.Compute/virtualMachines/web-1\","
                + "\"location\":\"centralindia\",\"properties\":{\"vmId\":\"" + VM + "\""
                + (statuses == null ? "" : ",\"instanceView\":{\"statuses\":" + statuses + "}") + "}}";
        return com.azure.core.management.serializer.SerializerFactory.createDefaultManagementSerializerAdapter()
                .deserialize(json, com.azure.resourcemanager.compute.fluent.models.VirtualMachineInner.class,
                        com.azure.core.util.serializer.SerializerEncoding.JSON);
    }
}

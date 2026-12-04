package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.AwsCloudResource;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.AwsCloudResourceRepository;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The account's own private addresses by name: from the inventory first, then the network interface lookup, never a
 * guess; a stopped server and one with no agent reporting are outside services, a reporting server is not.
 */
class PrivateAddressNamesTest {

    private static final long ACCOUNT = 7L;
    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");

    private AwsCloudResourceRepository inventory;
    private XpAgentRepository agents;
    private CloudAccountRepository accounts;
    private PrivateAddressNames names;

    private static AwsCloudResource server(String id, String name, String state, String ip) {
        AwsCloudResource r = new AwsCloudResource();
        r.setCloudAccountId(ACCOUNT);
        r.setResourceId(id);
        r.setName(name);
        r.setState(state);
        r.setDisplayType("EC2 Instance");
        r.setDetails("{\"Private IP\":\"" + ip + "\",\"Type\":\"t3.medium\"}");
        return r;
    }

    private static XpAgent agent(String instanceId, Instant lastSeen) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(ACCOUNT);
        a.setInstanceId(instanceId);
        a.setRegion("ap-south-1");
        a.setState("ACTIVE");
        a.setLastSeenAt(lastSeen);
        return a;
    }

    @BeforeEach
    void setUp() {
        inventory = mock(AwsCloudResourceRepository.class);
        agents = mock(XpAgentRepository.class);
        accounts = mock(CloudAccountRepository.class);
        when(inventory.findActiveByCloudAccountIdAndDisplayType(ACCOUNT, "EC2 Instance")).thenReturn(List.of(
                server("i-008a7bafc0d8cb464", "XamOps-Prod-OpenObserve", "stopped", "10.1.11.163"),
                server("i-0app", "xamops-prod-app", "running", "10.1.10.124"),
                server("i-0quiet", "", "running", "10.1.10.200"),
                server("i-0gone", "old-box", "terminated", "10.1.9.9")));
        when(agents.findByCloudAccountId(ACCOUNT)).thenReturn(List.of(agent("i-0app", NOW.minusSeconds(60)), agent("i-0quiet", NOW.minusSeconds(3600))));
        names = new PrivateAddressNames(inventory, agents, accounts, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void serversAreNamedFromTheInventoryWithTheirStateAndWhetherTheyAnswerForThemselves() {
        Map<String, PrivateAddressNames.Owner> o = names.owners(ACCOUNT, List.of("10.1.11.163", "10.1.10.124", "10.1.10.200", "10.1.9.9",
                "8.8.8.8", "127.0.0.1", "169.254.169.254", "api.example.com"));
        assertEquals(3, o.size(), "public, loopback, AWS and named peers are not looked up; a terminated server names nothing: " + o);
        PrivateAddressNames.Owner stopped = o.get("10.1.11.163");
        assertEquals("XamOps-Prod-OpenObserve", stopped.name());
        assertEquals("XamOps-Prod-OpenObserve (stopped)", stopped.label());
        assertEquals("i-008a7bafc0d8cb464", stopped.instanceId());
        assertFalse(stopped.reporting(), "a stopped server answers for nothing");
        assertEquals("xamops-prod-app", o.get("10.1.10.124").label(), "a running server's label is its name");
        assertTrue(o.get("10.1.10.124").reporting(), "its agent reported a minute ago");
        assertEquals("i-0quiet", o.get("10.1.10.200").name(), "no Name tag: the instance id");
        assertFalse(o.get("10.1.10.200").reporting(), "its agent has not reported for an hour");

        assertEquals(Map.of("10.1.11.163", "XamOps-Prod-OpenObserve", "10.1.10.200", "i-0quiet"),
                names.outsideNames(ACCOUNT, List.of("10.1.11.163", "10.1.10.124", "10.1.10.200")),
                "a reporting server's address is not an outside service: its services answer for it");
    }

    @Test
    void addressesTheInventoryDoesNotNameAreLookedUpByNetworkInterfaceOnce() {
        Ec2FactsService ec2 = mock(Ec2FactsService.class);
        CloudAccount account = new CloudAccount();
        account.setId(ACCOUNT);
        when(accounts.findById(ACCOUNT)).thenReturn(Optional.of(account));
        when(ec2.eniOwners(eq(account), eq("ap-south-1"), anyCollection())).thenReturn(Map.of(
                "10.1.50.5", new Ec2FactsService.EniOwner("10.1.50.5", "ELB app/internal-api/50dc6c495c0c9188", "interface", "vpc-1", null),
                "10.1.60.6", new Ec2FactsService.EniOwner("10.1.60.6", "", "interface", "vpc-1", "i-0batch")));
        when(ec2.peerKeys(eq(account), eq("ap-south-1"), eq(List.of("i-0batch")))).thenReturn(Map.of(
                "i-0batch", new Ec2FactsService.PeerKey("i-0batch", "m5.large", null, "batch-1", "running", "ap-south-1a", Map.of())));
        names.setEc2(ec2);

        Map<String, PrivateAddressNames.Owner> o = names.owners(ACCOUNT, List.of("10.1.11.163", "10.1.50.5", "10.1.60.6", "172.17.0.3"));
        assertEquals("XamOps-Prod-OpenObserve (stopped)", o.get("10.1.11.163").label(), "the inventory first");
        assertEquals("Load balancer internal-api", o.get("10.1.50.5").label());
        assertEquals(null, o.get("10.1.50.5").instanceId());
        assertEquals("batch-1", o.get("10.1.60.6").name(), "a server the inventory has not synced yet, from EC2");
        assertFalse(o.get("10.1.60.6").reporting(), "no XamPulse agent on it");
        assertFalse(o.containsKey("172.17.0.3"), "a container's bridge address is nobody's: left as a number");

        names.owners(ACCOUNT, List.of("10.1.50.5", "172.17.0.3"));
        verify(inventory, times(1)).findActiveByCloudAccountIdAndDisplayType(ACCOUNT, "EC2 Instance");
        verify(ec2, times(1)).eniOwners(any(), any(), anyCollection());
    }

    @Test
    void noAgentRegionOrAFailedLookupNamesOnlyWhatTheInventoryKnows() {
        Ec2FactsService ec2 = mock(Ec2FactsService.class);
        names.setEc2(ec2);
        when(agents.findByCloudAccountId(ACCOUNT)).thenThrow(new IllegalStateException("db down"));
        Map<String, PrivateAddressNames.Owner> o = names.owners(ACCOUNT, List.of("10.1.11.163", "10.1.50.5"));
        assertEquals(1, o.size());
        assertFalse(o.get("10.1.11.163").reporting());
        verify(ec2, never()).eniOwners(any(), any(), anyCollection());
    }
}

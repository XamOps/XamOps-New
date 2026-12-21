package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.azure.AzureHostFacts;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.insight.TopologyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HostNamesTest {

    private static final String A = "i-0abc1234def567890";
    private static final String B = "i-0fff0000aaaa11112";

    private TopologyService topology;
    private XpAgentRepository agents;
    private MutableClock clock;
    private HostNames names;

    @BeforeEach
    void setUp() {
        topology = mock(TopologyService.class);
        agents = mock(XpAgentRepository.class);
        clock = new MutableClock(Instant.parse("2026-02-01T10:00:00Z"));
        names = new HostNames(topology, agents, clock);
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(A), agent(B)));
    }

    @Test
    void nameTag_isReturned_andAllTheAccountsHostsAreAskedForAtOnce() {
        when(topology.keys(eq(7L), anyCollection())).thenReturn(Map.of(
                A, new Ec2FactsService.PeerKey(A, "m5.large", null, "web-prod-1"),
                B, new Ec2FactsService.PeerKey(B, "m5.large", null, null)));

        assertThat(names.nameOf(7L, A)).isEqualTo("web-prod-1");
        assertThat(names.nameOf(7L, B)).isNull();
        verify(topology, times(1)).keys(7L, List.of(A, B));
    }

    @Test
    void namesAreReadOncePerAccountWithinTheWindow_thenAgain() {
        when(topology.keys(eq(7L), anyCollection())).thenReturn(Map.of(A, new Ec2FactsService.PeerKey(A, "t3", null, "web")));

        names.nameOf(7L, A);
        names.nameOf(7L, B);
        clock.now = clock.now.plus(HostNames.TTL).plusSeconds(1);
        names.nameOf(7L, A);

        verify(topology, times(2)).keys(anyLong(), anyCollection());
    }

    @Test
    void groupThatIsNotAnInstance_isNotLookedUp() {
        assertThat(names.nameOf(7L, "checkout-service")).isNull();
        assertThat(names.nameOf(null, A)).isNull();
        verifyNoInteractions(topology, agents);
    }

    @Test
    void failedLookup_givesNoName() {
        when(topology.keys(eq(7L), anyCollection())).thenThrow(new IllegalStateException("EC2 down"));

        assertThat(names.nameOf(7L, A)).isNull();
    }

    @Test
    void controlCharactersInTheNameAreRemoved_andANameThatIsJustTheIdIsIgnored() {
        when(topology.keys(eq(7L), anyCollection())).thenReturn(Map.of(
                A, new Ec2FactsService.PeerKey(A, "t3", null, " web\nprod "),
                B, new Ec2FactsService.PeerKey(B, "t3", null, B)));

        assertThat(names.nameOf(7L, A)).isEqualTo("web prod");
        assertThat(names.nameOf(7L, B)).isNull();
    }

    @Test
    void anAzureVm_isNamedFromTheSubscriptionsVmList() {
        String vm = "az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d";
        when(agents.findByCloudAccountId(9L)).thenReturn(List.of(agent(vm), agent("az-00000000-0000-0000-0000-000000000001")));
        AzureHostFacts azure = mock(AzureHostFacts.class);
        when(azure.byHostId(9L)).thenReturn(Map.of(
                vm, new AzureVmDirectory.AzureVm("a1c2da5e-6fb0-4ee5-9686-f36de5768f6d", " xp-test-1 ", "RG", "centralindia",
                        "Standard_B2s", "Linux", "/id", Map.of(), "running"),
                "az-99999999-0000-0000-0000-000000000000", new AzureVmDirectory.AzureVm("99999999-0000-0000-0000-000000000000",
                        "not-ours", "RG", "centralindia", "Standard_B2s", "Linux", "/id2", Map.of(), "running")));
        names.setAzure(azure);

        assertThat(names.nameOf(9L, vm)).isEqualTo("xp-test-1");
        assertThat(names.nameOf(9L, "az-00000000-0000-0000-0000-000000000001")).as("no longer listed: the id is shown").isNull();
        assertThat(names.nameOf(9L, "az-99999999-0000-0000-0000-000000000000")).as("only the account's own agents").isNull();
        assertThat(HostNames.named("Host down is firing on " + vm, vm, "xp-test-1"))
                .isEqualTo("Host down is firing on xp-test-1 (" + vm + ")");
    }

    @Test
    void withAzureOff_anAzureVmHasNoName_andEc2NamesAreUnchanged() {
        String vm = "az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d";
        when(agents.findByCloudAccountId(9L)).thenReturn(List.of(agent(vm)));
        assertThat(names.nameOf(9L, vm)).isNull();

        when(topology.keys(eq(7L), anyCollection())).thenReturn(Map.of(A, new Ec2FactsService.PeerKey(A, "m5.large", null, "web-prod-1")));
        names.setAzure(mock(AzureHostFacts.class));
        assertThat(names.nameOf(7L, A)).isEqualTo("web-prod-1");
        verify(topology, times(1)).keys(7L, List.of(A, B));
    }

    @Test
    void named_replacesTheIdWhereItStandsAlone() {
        assertThat(HostNames.named("High CPU usage on " + A + "|/dev/xvda (value 0.95)", A, "web"))
                .isEqualTo("High CPU usage on web (" + A + ")|/dev/xvda (value 0.95)");
        assertThat(HostNames.named(A + "-replica and " + A, A, "web"))
                .isEqualTo(A + "-replica and web (" + A + ")");
    }

    @Test
    void named_withoutName_orAlreadyNamed_isUnchanged() {
        assertThat(HostNames.named("High CPU on " + A, A, null)).isEqualTo("High CPU on " + A);
        assertThat(HostNames.named("High CPU on web (" + A + ")", A, "web")).isEqualTo("High CPU on web (" + A + ")");
        assertThat(HostNames.named("Load averaged 9.2.", A, "web")).isEqualTo("Load averaged 9.2.");
    }

    private static XpAgent agent(String id) {
        XpAgent a = new XpAgent();
        a.setInstanceId(id);
        return a;
    }

    private static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

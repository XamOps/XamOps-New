package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpHostRow;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import com.xammer.cloud.xampulse.service.azure.AzureHostFacts;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.insight.TopologyService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An Azure VM in the host list carries what Azure says about it (name, size, power state, tags), as an EC2 server
 * carries what EC2 says. Every screen built on these rows (Hosts, the host page, Overview, Infrastructure, the name
 * lookups of Logs and Containers) then names the VM instead of showing its host id twice.
 */
class HostListAzureFactsTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final String VM = "az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d";
    private static final String GONE = "az-00000000-0000-0000-0000-000000000001";
    private static final String EC2 = "i-0abc1234def567890";

    private static XpAgent agent(long account, String id) {
        XpAgent a = new XpAgent();
        a.setCloudAccountId(account);
        a.setInstanceId(id);
        a.setRegion("centralindia");
        a.setState("ACTIVE");
        a.setLastSeenAt(NOW.minusSeconds(30));
        return a;
    }

    private static HostQueryService service(XpAgentRepository agents) {
        return new HostQueryService(mock(QueryScopeFactory.class), mock(ClickHouseExecutor.class), agents,
                new HealthScoreService(), mock(IncidentService.class), mock(LogQueryService.class), mock(EventQueryService.class));
    }

    private static Map<String, XpHostRow> rows(HostQueryService s, long... accounts) {
        QueryScope scope = new QueryScope(java.util.Arrays.stream(accounts).boxed().toList(), NOW.minusSeconds(900), NOW,
                List.of(), List.of(), List.of(), List.of());
        return s.hosts(scope, NOW).stream().collect(Collectors.toMap(XpHostRow::instanceId, Function.identity()));
    }

    @Test
    void anAzureVmIsNamedSizedAndStatedFromTheSubscriptionsVmList() {
        XpAgentRepository agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(9L)).thenReturn(List.of(agent(9L, VM), agent(9L, GONE)));
        AzureHostFacts azure = mock(AzureHostFacts.class);
        when(azure.byHostId(9L)).thenReturn(Map.of(VM, new AzureVmDirectory.AzureVm("a1c2da5e-6fb0-4ee5-9686-f36de5768f6d",
                "xp-test-1", "XAMPULSE-TEST-RG", "centralindia", "Standard_B2s", "Linux", "/id", Map.of("env", "test"), "deallocated")));
        HostQueryService s = service(agents);
        s.setAzureFacts(azure);

        Map<String, XpHostRow> r = rows(s, 9L);

        XpHostRow vm = r.get(VM);
        assertEquals("xp-test-1", vm.name());
        assertEquals("Standard_B2s", vm.instanceType());
        assertEquals("deallocated", vm.state(), "Azure's own word, so Hosts can say the VM is deallocated");
        assertEquals(Map.of("env", "test"), vm.tags());
        XpHostRow gone = r.get(GONE);
        assertEquals(GONE, gone.name(), "a VM Azure does not list any more keeps its host id as its name");
        assertNull(gone.state(), "and no state is guessed");
        assertNull(gone.instanceType());
    }

    @Test
    void ec2RowsAreUnchangedAndAnAccountWithoutAzureVmsNeverAsksAzure() {
        XpAgentRepository agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(7L)).thenReturn(List.of(agent(7L, EC2)));
        TopologyService topology = mock(TopologyService.class);
        when(topology.keys(anyLong(), anyCollection())).thenReturn(Map.of(EC2,
                new Ec2FactsService.PeerKey(EC2, "m7i.large", null, "web-prod-1", "running", "ap-south-1a", Map.of("team", "core"))));
        AzureHostFacts azure = mock(AzureHostFacts.class);
        HostQueryService s = service(agents);
        s.setTopology(topology);
        s.setAzureFacts(azure);

        XpHostRow row = rows(s, 7L).get(EC2);

        assertEquals("web-prod-1", row.name());
        assertEquals("m7i.large", row.instanceType());
        assertEquals("running", row.state());
        assertEquals(Map.of("team", "core"), row.tags());
        verify(azure, never()).byHostId(anyLong());
    }

    @Test
    void withAzureOffAnAzureVmIsNamedByItsHostIdAsBefore() {
        XpAgentRepository agents = mock(XpAgentRepository.class);
        when(agents.findByCloudAccountId(9L)).thenReturn(List.of(agent(9L, VM)));

        XpHostRow row = rows(service(agents), 9L).get(VM);

        assertEquals(VM, row.name());
        assertNull(row.state());
        assertEquals(Map.of(), row.tags());
    }
}

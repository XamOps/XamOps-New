package com.xammer.cloud.xampulse.service.agent;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.agent.HeartbeatRequest;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class DnsNameRecorderTest {

    private static final Instant NOW = Instant.parse("2026-11-27T06:00:00Z");

    private static HeartbeatRequest.DnsName n(String ip, String name, Long at) {
        return new HeartbeatRequest.DnsName(ip, name, at);
    }

    @Test
    void keepsWellFormedPairsForTheAgentsOwnTenantAndHost() {
        List<List<Object>> rows = DnsNameRecorder.rows(129L, "i-0abc", List.of(
                n("4.150.240.10", "Management.Azure.com.", NOW.getEpochSecond() - 60),
                n("2603:1030:0007:0000:0000:0000:0000:0001", "management.azure.com", NOW.getEpochSecond())), NOW);
        assertEquals(List.of(129L, "i-0abc", "4.150.240.10", "management.azure.com", NOW.minusSeconds(60)), rows.get(0));
        assertEquals("2603:1030:7::1", rows.get(1).get(2), "written the way spans write it");
    }

    @Test
    void dropsWhatIsNotAnAddressAndAName() {
        List<List<Object>> rows = DnsNameRecorder.rows(1L, "i-1", java.util.Arrays.asList(
                null,
                n("api.upwind.io", "api.upwind.io", null),           // not a literal address: never resolved here
                n("999.1.1.1", "x.example.com", null),
                n("fe80::1%eth0", "x.example.com", null),
                n("3.213.224.246", "redis", null),                   // one label: a container name, not an API
                n("3.213.224.246", "246.224.213.3.in-addr.arpa", null),
                n("3.213.224.246", "1.2.3.4", null),
                n("3.213.224.246", "bad name.example.com", null),
                n("3.213.224.246", "x".repeat(64) + ".example.com", null),
                n("3.213.224.246", "api.upwind.io", null),
                n("3.213.224.246", "API.upwind.io", null)),          // the same pair again
                NOW);
        assertEquals(1, rows.size(), String.valueOf(rows));
        assertEquals("api.upwind.io", rows.get(0).get(3));
        assertEquals(NOW, rows.get(0).get(4), "no time: now");
    }

    @Test
    void timesAreClampedAndOneHeartbeatIsCapped() {
        List<List<Object>> rows = DnsNameRecorder.rows(1L, "i-1", List.of(
                n("1.1.1.1", "a.example.com", NOW.getEpochSecond() + 3600),
                n("1.1.1.2", "a.example.com", 0L)), NOW);
        assertEquals(NOW, rows.get(0).get(4), "a clock ahead is not the future");
        assertEquals(NOW.minusSeconds(86_400), rows.get(1).get(4), "at most a day back");
        List<HeartbeatRequest.DnsName> many = new ArrayList<>();
        for (int i = 0; i < 700; i++) {
            many.add(n("10.0." + (i / 250) + "." + (i % 250), "h.example.com", null));
        }
        assertEquals(DnsNameRecorder.MAX_PER_BEAT, DnsNameRecorder.rows(1L, "i-1", many, NOW).size());
    }

    @Test
    void addressesAreParsedNeverLookedUp() {
        assertEquals("::1", DnsNameRecorder.ip("0:0:0:0:0:0:0:1"));
        assertEquals("::", DnsNameRecorder.ip("::"));
        assertEquals("2001:db8:0:1:1:1:1:1", DnsNameRecorder.ip("2001:db8:0:1:1:1:1:1"), "a single zero group stays");
        assertEquals("1.2.3.4", DnsNameRecorder.ip("::ffff:1.2.3.4"));
        assertNull(DnsNameRecorder.ip("localhost"));
        assertNull(DnsNameRecorder.ip("1:2"));
        assertNull(DnsNameRecorder.ip("::g"));
        assertNull(DnsNameRecorder.ip(".:"), "not a literal, and not looked up");
    }

    @Test
    void aFailedWriteNeverFailsTheHeartbeat() throws SQLException {
        ClickHouseWrites writes = mock(ClickHouseWrites.class);
        doThrow(new SQLException("down")).when(writes).insert(any(), anyList(), anyList());
        DnsNameRecorder rec = new DnsNameRecorder(writes, Clock.fixed(NOW, ZoneOffset.UTC));
        XpAgent agent = new XpAgent();
        agent.setCloudAccountId(129L);
        agent.setInstanceId("i-0abc");
        assertEquals(0, rec.record(agent, List.of(n("4.150.240.10", "management.azure.com", null))));
        verify(writes).insert(eq("xp_dns_names"), eq(DnsNameRecorder.COLUMNS), anyList());

        ClickHouseWrites none = mock(ClickHouseWrites.class);
        assertEquals(0, new DnsNameRecorder(none, Clock.fixed(NOW, ZoneOffset.UTC)).record(agent, List.of(n("x", "y", null))));
        verify(none, never()).insert(any(), anyList(), anyList());
    }
}

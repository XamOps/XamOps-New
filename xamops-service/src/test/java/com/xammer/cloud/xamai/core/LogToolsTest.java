package com.xammer.cloud.xamai.core;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.dto.XpLogRow;
import com.xammer.cloud.xampulse.dto.XpLogSearchRequest;
import com.xammer.cloud.xampulse.dto.XpLogSearchResponse;
import com.xammer.cloud.xampulse.dto.XpSeverity;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.query.HostQueryService;
import com.xammer.cloud.xampulse.service.query.LogPatternService;
import com.xammer.cloud.xampulse.service.query.LogQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LogToolsTest {

    private LogQueryService logs;
    private LogTools tools;
    private ClientUserDetails user;
    private CloudAccount account;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> of(T bean) {
        ObjectProvider<T> op = mock(ObjectProvider.class);
        when(op.getIfAvailable()).thenReturn(bean);
        return op;
    }

    @BeforeEach
    void setUp() {
        logs = mock(LogQueryService.class);
        tools = new LogTools(of(logs), of(mock(LogPatternService.class)), of(mock(HostQueryService.class)));
        user = mock(ClientUserDetails.class);
        account = new CloudAccount();
        account.setId(42L);
    }

    @Test
    void searchesAsTheUserWithTheAccountsDbIdNewestFirstAndCapped() {
        XpLogRow row = new XpLogRow("id", Instant.now(), 42L, "eastus", "az-1", "nginx", "file", XpSeverity.ERROR,
                "x".repeat(1000), Map.of(), null, null);
        when(logs.search(eq(user), any())).thenReturn(new XpLogSearchResponse(List.of(row), null, null, 1, true, null));

        Map<String, Object> out = tools.searchLogs(user, account, " severity:>=ERROR ", 30);

        ArgumentCaptor<XpLogSearchRequest> req = ArgumentCaptor.forClass(XpLogSearchRequest.class);
        verify(logs).search(eq(user), req.capture());
        assertEquals(List.of(42L), req.getValue().scope().accountIds());
        assertEquals("severity:>=ERROR", req.getValue().query());
        assertEquals("TS_DESC", req.getValue().sort());
        assertEquals(LogTools.MAX_ROWS, req.getValue().limit());
        assertEquals(Duration.ofMinutes(30), Duration.between(req.getValue().scope().from(), req.getValue().scope().to()));
        assertEquals("severity:>=ERROR", out.get("query"));
        assertEquals(true, out.get("moreLines"));
        @SuppressWarnings("unchecked")
        String body = (String) ((List<Map<String, Object>>) out.get("rows")).get(0).get("body");
        assertTrue(body.length() <= LogTools.MAX_BODY + 3);
    }

    @Test
    void theWindowIsClampedToOneMinuteToOneDay() {
        assertEquals(LogTools.MAX_MINUTES, LogTools.minutes(100_000));
        assertEquals(1, LogTools.minutes(-5));
        assertEquals(LogTools.DEFAULT_MINUTES, LogTools.minutes(null));
        assertEquals(LogTools.DEFAULT_MINUTES, LogTools.minutes("soon"));
        assertEquals(90, LogTools.minutes("90"));
    }

    @Test
    void aBadQueryComesBackAsTextTheModelCanFix() {
        when(logs.search(eq(user), any())).thenThrow(XamPulseException.badFilter("Unknown field 'foo'."));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tools.searchLogs(user, account, "foo:bar", 60));
        assertTrue(e.getMessage().contains("Unknown field"));
    }

    @Test
    void saysSoWhenXamPulseIsOff() {
        LogTools off = new LogTools(of(null), of(null), of(null));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> off.searchLogs(user, account, "x", 60));
        assertTrue(e.getMessage().contains("not enabled"));
        assertThrows(IllegalArgumentException.class, () -> off.listHosts(user, account));
        assertThrows(IllegalArgumentException.class, () -> off.logPatterns(user, account, "", 60));
    }
}

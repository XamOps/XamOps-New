package com.xammer.cloud.xampulse.controller;

import com.xammer.cloud.xampulse.controller.agent.XamPulseAgentController;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.agent.HeartbeatRequest;
import com.xammer.cloud.xampulse.dto.agent.HeartbeatResponse;
import com.xammer.cloud.xampulse.service.agent.AgentEnrollmentService;
import com.xammer.cloud.xampulse.service.agent.AgentSessionService;
import com.xammer.cloud.xampulse.service.agent.DnsNameRecorder;
import com.xammer.cloud.xampulse.service.agent.EnrollmentNonceService;
import com.xammer.cloud.xampulse.service.setup.DesiredStateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The heartbeat carries the DNS answers agent 1.6.0 saw; older agents send none and are unaffected. */
class AgentHeartbeatDnsNamesTest {

    private AgentSessionService sessions;
    private DnsNameRecorder recorder;
    private MockMvc mvc;
    private final XpAgent agent = new XpAgent();

    @BeforeEach
    void setUp() {
        sessions = mock(AgentSessionService.class);
        recorder = mock(DnsNameRecorder.class);
        agent.setCloudAccountId(129L);
        agent.setInstanceId("i-0abc");
        when(sessions.authenticate("tok")).thenReturn(Optional.of(agent));
        mvc = MockMvcBuilders.standaloneSetup(new XamPulseAgentController(mock(EnrollmentNonceService.class), mock(AgentEnrollmentService.class),
                sessions, mock(DesiredStateService.class), recorder)).build();
    }

    private void beat(String json) throws Exception {
        mvc.perform(post("/api/v1/agent/xampulse/heartbeat").header(XamPulseAgentController.TOKEN_HEADER, "tok")
                .contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isOk());
    }

    @Test
    void theNamesAreKeptForTheAgentTheTokenNames() throws Exception {
        when(sessions.heartbeat(eq(agent), any())).thenReturn(new HeartbeatResponse("NONE", 3, null));
        beat("{\"agentVersion\":\"1.6.0\",\"dnsNames\":[{\"ip\":\"4.150.240.10\",\"name\":\"management.azure.com\",\"seenAt\":1795700000}]}");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<HeartbeatRequest.DnsName>> names = ArgumentCaptor.forClass(List.class);
        verify(recorder).record(eq(agent), names.capture());
        assertEquals(List.of(new HeartbeatRequest.DnsName("4.150.240.10", "management.azure.com", 1_795_700_000L)), names.getValue());
    }

    @Test
    void anOlderAgentsHeartbeatStillParsesAndAPausedAgentsNamesAreNotKept() throws Exception {
        ArgumentCaptor<HeartbeatRequest> hb = ArgumentCaptor.forClass(HeartbeatRequest.class);
        when(sessions.heartbeat(eq(agent), hb.capture())).thenReturn(new HeartbeatResponse("NONE", 3, null));
        beat("{\"agentVersion\":\"1.5.0\",\"collectorVersion\":\"0.164.0\",\"uptimeSec\":60,\"queue\":{\"bytes\":0,\"dropped\":0},\"sourcesStatus\":[],\"errors\":[]}");
        assertEquals("1.5.0", hb.getValue().agentVersion());
        assertNull(hb.getValue().dnsNames());
        verify(recorder, never()).record(any(), anyList());

        when(sessions.heartbeat(eq(agent), any())).thenReturn(new HeartbeatResponse("UNINSTALL", 3, null));
        beat("{\"agentVersion\":\"1.6.0\",\"dnsNames\":[{\"ip\":\"4.150.240.10\",\"name\":\"management.azure.com\"}]}");
        verify(recorder, never()).record(any(), anyList());
    }
}

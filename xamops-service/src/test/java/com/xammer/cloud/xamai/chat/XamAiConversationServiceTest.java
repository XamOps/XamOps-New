package com.xammer.cloud.xamai.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xamai.core.XamAiService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XamAiConversationServiceTest {

    private XamaiConversationRepository conversations;
    private XamaiChatTurnRepository turns;
    private XamAiConversationService service;
    private final ClientUserDetails alice = user(7L, 1L);
    private final ClientUserDetails bob = user(7L, 2L);

    private static ClientUserDetails user(Long client, Long id) {
        ClientUserDetails u = mock(ClientUserDetails.class);
        when(u.getClientId()).thenReturn(client);
        when(u.getId()).thenReturn(id);
        return u;
    }

    @BeforeEach
    void setUp() {
        conversations = mock(XamaiConversationRepository.class);
        turns = mock(XamaiChatTurnRepository.class);
        when(turns.save(any())).thenAnswer(inv -> {
            XamaiChatTurn t = inv.getArgument(0);
            t.setId(41L);
            return t;
        });
        service = new XamAiConversationService(conversations, turns, new ObjectMapper(), 90);
    }

    private static XamAiService.AgentAnswer answer(String text) {
        return new XamAiService.AgentAnswer(text, List.of(new XamAiService.AgentStep("get_spend_summary", "{}", "{}", false,
                "Read month-to-date spend", "/cost")), false, false, null, List.of());
    }

    @Test
    void savesANewChatWithTheQuestionAsItsTitleAndTheToolsThatRan() {
        XamAiConversationService.Saved s = service.save(alice, null, "What did prod spend?", "Cost", List.of("111"),
                answer("$10"));

        assertNotNull(s.conversationId());
        assertEquals(41L, s.turnId());
        ArgumentCaptor<XamaiChatTurn> t = ArgumentCaptor.forClass(XamaiChatTurn.class);
        verify(turns).save(t.capture());
        assertEquals("get_spend_summary", t.getValue().getTools());
        assertEquals("111", t.getValue().getAccountIds());
        assertEquals("ANSWERED", t.getValue().getOutcome());
    }

    @Test
    void someoneElsesChatIsNeverOpenedOrContinued() {
        when(conversations.findByIdAndClientIdAndUserId("c1", 7L, 2L)).thenReturn(Optional.empty());

        assertTrue(service.history(bob, "c1").isEmpty());
        assertTrue(service.open(bob, "c1").isEmpty());
        assertFalse(service.delete(bob, "c1"));
        verify(turns, never()).deleteByConversationId(any());
    }

    @Test
    void historyComesFromTheSavedTurnsWithTheirPage() {
        XamaiConversation c = new XamaiConversation();
        c.setId("c1");
        c.setTitle("t");
        c.setUpdatedAt(Instant.now());
        when(conversations.findByIdAndClientIdAndUserId("c1", 7L, 1L)).thenReturn(Optional.of(c));
        XamaiChatTurn t = new XamaiChatTurn();
        t.setQuestion("why paused?");
        t.setPageContext("Autospotting > asg-1");
        t.setAnswer("An operator paused it.");
        t.setOutcome("ANSWERED");
        when(turns.findByConversationIdOrderByIdAsc("c1")).thenReturn(List.of(t));

        List<XamAiService.Turn> h = service.history(alice, "c1").orElseThrow();

        assertEquals(2, h.size());
        assertEquals("Autospotting > asg-1", h.get(0).context());
        assertEquals("assistant", h.get(1).role());
    }

    @Test
    void feedbackAcceptsOnlyUpDownOrNone() {
        assertThrows(IllegalArgumentException.class, () -> service.feedback(alice, 41L, "meh", null));
        when(turns.findByIdAndClientIdAndUserId(41L, 7L, 1L)).thenReturn(Optional.of(new XamaiChatTurn()));
        assertTrue(service.feedback(alice, 41L, "down", "wrong month"));
        assertFalse(service.feedback(bob, 41L, "up", null));
    }
}

package com.xammer.mediaops.config;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.mediaops.domain.TranscodeJob;
import com.xammer.mediaops.repository.TranscodeJobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** MO-TR-12 / MO-TR-11: STOMP subscriptions are scoped to the caller's client. */
class MediaOpsStompAuthorizationInterceptorTest {

    private TranscodeJobRepository jobRepo;
    private MediaOpsStompAuthorizationInterceptor interceptor;
    private final MessageChannel channel = mock(MessageChannel.class);

    @BeforeEach
    void setUp() {
        jobRepo = mock(TranscodeJobRepository.class);
        when(jobRepo.findByIdAndClientId(anyLong(), anyLong())).thenReturn(Optional.empty());
        interceptor = new MediaOpsStompAuthorizationInterceptor(jobRepo);
    }

    private static Message<byte[]> frame(StompCommand command, String destination, Long clientId) {
        StompHeaderAccessor a = StompHeaderAccessor.create(command);
        a.setDestination(destination);
        a.setSubscriptionId("sub-0");
        a.setSessionId("s-1");
        if (clientId != null) {
            ClientUserDetails u = new ClientUserDetails("u@example.com", "pw", List.of(), clientId, 9L, "t");
            a.setUser(new UsernamePasswordAuthenticationToken(u, null, List.of()));
        }
        a.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], a.getMessageHeaders());
    }

    private static String destinationOf(Message<?> m) {
        return StompHeaderAccessor.wrap(m).getDestination();
    }

    @Test
    void ownJobIsAllowedAndAnotherClientsJobIsDropped() {
        when(jobRepo.findByIdAndClientId(3L, 1L)).thenReturn(Optional.of(new TranscodeJob()));
        assertNotNull(interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/media-ops/jobs/3", 1L), channel));
        assertNull(interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/media-ops/jobs/4", 1L), channel));
        assertNull(interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/media-ops/jobs/x", 1L), channel));
    }

    @Test
    void notificationsAreLimitedToTheCallersClient() {
        assertNotNull(interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/media-ops/notifications/1", 1L), channel));
        assertNull(interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/media-ops/notifications/2", 1L), channel));
    }

    @Test
    void userNotificationSubscriptionIsMappedToTheCallersClientTopic() {
        Message<?> out = interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/user/topic/media-ops/notifications", 7L), channel);
        assertNotNull(out);
        assertEquals("/topic/media-ops/notifications/7", destinationOf(out));
    }

    @Test
    void unauthenticatedSubscribeAndClientSendToTopicsAreDropped() {
        assertNull(interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/topic/media-ops/jobs/3", null), channel));
        assertNull(interceptor.preSend(frame(StompCommand.SEND, "/topic/media-ops/jobs/3", 1L), channel));
    }
}

package com.xammer.mediaops.config;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.mediaops.repository.TranscodeJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.security.Principal;

/**
 * Tenant checks for the MediaOps STOMP channel.
 *
 * <p>{@code /media-ops-ws/**} is permitAll for the SockJS handshake, and the simple broker
 * delivers any {@code /topic} destination to anyone who names it. So any user could watch
 * another client's job progress by subscribing to its job id, read another client's
 * notifications by subscribing to its client id, or SEND forged updates into those topics.
 *
 * <ul>
 *   <li>{@code /topic/media-ops/jobs/{id}}: only when the job belongs to the caller's client.</li>
 *   <li>{@code /topic/media-ops/notifications/{clientId}}: only the caller's own client.</li>
 *   <li>{@code /user/topic/media-ops/notifications}, which the frontend subscribes to because
 *       it does not know its client id, is mapped to the caller's own client topic. The server
 *       publishes per client, so that subscription previously received nothing.</li>
 *   <li>Client SENDs to {@code /topic} are dropped: only the server publishes there.</li>
 * </ul>
 *
 * A refused frame is dropped (null) rather than failing the connection, so the caller's own
 * subscriptions on the same socket keep working.
 */
@Component
public class MediaOpsStompAuthorizationInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(MediaOpsStompAuthorizationInterceptor.class);

    static final String JOBS = "/topic/media-ops/jobs/";
    static final String NOTIFICATIONS = "/topic/media-ops/notifications/";
    static final String USER_NOTIFICATIONS = "/user/topic/media-ops/notifications";

    private final TranscodeJobRepository jobRepo;

    public MediaOpsStompAuthorizationInterceptor(TranscodeJobRepository jobRepo) {
        this.jobRepo = jobRepo;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) return message;
        String destination = accessor.getDestination();

        if (accessor.getCommand() == StompCommand.SEND) {
            if (destination != null && destination.startsWith("/topic")) {
                log.warn("[MediaOps WS] Dropped client SEND to {}", destination);
                return null;
            }
            return message;
        }
        if (accessor.getCommand() != StompCommand.SUBSCRIBE || destination == null) return message;

        Long clientId = clientId(accessor.getUser());
        if (clientId == null) {
            log.warn("[MediaOps WS] Dropped unauthenticated SUBSCRIBE to {}", destination);
            return null;
        }
        if (destination.equals(USER_NOTIFICATIONS)) {
            accessor.setDestination(NOTIFICATIONS + clientId);
            return message;
        }
        if (destination.startsWith(NOTIFICATIONS)) {
            return (NOTIFICATIONS + clientId).equals(destination) ? message : refuse(destination, clientId);
        }
        if (destination.startsWith(JOBS)) {
            Long jobId = parseId(destination.substring(JOBS.length()));
            return jobId != null && jobRepo.findByIdAndClientId(jobId, clientId).isPresent()
                    ? message : refuse(destination, clientId);
        }
        if (destination.startsWith("/topic")) {
            // No other server topics exist; an unknown one is refused rather than left open.
            return refuse(destination, clientId);
        }
        return message;
    }

    private static Message<?> refuse(String destination, Long clientId) {
        log.warn("[MediaOps WS] Refused SUBSCRIBE to {} for client {}", destination, clientId);
        return null;
    }

    static Long clientId(Principal user) {
        if (user instanceof Authentication auth && auth.isAuthenticated()
                && auth.getPrincipal() instanceof ClientUserDetails u) {
            return u.getClientId();
        }
        return null;
    }

    private static Long parseId(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

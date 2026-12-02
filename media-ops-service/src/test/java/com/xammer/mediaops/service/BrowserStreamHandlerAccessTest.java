package com.xammer.mediaops.service;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.mediaops.domain.MediaStream;
import com.xammer.mediaops.repository.MediaStreamRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MO-LS-6: the browser-stream socket is permitAll for the upgrade, so the handler itself must
 * refuse path-like keys, unknown keys and other clients' streams before touching disk or FFmpeg.
 */
class BrowserStreamHandlerAccessTest {

    @TempDir Path tmp;
    private MediaStreamRepository repo;
    private BrowserStreamHandler handler;

    @BeforeEach
    void setUp() {
        repo = mock(MediaStreamRepository.class);
        handler = new BrowserStreamHandler(repo);
        ReflectionTestUtils.setField(handler, "baseStorageDir", tmp.toString());
        // Never reached in these tests; a bogus binary makes an accidental start fail loudly.
        ReflectionTestUtils.setField(handler, "ffmpegPath", "definitely-not-ffmpeg");
        when(repo.findByStreamKey(anyString())).thenReturn(Optional.empty());
    }

    private static WebSocketSession socket(String path, Long clientId) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn("ws-1");
        when(s.getUri()).thenReturn(URI.create("ws://host" + path));
        when(s.getAttributes()).thenReturn(new HashMap<>());
        if (clientId != null) {
            ClientUserDetails u = new ClientUserDetails("u@example.com", "pw", List.of(),
                    clientId, 9L, "tenant");
            when(s.getPrincipal()).thenReturn(
                    new UsernamePasswordAuthenticationToken(u, null, List.of()));
        }
        return s;
    }

    private void stream(String key, Long clientId) {
        MediaStream m = new MediaStream();
        m.setStreamKey(key);
        m.setClientId(clientId);
        when(repo.findByStreamKey(key)).thenReturn(Optional.of(m));
    }

    @Test
    void pathTraversalKeyIsRejectedBeforeAnythingIsWritten() throws Exception {
        // Key "..": streams/.. is the storage root, where index.m3u8 would have been written.
        WebSocketSession s = socket("/browser-stream/..", 1L);
        handler.afterConnectionEstablished(s);
        verify(s).close(CloseStatus.BAD_DATA);
        assertFalse(Files.exists(tmp.resolve("streams")));
    }

    @Test
    void unknownKeyIsRefused() throws Exception {
        WebSocketSession s = socket("/browser-stream/sk_live_000000000000", 1L);
        handler.afterConnectionEstablished(s);
        verify(s).close(CloseStatus.POLICY_VIOLATION);
        assertFalse(Files.exists(tmp.resolve("streams")));
    }

    @Test
    void anotherClientsStreamIsRefusedAndNotMarkedLive() throws Exception {
        stream("sk_live_abcdef123456", 2L);
        WebSocketSession s = socket("/browser-stream/sk_live_abcdef123456", 1L);
        handler.afterConnectionEstablished(s);
        verify(s).close(CloseStatus.POLICY_VIOLATION);
        verify(repo, never()).save(org.mockito.ArgumentMatchers.any());
        assertFalse(Files.exists(tmp.resolve("streams")));
    }

    @Test
    void unauthenticatedConnectionIsRefused() throws Exception {
        stream("sk_live_abcdef123456", 1L);
        WebSocketSession s = socket("/browser-stream/sk_live_abcdef123456", null);
        handler.afterConnectionEstablished(s);
        verify(s).close(CloseStatus.POLICY_VIOLATION);
    }
}

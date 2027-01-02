package com.xammer.cloud.exception;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerServerErrorTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void serverErrorBodyIsGenericWithCorrelationIdThatIsLoggedWithTheException() {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/xamops/things");
            ResponseEntity<?> response = handler.globalExceptionHandler(
                    new RuntimeException("jdbc:postgresql://db-internal:5432 password=hunter2"), request);

            assertEquals(500, response.getStatusCode().value());
            Map<?, ?> body = (Map<?, ?>) response.getBody();
            String id = (String) body.get("correlationId");
            assertNotNull(id);
            assertFalse(body.toString().contains("hunter2"));
            assertFalse(body.toString().contains("jdbc:"));
            assertTrue(((String) body.get("message")).startsWith("An unexpected error occurred"));
            assertTrue(body.containsKey("timestamp"));

            ILoggingEvent event = logs.list.stream()
                    .filter(e -> e.getFormattedMessage().contains(id)).findFirst().orElseThrow();
            assertNotNull(event.getThrowableProxy());
            assertEquals("java.lang.RuntimeException", event.getThrowableProxy().getClassName());
        } finally {
            logger.detachAppender(logs);
        }
    }

    @Test
    void clientErrorBodiesAreUnchanged() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/x");

        ResponseEntity<?> bad = handler.handleIllegalArgumentException(new IllegalArgumentException("Bad id: 7"), request);
        assertEquals(400, bad.getStatusCode().value());
        Map<?, ?> b = (Map<?, ?>) bad.getBody();
        assertEquals("Bad id: 7", b.get("message"));
        assertEquals(2, b.size());

        ResponseEntity<?> denied = handler.handleAccessDeniedException(new AccessDeniedException("x"), request);
        assertEquals(403, denied.getStatusCode().value());
        Map<?, ?> d = (Map<?, ?>) denied.getBody();
        assertEquals("Access is denied", d.get("message"));
        assertEquals(2, d.size());
    }
}

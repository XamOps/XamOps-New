package com.xammer.cloud.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.repository.ClientRepository;
import com.xammer.cloud.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DataInitializerSuperAdminTest {

    private static final String SECRET = "Env-Supplied-Secret-1";

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final DataInitializer init = new DataInitializer(mock(ClientRepository.class), users, encoder);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(DataInitializer.class);

    @BeforeEach
    void setUp() {
        logs.start();
        logger.addAppender(logs);
        when(encoder.encode(any())).thenAnswer(i -> "ENC(" + i.getArgument(0) + ")");
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
    }

    private String allLogs() {
        StringBuilder sb = new StringBuilder();
        logs.list.forEach(e -> sb.append(e.getFormattedMessage()).append('\n'));
        return sb.toString();
    }

    @Test
    void existingSuperAdminIsNeverTouched() {
        when(users.findByUsername("superadmin")).thenReturn(Optional.of(new User()));
        ReflectionTestUtils.setField(init, "initialSuperAdminPassword", SECRET);

        init.createSuperAdminIfMissing(new Client("c"));

        verify(users, never()).save(any());
        verifyNoInteractions(encoder);
    }

    @Test
    void unsetPasswordCreatesNoAccountAndLogsOnlyAWarning() {
        when(users.findByUsername("superadmin")).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(init, "initialSuperAdminPassword", "");

        init.createSuperAdminIfMissing(new Client("c"));

        verify(users, never()).save(any());
        assertTrue(logs.list.stream().anyMatch(e -> e.getLevel().toString().equals("WARN")));
        assertFalse(allLogs().contains("SuperAdmin@123"));
    }

    @Test
    void configuredPasswordCreatesAccountWithoutLoggingIt() {
        when(users.findByUsername("superadmin")).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(init, "initialSuperAdminPassword", SECRET);

        init.createSuperAdminIfMissing(new Client("c"));

        var cap = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(users).save(cap.capture());
        assertEquals("ENC(" + SECRET + ")", cap.getValue().getPassword());
        assertEquals("ROLE_SUPER_ADMIN", cap.getValue().getRole());
        assertFalse(allLogs().contains(SECRET));
        assertFalse(allLogs().contains("SuperAdmin@123"));
    }
}

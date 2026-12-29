package com.xammer.cloud.xampulse.service.alert;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.DeliveryErrors;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import com.xammer.cloud.xampulse.service.alert.channel.OutboundHttp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NotificationDispatcherTest {
    private static final String URL_A = "https://hooks.slack.com/services/A";
    private static final String URL_B = "https://hooks.slack.com/services/B";

    /** Runs tasks inline (unless paused) and records each requested delay. */
    private final List<Long> delays = new ArrayList<>();
    private final List<Runnable> held = new ArrayList<>();
    private boolean runInline = true;
    private final NotificationDispatcher dispatcher = new NotificationDispatcher((task, delay) -> {
        delays.add(delay);
        if (runInline) {
            task.run();
        } else {
            held.add(task);
        }
    }, () -> 1_000_000L);

    private Logger logger;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void captureLogs() {
        logger = (Logger) LoggerFactory.getLogger(NotificationDispatcher.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(logs);
    }

    /** Answers each send with the next scripted response (or exception), checked the way the real channels do. */
    private static final class Fake implements NotificationChannel {
        final String kind;
        final Deque<Object> answers = new ArrayDeque<>();
        int attempts;

        Fake(String kind, Object... answers) {
            this.kind = kind;
            this.answers.addAll(List.of(answers));
        }

        @Override public String kind() { return kind; }

        @Override public void send(ChannelConfig config, Notification n) throws Exception {
            attempts++;
            Object a = answers.isEmpty() ? ok() : answers.poll();
            if (a instanceof Exception e) {
                throw e;
            }
            DeliveryErrors.check(kind, (OutboundHttp.Response) a);
        }
    }

    private static OutboundHttp.Response ok() {
        return new OutboundHttp.Response(200, null, "ok");
    }

    private static OutboundHttp.Response status(int code, Duration retryAfter, String body) {
        return new OutboundHttp.Response(code, retryAfter, body);
    }

    private static Notification n() {
        return new Notification("FIRED", "High CPU", "text", "HIGH", 7L, "i-1", 1L, "/xampulse/alerts?incident=1", Instant.EPOCH);
    }

    private boolean submit(NotificationChannel sender, String url) {
        return dispatcher.submit(sender, new ChannelConfig(null, url), n(), 3L, "rule=5");
    }

    private List<String> failureLines() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void spacesSendsPerDestination() {
        Fake slack = new Fake("SLACK");
        assertTrue(submit(slack, URL_A));
        assertTrue(submit(slack, URL_A));
        assertTrue(submit(slack, URL_B));
        assertEquals(List.of(0L, 1000L, 0L), delays, "one URL spaced 1 s; another URL is its own bucket");

        delays.clear();
        Fake teams = new Fake("TEAMS");
        submit(teams, "https://x.environment.api.powerplatform.com/w");
        submit(teams, "https://x.environment.api.powerplatform.com/w");
        assertEquals(List.of(0L, 250L), delays);

        delays.clear();
        Fake google = new Fake("GOOGLE_CHAT");
        submit(google, "https://chat.googleapis.com/v1/spaces/S/messages?key=k&token=t");
        submit(google, "https://chat.googleapis.com/v1/spaces/S/messages?key=k&token=t");
        assertEquals(List.of(0L, 1000L), delays);

        delays.clear();
        Fake hook = new Fake("WEBHOOK");
        submit(hook, "https://hooks.example.com/x");
        submit(hook, "https://hooks.example.com/x");
        assertEquals(List.of(0L, 0L), delays, "generic webhooks are not spaced");
        assertTrue(failureLines().isEmpty());
    }

    @Test
    void a429IsRetriedAfterItsRetryAfter() {
        Fake slack = new Fake("SLACK", status(429, Duration.ofSeconds(3), ""), ok());
        submit(slack, URL_A);
        assertEquals(2, slack.attempts);
        assertEquals(List.of(0L, 3000L), delays);
        assertTrue(failureLines().isEmpty());
    }

    @Test
    void a5xxIsRetriedTwiceWithBackoff() {
        Fake teams = new Fake("TEAMS", status(503, null, ""), status(503, null, ""), ok());
        submit(teams, "https://x.environment.api.powerplatform.com/w");
        assertEquals(3, teams.attempts);
        assertEquals(List.of(0L, 1000L, 2000L), delays);
        assertTrue(failureLines().isEmpty());
    }

    @Test
    void givesUpAfterTwoRetries() {
        Fake hook = new Fake("WEBHOOK", status(503, null, ""), status(502, null, ""), status(500, null, ""), ok());
        submit(hook, "https://hooks.example.com/x");
        assertEquals(3, hook.attempts);
        assertEquals(List.of("XamPulse notification failed rule=5 channel=3 reason=HTTP_5XX"), failureLines());
    }

    @Test
    void aLongRetryAfterGivesUp() {
        Fake slack = new Fake("SLACK", status(429, Duration.ofSeconds(120), ""), ok());
        submit(slack, URL_A);
        assertEquals(1, slack.attempts);
        assertEquals(List.of("XamPulse notification failed rule=5 channel=3 reason=RATE_LIMITED"), failureLines());
    }

    @Test
    void finalAnswersAreNotRetried() {
        Fake slack = new Fake("SLACK", status(410, null, "channel_is_archived"));
        Fake teams = new Fake("TEAMS", status(400, null, "bad card"));
        Fake google = new Fake("GOOGLE_CHAT", status(403, null, "{}"));
        Fake broken = new Fake("WEBHOOK", new IOException("refused"));
        submit(slack, URL_A);
        submit(teams, "https://x.environment.api.powerplatform.com/w");
        submit(google, "https://chat.googleapis.com/v1/spaces/S/messages?key=k&token=t");
        submit(broken, "https://hooks.example.com/x");
        assertEquals(1, slack.attempts);
        assertEquals(1, teams.attempts);
        assertEquals(1, google.attempts);
        assertEquals(1, broken.attempts);
        assertEquals(List.of(
                "XamPulse notification failed rule=5 channel=3 reason=SLACK_channel_is_archived",
                "XamPulse notification failed rule=5 channel=3 reason=HTTP_400",
                "XamPulse notification failed rule=5 channel=3 reason=HTTP_403",
                "XamPulse notification failed rule=5 channel=3 reason=IOException"), failureLines());
        assertTrue(failureLines().stream().noneMatch(l -> l.contains("hooks.") || l.contains("High CPU")));
    }

    @Test
    void dropsSendsOverTheQueueCap() {
        runInline = false;
        Fake hook = new Fake("WEBHOOK");
        for (int i = 0; i < NotificationDispatcher.MAX_PENDING; i++) {
            assertTrue(submit(hook, "https://hooks.example.com/" + i));
        }
        assertFalse(submit(hook, "https://hooks.example.com/over"));
        assertEquals(List.of("XamPulse notification failed rule=5 channel=3 reason=QUEUE_FULL"), failureLines());

        held.remove(0).run();
        assertTrue(submit(hook, "https://hooks.example.com/again"), "a finished send frees a slot");
    }

    @Test
    void shutdownLogsAndFailsEveryQueuedSend() {
        runInline = false;
        Fake hook = new Fake("WEBHOOK");
        assertTrue(submit(hook, "https://hooks.example.com/1"));
        assertTrue(submit(hook, "https://hooks.example.com/2"));
        dispatcher.shutdown();
        assertEquals(List.of(
                "XamPulse notification dispatcher shut down with 2 queued sends dropped",
                "XamPulse notification failed rule=5 channel=3 reason=SHUTDOWN",
                "XamPulse notification failed rule=5 channel=3 reason=SHUTDOWN"), failureLines());
        held.forEach(Runnable::run);
        assertEquals(0, hook.attempts, "a dropped send never goes out late");
        assertEquals(3, failureLines().size());
    }

    @Test
    void shutdownWithNothingQueuedLogsNothing() {
        dispatcher.shutdown();
        assertTrue(failureLines().isEmpty());
    }

    @Test
    void shutdownStopsTheDispatcher() {
        assertFalse(dispatcher.isShutdown());
        dispatcher.shutdown();
        assertTrue(dispatcher.isShutdown());
        assertFalse(submit(new Fake("SLACK"), URL_A));

        NotificationDispatcher real = new NotificationDispatcher();
        real.shutdown();
        assertTrue(real.isShutdown());
    }
}

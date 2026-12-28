package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpIncidentRepository;
import com.xammer.cloud.xampulse.service.alert.channel.GoogleChatChannel;
import com.xammer.cloud.xampulse.service.alert.channel.OutboundHttp;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Builds the chat-connector beans the way the application does: XamPulse on or off, and two ObjectMapper beans
 * ("objectMapper" and "redisObjectMapper"), the setup that once stopped UAT from starting.
 */
class ChatConnectorsWiringTest {
    private ApplicationContextRunner runner(boolean enabled) {
        return new ApplicationContextRunner()
                .withPropertyValues("xampulse.enabled=" + enabled)
                .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean(XpIncidentRepository.class, () -> mock(XpIncidentRepository.class))
                .withBean(XpAlertRuleRepository.class, () -> mock(XpAlertRuleRepository.class))
                .withBean(SilenceService.class, () -> mock(SilenceService.class))
                .withBean(ChannelService.class, () -> mock(ChannelService.class))
                .withBean(IncidentService.class, () -> mock(IncidentService.class))
                .withUserConfiguration(OutboundUrlGuard.class, OutboundHttp.class, GoogleChatChannel.class,
                        NotificationRouter.class, NotificationDispatcher.class, IncidentStateNotifier.class);
    }

    @Test
    void startsWithTwoObjectMappersAndShutsTheDispatcherDown() {
        AtomicReference<NotificationDispatcher> dispatcher = new AtomicReference<>();
        runner(true).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasBean("xpGoogleChatChannel").hasBean("xpNotificationDispatcher").hasBean("xpIncidentStateNotifier");
            NotificationDispatcher d = ctx.getBean(NotificationDispatcher.class);
            assertThat(ReflectionTestUtils.getField(ctx.getBean(NotificationRouter.class), "dispatcher")).isSameAs(d);
            assertThat(d.isShutdown()).isFalse();
            dispatcher.set(d);
        });
        assertThat(dispatcher.get().isShutdown()).isTrue();
    }

    @Test
    void xamPulseOffLeavesTheNewBeansOut() {
        runner(false).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean("xpGoogleChatChannel").doesNotHaveBean("xpNotificationDispatcher")
                    .doesNotHaveBean("xpIncidentStateNotifier");
            assertThat(ReflectionTestUtils.getField(ctx.getBean(NotificationRouter.class), "dispatcher")).isNull();
        });
    }
}

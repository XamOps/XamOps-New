package com.xammer.cloud.xamai.chat;

import com.xammer.cloud.config.multitenancy.ImpersonationContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.CompositeTaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Thread pools for XamAI chat. Every task carries the submitting request's tenant, MDC, cost-source preference
 * (the shared {@code tenantTaskDecorator}), security context and impersonated user, so a tool run off the request
 * thread reads exactly what it would read on it.
 *
 * <ul>
 *   <li>{@code xamaiChatExecutor} runs streamed answers. Its size is the most answers one instance runs at once
 *       ({@code xamai.limits.concurrent-total}); beyond that a question is refused as busy, not queued.</li>
 *   <li>{@code xamaiToolExecutor} runs one turn's tool calls side by side. A separate pool, so answers waiting on their
 *       tools can never take every thread their tools need.</li>
 * </ul>
 */
@Configuration
public class XamAiExecutorConfig {

    @Bean(name = "xamaiChatExecutor", destroyMethod = "shutdown")
    public ExecutorService xamaiChatExecutor(@Qualifier("tenantTaskDecorator") TaskDecorator tenantTaskDecorator,
                                             @Value("${xamai.limits.concurrent-total:20}") int total) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(Math.max(1, Math.min(4, total)));
        ex.setMaxPoolSize(Math.max(1, total));
        ex.setQueueCapacity(0);
        ex.setThreadNamePrefix("xamai-chat-");
        ex.setTaskDecorator(decorator(tenantTaskDecorator));
        ex.initialize();
        return ex.getThreadPoolExecutor();
    }

    @Bean(name = "xamaiToolExecutor", destroyMethod = "shutdown")
    public ExecutorService xamaiToolExecutor(@Qualifier("tenantTaskDecorator") TaskDecorator tenantTaskDecorator) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(8);
        ex.setMaxPoolSize(32);
        ex.setQueueCapacity(64);
        ex.setThreadNamePrefix("xamai-tool-");
        ex.setTaskDecorator(decorator(tenantTaskDecorator));
        ex.initialize();
        return ex.getThreadPoolExecutor();
    }

    static TaskDecorator decorator(TaskDecorator tenantTaskDecorator) {
        TaskDecorator security = runnable -> {
            Runnable withSecurity = DelegatingSecurityContextRunnable.create(runnable, null);
            Long impersonated = ImpersonationContext.getImpersonatedUserId();
            return () -> {
                ImpersonationContext.setImpersonatedUserId(impersonated);
                try {
                    withSecurity.run();
                } finally {
                    ImpersonationContext.clear();
                }
            };
        };
        return new CompositeTaskDecorator(List.of(tenantTaskDecorator, security));
    }
}

package com.xammer.cloud.autospotting.pg;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.config.multitenancy.TenantContext;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.autospotting.aws.connection.AsConnectionHealthJob;
import com.xammer.cloud.service.autospotting.aws.connection.AsConnectionProperties;
import com.xammer.cloud.service.autospotting.aws.connection.AsConnectionService;
import com.xammer.cloud.service.autospotting.core.JobRunner;
import com.xammer.cloud.service.autospotting.core.lease.LeaseHandle;
import com.xammer.cloud.service.autospotting.core.lease.LeaseProperties;
import com.xammer.cloud.service.autospotting.core.lease.LeaseService;
import com.xammer.cloud.service.autospotting.obs.AutoSpottingMetrics;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The {@code as-connection-health} job through the real job lease on PostgreSQL (design 12): a held lease keeps the
 * pass from running, a free lease runs it once with the tenant set and the batch bound.
 */
@Tag("containers")
class AsConnectionHealthJobIT {
    private static AnnotationConfigApplicationContext contextFor(PgHarness.Database db) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        DataSource dataSource = new DriverManagerDataSource(db.jdbcUrl(), db.username(), db.password());
        ctx.getBeanFactory().registerSingleton("dataSource", dataSource);
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("health-it", Map.of()));
        ctx.register(LeaseConcurrencyIT.LeaseBeans.class);
        ctx.refresh();
        return ctx;
    }

    @Test
    void aHeldLeaseSkipsThePassAndAFreeLeaseRunsItOnceWithTenantAndBatch() throws Exception {
        try (PgHarness.Database db = PgHarness.emptySchema(); AnnotationConfigApplicationContext ctx = contextFor(db)) {
            LeaseService leases = ctx.getBean(LeaseService.class);
            LeaseProperties leaseProps = ctx.getBean(LeaseProperties.class);
            ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
            executor.setCorePoolSize(1);
            executor.setMaxPoolSize(1);
            executor.setQueueCapacity(4);
            executor.initialize();
            try {
                JobRunner runner = new JobRunner(executor, leases, leaseProps, ctx.getBean(AutoSpottingMetrics.class),
                        true);
                AsConnectionService service = mock(AsConnectionService.class);
                AtomicReference<String> tenant = new AtomicReference<>();
                CountDownLatch ran = new CountDownLatch(1);
                when(service.runHealthPass(any(), anyInt())).thenAnswer(inv -> {
                    tenant.set(TenantContext.getCurrentTenant());
                    ran.countDown();
                    return 1;
                });
                SchedulingEnvironmentConfig environment = mock(SchedulingEnvironmentConfig.class);
                when(environment.getCurrentTenantId()).thenReturn("public");
                AsConnectionHealthJob job = new AsConnectionHealthJob(service,
                        new AsConnectionProperties(true, "*", "https://b.s3.ap-south-1.amazonaws.com/o.yml",
                                "https://b.s3.ap-south-1.amazonaws.com/n.yaml", "ap-south-1",
                                "arn:aws:iam::999999999999:role/xamops-backend", "XamOpsAutoSpottingRole", "", "",
                                Duration.ofHours(24), Duration.ofDays(7), Duration.ofDays(30), Duration.ofSeconds(10),
                                3, 3),
                        mock(CloudAccountRepository.class), environment, runner, leaseProps);

                Optional<LeaseHandle> other = leases.acquireJob(AsConnectionHealthJob.JOB, Duration.ofMinutes(5),
                        Duration.ofSeconds(30));
                assertThat(other).isPresent();
                job.scheduledTick();
                assertThat(ran.await(1500, TimeUnit.MILLISECONDS)).isFalse();
                verify(service, never()).runHealthPass(any(), anyInt());

                leases.releaseJob(other.get(), Duration.ZERO, null);
                job.scheduledTick();
                assertThat(ran.await(10, TimeUnit.SECONDS)).isTrue();
                verify(service, timeout(5000)).runHealthPass(any(), org.mockito.ArgumentMatchers.eq(50));
                assertThat(tenant.get()).isEqualTo("public");
            } finally {
                executor.shutdown();
            }
        }
    }
}

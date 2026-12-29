package com.xammer.cloud.service.autospotting.aws.connection;

import com.xammer.cloud.config.SchedulingEnvironmentConfig;
import com.xammer.cloud.config.multitenancy.TenantContext;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.autospotting.core.JobRunner;
import com.xammer.cloud.service.autospotting.core.lease.LeaseProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * The {@code as-connection-health} job (design 5.6, amended by section 17 OQ-23): every 6 hours, under the job
 * lease, re-probe the CONNECTED, STACK_UNREADABLE and ROLE_MISSING connections (at most {@value #BATCH} per run,
 * oldest probe first), move unused expired links to DISCONNECTED, and let a role that stayed missing past its grace
 * period expire. It never deletes a row. It does nothing while the feature flag is off.
 */
@Component
public class AsConnectionHealthJob {
    private static final Logger log = LoggerFactory.getLogger(AsConnectionHealthJob.class);
    public static final String JOB = "as-connection-health";
    static final int BATCH = 50;

    private final AsConnectionService service;
    private final AsConnectionProperties properties;
    private final CloudAccountRepository accounts;
    private final SchedulingEnvironmentConfig environment;
    private final JobRunner jobRunner;
    private final LeaseProperties leaseProperties;

    public AsConnectionHealthJob(AsConnectionService service, AsConnectionProperties properties,
                                 CloudAccountRepository accounts, SchedulingEnvironmentConfig environment,
                                 JobRunner jobRunner, LeaseProperties leaseProperties) {
        this.service = service;
        this.properties = properties;
        this.accounts = accounts;
        this.environment = environment;
        this.jobRunner = jobRunner;
        this.leaseProperties = leaseProperties;
    }

    @Scheduled(scheduler = "spotTaskScheduler",
            fixedDelayString = "${autospotting.only.health-interval-ms:21600000}",
            initialDelayString = "${autospotting.only.health-initial-delay-ms:900000}")
    public void scheduledTick() {
        jobRunner.runLeased(JOB, null, leaseProperties.reconcilerTtl(), leaseProperties.reconcilerHeartbeat(),
                Duration.ZERO, this::runOnce);
    }

    /** One pass; public for the tests. Returns how many connections were handled. */
    public int runOnce() {
        // Hide-only flag: existing connections are still probed with the flag off (the pass has nothing to do
        // when there are none).
        TenantContext.setCurrentTenant(environment.getCurrentTenantId());
        try {
            return service.runHealthPass(accounts::findAllById, BATCH);
        } catch (RuntimeException e) {
            log.warn("AutoSpotting-only health pass failed ({})", e.getClass().getSimpleName());
            return 0;
        } finally {
            TenantContext.clear();
        }
    }
}

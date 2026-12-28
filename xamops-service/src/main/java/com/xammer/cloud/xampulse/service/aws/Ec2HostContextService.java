package com.xammer.cloud.xampulse.service.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.dto.XpEc2Facts;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.alert.AlertValueText;
import com.xammer.cloud.xampulse.service.alert.HostNames;
import com.xammer.cloud.xampulse.service.alert.IncidentHostLifecycleJob;
import com.xammer.cloud.xampulse.service.alert.IncidentService;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.ec2.model.DescribeInstanceStatusRequest;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.InstanceStatus;
import software.amazon.awssdk.services.ec2.model.InstanceStatusDetails;
import software.amazon.awssdk.services.ec2.model.InstanceStatusEvent;
import software.amazon.awssdk.services.ec2.model.InstanceStatusSummary;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Says why a host went silent: when a "Host down or unreachable" incident opens or joins for an EC2 instance, reads
 * DescribeInstances and (for a running instance) DescribeInstanceStatus with IncludeAllInstances, both free EC2 API
 * calls and never CloudWatch, under the incident's own account role, and records the answer on the incident as a
 * CONTEXT timeline event. Later host-down text on that incident carries the same sentence ({@link #knownSentence}).
 *
 * <p>Never in the incident's way: the read runs on a small pool after the incident is written, and whatever happens
 * there (slow, AccessDenied, throttled, unknown region) changes nothing about the incident, its severity, grouping,
 * email or recovery. At most once per instance per incident, and EC2 is not asked again about the same instance
 * within {@link #THROTTLE}. No polling: only the host-down path and XamAI's read-only tool call it. Azure hosts and
 * non-AWS accounts are left alone.
 */
@Service("xpEc2HostContextService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class Ec2HostContextService {

    private static final Logger log = LoggerFactory.getLogger(Ec2HostContextService.class);
    /** The same instance is not read from EC2 again within this, whichever incident asks. */
    static final Duration THROTTLE = Duration.ofMinutes(10);
    /** How long the per-incident bookkeeping is kept in memory. */
    static final Duration REMEMBER = Duration.ofDays(1);
    private static final Pattern EC2_INSTANCE = Pattern.compile("^i-[0-9a-f]{8,17}$");

    private final AwsClientProvider aws;
    private final Ec2FactsService ec2Facts;
    private final CloudAccountRepository accounts;
    private final IncidentService incidents;
    private final Clock clock;
    private final ThreadPoolExecutor pool;
    private Executor executor;
    /** account|instance -> the last read; reused within {@link #THROTTLE}. */
    private final Map<String, Ec2HostContext> reads = new ConcurrentHashMap<>();
    /** account|incident|instance -> when it was asked; the once-per-instance-per-incident guard. */
    private final Map<String, Instant> requested = new ConcurrentHashMap<>();
    /** account|incident|instance -> the alert-text sentence, once read. */
    private final Map<String, String> sentences = new ConcurrentHashMap<>();

    @Autowired
    public Ec2HostContextService(AwsClientProvider aws, Ec2FactsService ec2Facts, CloudAccountRepository accounts,
                                 IncidentService incidents) {
        this(aws, ec2Facts, accounts, incidents, Clock.systemUTC());
    }

    Ec2HostContextService(AwsClientProvider aws, Ec2FactsService ec2Facts, CloudAccountRepository accounts,
                          IncidentService incidents, Clock clock) {
        this.aws = aws;
        this.ec2Facts = ec2Facts;
        this.accounts = accounts;
        this.incidents = incidents;
        this.clock = clock;
        this.pool = new ThreadPoolExecutor(1, 2, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(200), r -> {
            Thread t = new Thread(r, "xp-ec2-context");
            t.setDaemon(true);
            return t;
        });
        this.executor = pool;
    }

    /** The host's EC2 Name tag for the event text; the instance id alone without it. */
    private HostNames hostNames;

    @Autowired(required = false)
    public void setHostNames(HostNames hostNames) {
        this.hostNames = hostNames;
    }

    /** Test seam: run the reads on the given executor instead of the pool. */
    void useExecutor(Executor executor) {
        this.executor = executor;
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }

    /**
     * A host-down incident opened or joined: queue one EC2 read for the instance and return at once. Ignored for a
     * host that is not an EC2 instance id, and for an instance already asked about on this incident.
     */
    public void onHostDown(Long accountId, Long incidentId, String instanceId) {
        if (accountId == null || incidentId == null || instanceId == null || !EC2_INSTANCE.matcher(instanceId).matches()) {
            return;
        }
        Instant now = clock.instant();
        String key = accountId + "|" + incidentId + "|" + instanceId;
        if (requested.putIfAbsent(key, now) != null) {
            return;
        }
        prune(now);
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            // Called inside a transaction: queue the read only once the incident is committed.
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            queue(accountId, incidentId, instanceId, key);
                        }

                        @Override
                        public void afterCompletion(int status) {
                            if (status != STATUS_COMMITTED) {
                                requested.remove(key);
                            }
                        }
                    });
            return;
        }
        queue(accountId, incidentId, instanceId, key);
    }

    private void queue(Long accountId, Long incidentId, String instanceId, String key) {
        try {
            executor.execute(() -> record(accountId, incidentId, instanceId, key));
        } catch (RejectedExecutionException e) {
            requested.remove(key); // nothing was read: the next host-down minute may ask again
            log.debug("XamPulse EC2 context queue full for account {}", accountId);
        }
    }

    /** The sentence to add to this incident's host-down text, once EC2 has answered; null before that. */
    public String knownSentence(Long accountId, Long incidentId, String instanceId) {
        if (accountId == null || incidentId == null || instanceId == null) {
            return null;
        }
        return sentences.get(accountId + "|" + incidentId + "|" + instanceId);
    }

    /**
     * What EC2 says about one instance of one account (XamAI's read-only tool): the last read within
     * {@link #THROTTLE}, else a new one. Null for an account that is not AWS or a host that is not an EC2 instance.
     */
    public Ec2HostContext statusFor(Long accountId, String instanceId) {
        if (accountId == null || instanceId == null || !EC2_INSTANCE.matcher(instanceId).matches()) {
            return null;
        }
        CloudAccount account = accounts.findById(accountId).orElse(null);
        if (account == null) {
            return Ec2HostContext.unreadable(instanceId, "the account was not found", clock.instant());
        }
        if (!XpClouds.isAws(account) || XpClouds.isAzure(account)) {
            return null;
        }
        return lookup(account, instanceId);
    }

    private void record(Long accountId, Long incidentId, String instanceId, String key) {
        try {
            CloudAccount account = accounts.findById(accountId).orElse(null);
            if (account == null || XpClouds.isAzure(account) || !XpClouds.isAws(account)) {
                return; // Azure (or not an AWS account): left exactly as before
            }
            Ec2HostContext context = lookup(account, instanceId);
            String hostName = hostNames == null ? null : quietName(accountId, instanceId);
            String label = Notification.hostLabel(instanceId, hostName);
            String text = Ec2HostContext.UNREADABLE.equals(context.outcome())
                    ? "EC2 status could not be read for " + label + ": " + context.error() + "."
                    : "EC2 status for " + label + ": " + AlertValueText.ec2Status(context);
            sentences.put(key, AlertValueText.ec2Sentence(context));
            incidents.recordContext(accountId, incidentId, instanceId, text);
        } catch (RuntimeException e) {
            log.warn("XamPulse EC2 context failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
    }

    private String quietName(Long accountId, String instanceId) {
        try {
            return hostNames.nameOf(accountId, instanceId);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** One read per account and instance within {@link #THROTTLE}; a failed read is kept as long, so it is not retried. */
    Ec2HostContext lookup(CloudAccount account, String instanceId) {
        String key = account.getId() + "|" + instanceId;
        Instant now = clock.instant();
        Ec2HostContext last = reads.get(key);
        if (last != null && last.readAt() != null && last.readAt().plus(THROTTLE).isAfter(now)) {
            return last;
        }
        Ec2HostContext fresh = read(account, instanceId, now);
        reads.put(key, fresh);
        return fresh;
    }

    private Ec2HostContext read(CloudAccount account, String instanceId, Instant now) {
        String region;
        try {
            region = ec2Facts.regionOf(account, instanceId, null);
        } catch (RuntimeException e) {
            return Ec2HostContext.unreadable(instanceId, "the instance's region is not known", now);
        }
        try {
            Ec2Client ec2 = aws.getEc2Client(account, region);
            Instance instance;
            try {
                instance = ec2.describeInstances(DescribeInstancesRequest.builder().instanceIds(instanceId).build())
                        .reservations().stream().flatMap(r -> r.instances().stream()).findFirst().orElse(null);
            } catch (AwsServiceException e) {
                if (String.valueOf(code(e)).startsWith("InvalidInstanceID")) {
                    instance = null; // not in this account and region any more: terminated and gone
                } else {
                    throw e;
                }
            }
            if (instance == null) {
                return new Ec2HostContext(instanceId, Ec2HostContext.GONE, "not found", null, null, null, null, List.of(), null, now);
            }
            String state = instance.state() == null ? null : instance.state().nameAsString();
            InstanceStatus status = null;
            if ("running".equals(state)) {
                status = ec2.describeInstanceStatus(DescribeInstanceStatusRequest.builder().instanceIds(instanceId)
                        .includeAllInstances(true).build()).instanceStatuses().stream().findFirst().orElse(null);
            }
            return classify(instanceId, instance, status, now);
        } catch (SdkException e) {
            return Ec2HostContext.unreadable(instanceId, reason(e), now);
        } catch (XamPulseException e) {
            return Ec2HostContext.unreadable(instanceId, "the instance's region is not known", now);
        } catch (RuntimeException e) {
            return Ec2HostContext.unreadable(instanceId, "could not connect to the account (" + e.getClass().getSimpleName() + ")", now);
        }
    }

    /** The outcome from what EC2 returned. Pure, so each case is tested without AWS. */
    static Ec2HostContext classify(String instanceId, Instance instance, InstanceStatus status, Instant now) {
        String state = instance.state() == null ? null : instance.state().nameAsString();
        String reason = instance.stateTransitionReason();
        if ((reason == null || reason.isBlank()) && instance.stateReason() != null) {
            reason = instance.stateReason().message();
        }
        if (reason != null && reason.isBlank()) {
            reason = null;
        }
        List<XpEc2Facts.ScheduledEvent> events = new ArrayList<>();
        String system = null;
        String inst = null;
        Instant impairedSince = null;
        if (status != null) {
            for (InstanceStatusEvent e : status.events()) {
                if (!Ec2FactsService.isFinishedEvent(e.description())) {
                    events.add(new XpEc2Facts.ScheduledEvent(e.codeAsString(), e.description(), e.notBefore(), e.notAfter()));
                }
            }
            system = status.systemStatus() == null ? null : status.systemStatus().statusAsString();
            inst = status.instanceStatus() == null ? null : status.instanceStatus().statusAsString();
        }
        String outcome;
        if (IncidentHostLifecycleJob.isGoneState(state)) {
            outcome = Ec2HostContext.GONE;
        } else if ("stopped".equals(state) || "stopping".equals(state)) {
            outcome = Ec2HostContext.STOPPED;
        } else if ("pending".equals(state)) {
            outcome = Ec2HostContext.STARTING;
        } else if (!"running".equals(state)) {
            outcome = Ec2HostContext.OTHER;
        } else if ("impaired".equals(system)) {
            outcome = Ec2HostContext.SYSTEM_IMPAIRED;
            impairedSince = impairedSince(status.systemStatus());
        } else if ("impaired".equals(inst)) {
            outcome = Ec2HostContext.INSTANCE_IMPAIRED;
            impairedSince = impairedSince(status.instanceStatus());
        } else if ("ok".equals(system) && "ok".equals(inst)) {
            outcome = Ec2HostContext.CHECKS_OK;
        } else {
            outcome = Ec2HostContext.CHECKS_PENDING;
        }
        return new Ec2HostContext(instanceId, outcome, state, reason, system, inst, impairedSince, events, null, now);
    }

    private static Instant impairedSince(InstanceStatusSummary summary) {
        if (summary == null) {
            return null;
        }
        Instant out = null;
        for (InstanceStatusDetails d : summary.details()) {
            if (d.impairedSince() != null && (out == null || d.impairedSince().isBefore(out))) {
                out = d.impairedSince();
            }
        }
        return out;
    }

    private static final Set<String> DENIED = Set.of("UnauthorizedOperation", "AccessDenied", "AccessDeniedException", "AuthFailure");
    private static final Set<String> THROTTLED = Set.of("RequestLimitExceeded", "Throttling", "ThrottlingException");

    /** The reason in words after "EC2 status could not be read: ". */
    static String reason(SdkException e) {
        String code = e instanceof AwsServiceException a ? code(a) : null;
        if (code != null && DENIED.contains(code)) {
            return "the account's role is not allowed to read it (ec2:DescribeInstances, ec2:DescribeInstanceStatus)";
        }
        if ((code != null && THROTTLED.contains(code)) || (e instanceof AwsServiceException a && a.isThrottlingException())) {
            return "AWS throttled the request";
        }
        return code != null ? "AWS error " + code : "could not reach AWS (" + e.getClass().getSimpleName() + ")";
    }

    private static String code(AwsServiceException e) {
        return e.awsErrorDetails() == null ? null : e.awsErrorDetails().errorCode();
    }

    private void prune(Instant now) {
        if (requested.size() > 5000) {
            Instant cutoff = now.minus(REMEMBER);
            requested.entrySet().removeIf(e -> e.getValue().isBefore(cutoff));
            sentences.keySet().retainAll(requested.keySet());
        }
        if (reads.size() > 5000) {
            Instant cutoff = now.minus(THROTTLE);
            reads.entrySet().removeIf(e -> e.getValue().readAt() == null || e.getValue().readAt().isBefore(cutoff));
        }
    }
}

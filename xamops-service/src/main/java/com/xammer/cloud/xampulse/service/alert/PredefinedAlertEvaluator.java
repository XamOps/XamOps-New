package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.insight.ChangeIntelligenceService;
import com.xammer.cloud.xampulse.service.setup.SetupStateMachine;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Evaluates the closed predefined infrastructure catalog alongside user-created alert rules. */
@Service("xpPredefinedAlertEvaluator")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class PredefinedAlertEvaluator {

    private static final Logger log = LoggerFactory.getLogger(PredefinedAlertEvaluator.class);

    private record Signal(String conditionKey, String resourceKey, String instanceId, String title, String text,
                          String severity, Instant sourceAt, int occurrences, boolean immediate, boolean email,
                          com.xammer.cloud.xampulse.dto.XpEmailRecipients recipients) {}

    private final XpAccountConfigRepository configs;
    private final PredefinedAlertCatalog catalog;
    private final ConditionEvaluator conditions;
    private final ChangeIntelligenceService changes;
    private final XpPredefinedAlertStateRepository states;
    private final PredefinedAlertStateMachine stateMachine;
    private final IncidentService incidents;
    private final ChannelService channels;
    private final NotificationRouter router;

    public PredefinedAlertEvaluator(XpAccountConfigRepository configs, PredefinedAlertCatalog catalog,
                                    ConditionEvaluator conditions, ChangeIntelligenceService changes,
                                    XpPredefinedAlertStateRepository states, PredefinedAlertStateMachine stateMachine,
                                    IncidentService incidents, ChannelService channels, NotificationRouter router) {
        this.configs = configs;
        this.catalog = catalog;
        this.conditions = conditions;
        this.changes = changes;
        this.states = states;
        this.stateMachine = stateMachine;
        this.incidents = incidents;
        this.channels = channels;
        this.router = router;
    }

    /** The predefined alerts a threshold rule cannot express (counters, ratios, EC2 notices); absent in some tests. */
    private PredefinedHostSignals hostSignals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHostSignals(PredefinedHostSignals hostSignals) {
        this.hostSignals = hostSignals;
    }

    /** The host's EC2 Name tag for incident text and notifications; the instance id alone without it. */
    private HostNames hostNames;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHostNames(HostNames hostNames) {
        this.hostNames = hostNames;
    }

    /** Each account's own settings (on/off, threshold, email); the catalog's defaults without it. */
    private PredefinedAlertSettingsService settings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSettings(PredefinedAlertSettingsService settings) {
        this.settings = settings;
    }
    /** Port stopped and service crashed on a host that is still up; absent in some tests. */
    private HostAppSignals hostAppSignals;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHostAppSignals(HostAppSignals hostAppSignals) {
        this.hostAppSignals = hostAppSignals;
    }
    /** Service error rate, response time and traffic against its own last 24 hours; absent in some tests. */
    private ApmBaselineSignals apmBaselineSignals;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setApmBaselineSignals(ApmBaselineSignals apmBaselineSignals) {
        this.apmBaselineSignals = apmBaselineSignals;
    }
    /** Error bursts and new error messages in a service's logs; absent in some tests. */
    private LogBurstSignals logBurstSignals;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLogBurstSignals(LogBurstSignals logBurstSignals) {
        this.logBurstSignals = logBurstSignals;
    }
    /** Possible crypto mining on a host; absent in some tests. */
    private CryptoMiningSignals cryptoMiningSignals;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCryptoMiningSignals(CryptoMiningSignals cryptoMiningSignals) {
        this.cryptoMiningSignals = cryptoMiningSignals;
    }
    /** The host and last-error sentences added to application and container alerts; without it their text is as read. */
    private AppAlertContext appAlertContext;
    /** The context read for a resource's incident, reused while it stays open. */
    private record CachedContext(Long incidentId, String text, Instant at) {}
    /** Context of a sustained 3-in-15 application alert, read once per incident: account, key and resource to it. */
    private final java.util.Map<String, CachedContext> contexts = new java.util.concurrent.ConcurrentHashMap<>();
    /** A cached context older than this is read again. */
    private static final Duration CONTEXT_FOR = Duration.ofHours(1);
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAppAlertContext(AppAlertContext appAlertContext) {
        this.appAlertContext = appAlertContext;
    }
    /** What EC2 says about a silent host, read after its host-down incident is written; absent in some tests. */
    private com.xammer.cloud.xampulse.service.aws.Ec2HostContextService ec2HostContext;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEc2HostContext(com.xammer.cloud.xampulse.service.aws.Ec2HostContextService ec2HostContext) {
        this.ec2HostContext = ec2HostContext;
    }

    /** Optional: marks conditions healthy again so recovered incidents resolve after the hold. */
    private IncidentAutoResolver autoResolver;
    /** The current account's health evidence while it is evaluated (one account at a time per thread). */
    private final ThreadLocal<IncidentAutoResolver.PredefinedHealth> tickHealth = new ThreadLocal<>();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIncidentAutoResolver(IncidentAutoResolver autoResolver) {
        this.autoResolver = autoResolver;
    }

    public void evaluateAll(Instant now) {
        for (XpAccountConfig config : configs.findAll()) {
            if (config.getCloudAccountId() == null || !active(config)) {
                continue;
            }
            try {
                evaluateAccount(config.getCloudAccountId(), now);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined evaluation failed for account {}: {}", config.getCloudAccountId(),
                        e.getClass().getSimpleName());
            }
        }
    }

    void evaluateAccount(Long accountId, Instant now) {
        java.util.Map<String, PredefinedAlertSettingsService.Effective> effective = settings == null ? java.util.Map.of() : settings.effective(accountId);
        IncidentAutoResolver.PredefinedHealth health = new IncidentAutoResolver.PredefinedHealth();
        for (PredefinedAlertCatalog.Definition definition : catalog.everyDefinition()) {
            if (!PredefinedAlertSettingsService.of(effective, definition.key()).enabled()) {
                health.switchedOff.add(definition.key());
            }
        }
        tickHealth.set(health);
        try {
            evaluateSignals(accountId, now, effective, health);
        } finally {
            tickHealth.remove();
        }
        if (autoResolver != null) {
            try {
                autoResolver.recordPredefinedHealth(accountId, health, now);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined recovery evidence failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
    }

    private void evaluateSignals(Long accountId, Instant now, java.util.Map<String, PredefinedAlertSettingsService.Effective> effective,
                                 IncidentAutoResolver.PredefinedHealth health) {
        for (PredefinedAlertCatalog.Definition definition : catalog.metricDefinitions()) {
            PredefinedAlertSettingsService.Effective mine = PredefinedAlertSettingsService.of(effective, definition.key());
            if (!mine.enabled()) {
                continue; // switched off in the account's Rules
            }
            try {
                for (ConditionEvaluator.Observation observation : conditions.observe(accountId, catalog.rule(accountId, definition, mine.threshold()), now)) {
                    if (!observation.breaching() && observation.value() != null && observation.group() != null
                            && !AlertEvaluator.NO_BASELINE.equals(observation.detail())) {
                        health.healthy.add(AppSignals.healthKey(definition.key(), observation.group()));
                        if (PredefinedAlertCatalog.HOST_UNREACHABLE.equals(definition.key())) {
                            health.liveHosts.add(AlertEvaluator.instanceOf(observation.group()));
                        }
                    }
                    if (!observation.breaching() || (observation.value() == null
                            && !PredefinedAlertCatalog.HOST_UNREACHABLE.equals(definition.key()))) {
                        continue;
                    }
                    try {
                        PredefinedAlertCatalog.Classification classification = catalog.classify(definition, observation);
                        String instanceId = AlertEvaluator.instanceOf(observation.group());
                        process(accountId, new Signal(definition.key(), observation.group(), instanceId,
                                definition.title(), catalog.describe(definition, observation, mine.threshold()), classification.severity(),
                                now, 1, classification.immediate(), mine.email(), mine.recipients()), now);
                    } catch (RuntimeException e) {
                        log.warn("XamPulse predefined condition {} failed for account {}: {}", definition.key(), accountId,
                                e.getClass().getSimpleName());
                    }
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined condition {} failed for account {}: {}", definition.key(), accountId,
                        e.getClass().getSimpleName());
            }
        }
        try {
            List<ChangeIntelligenceService.ContainerFact> facts = changes.predefinedContainerFacts(
                    accountId, now.minus(Duration.ofMinutes(15)), now);
            health.containerScanRead = true;
            for (ChangeIntelligenceService.ContainerFact fact : facts) {
                if ("CONTAINER_STOP".equals(fact.kind())) {
                    health.stoppedContainers.add(fact.instanceId() + "|" + fact.container());
                }
            }
            for (ChangeIntelligenceService.ContainerFact fact : facts) {
                try {
                    String key;
                    if ("CONTAINER_STOP".equals(fact.kind())) {
                        key = PredefinedAlertCatalog.CONTAINER_DOWN;
                    } else if ("RESTART".equals(fact.kind())) {
                        key = PredefinedAlertCatalog.CONTAINER_RESTARTING;
                    } else {
                        continue;
                    }
                    PredefinedAlertCatalog.Definition definition = catalog.definition(key);
                    PredefinedAlertSettingsService.Effective mine = PredefinedAlertSettingsService.of(effective, key);
                    if (!mine.enabled()) {
                        continue;
                    }
                    String resource = fact.instanceId() + "|" + fact.container();
                    process(accountId, new Signal(key, resource, fact.instanceId(), definition.title(),
                            fact.title() + ". " + fact.detail(), definition.severity(), fact.ts(),
                            (int) Math.max(1, fact.count()), definition.immediate(), mine.email(), mine.recipients()), now,
                            containerContext(accountId, fact, now));
                } catch (RuntimeException e) {
                    log.warn("XamPulse predefined container fact failed for account {}: {}", accountId,
                            e.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException e) {
            log.warn("XamPulse predefined container scan failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        try {
            evaluateApplication(accountId, effective, now, health);
        } catch (RuntimeException e) {
            log.warn("XamPulse predefined application alerts failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
        if (hostSignals == null) {
            return;
        }
        List<PredefinedHostSignals.Hit> hits;
        java.util.Set<String> readKeys = new java.util.HashSet<>();
        try {
            hits = hostSignals.read(accountId, now, key -> PredefinedAlertSettingsService.of(effective, key).enabled(),
                    key -> catalog.thresholdValue(key, PredefinedAlertSettingsService.of(effective, key).threshold()), readKeys);
        } catch (RuntimeException e) {
            log.warn("XamPulse predefined host signals failed for account {}: {}", accountId, e.getClass().getSimpleName());
            return;
        }
        health.hostSignalsRead.addAll(readKeys);
        for (PredefinedHostSignals.Hit hit : hits) {
            try {
                PredefinedAlertCatalog.Definition definition = catalog.definition(hit.key());
                PredefinedAlertSettingsService.Effective mine = PredefinedAlertSettingsService.of(effective, hit.key());
                process(accountId, new Signal(hit.key(), hit.instanceId(), hit.instanceId(), definition.title(), hit.text(),
                        definition.severity(), now, 1, definition.immediate(), mine.email(), mine.recipients()), now);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined {} failed for account {}: {}", hit.key(), accountId, e.getClass().getSimpleName());
            }
        }
    }

    /** When the context bean is there: when the container stopped or last restarted, and the host and its last error. */
    private java.util.function.Supplier<String> containerContext(Long accountId, ChangeIntelligenceService.ContainerFact fact, Instant now) {
        if (appAlertContext == null) {
            return null;
        }
        String when = "CONTAINER_STOP".equals(fact.kind()) ? " Stopped at " : " Last restart at ";
        return () -> (fact.ts() == null ? "" : when + AppSignals.hhmm(fact.ts()) + ".")
                + appAlertContext.hostAndLog(accountId, fact.instanceId(), fact.ts(), now, true);
    }
    /**
     * The application alerts (port, service and, with their detectors, requests and logs): each hit through the same
     * state machine and incidents as the rest, then RECOVERED on the incident of each resource judged healthy again.
     */
    private void evaluateApplication(Long accountId, java.util.Map<String, PredefinedAlertSettingsService.Effective> effective, Instant now,
                                     IncidentAutoResolver.PredefinedHealth health) {
        java.util.function.Function<String, Boolean> on = key -> PredefinedAlertSettingsService.of(effective, key).enabled();
        List<AppSignals.Reading> readings = new ArrayList<>();
        if (hostAppSignals != null) {
            try {
                readings.add(hostAppSignals.read(accountId, now, on));
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined host application signals failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        if (apmBaselineSignals != null) {
            try {
                readings.add(apmBaselineSignals.read(accountId, now, on));
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined service request signals failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        if (logBurstSignals != null) {
            try {
                readings.add(logBurstSignals.read(accountId, now, on));
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined log burst signals failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        if (cryptoMiningSignals != null) {
            try {
                readings.add(cryptoMiningSignals.read(accountId, now, on));
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined crypto-mining signals failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        if (readings.isEmpty()) {
            return;
        }
        java.util.Set<String> judged = new java.util.HashSet<>();
        java.util.Map<String, String> healthy = new java.util.HashMap<>();
        for (AppSignals.Reading reading : readings) {
            judged.addAll(reading.judged());
            healthy.putAll(reading.healthy());
            for (AppSignals.Hit hit : reading.hits()) {
                try {
                    if (!Boolean.TRUE.equals(on.apply(hit.key()))) {
                        continue;
                    }
                    PredefinedAlertCatalog.Definition definition = catalog.definition(hit.key());
                    PredefinedAlertSettingsService.Effective mine = PredefinedAlertSettingsService.of(effective, hit.key());
                    boolean crypto = PredefinedAlertCatalog.CRYPTO_MINING.equals(hit.key());
                    String title = crypto ? definition.title() + " on " + hit.instanceId() : definition.title();
                    process(accountId, new Signal(hit.key(), hit.resourceKey(), hit.instanceId(), title, hit.text(),
                            definition.severity(), hit.sourceAt(), 1, hit.immediate(), mine.email(), mine.recipients()), now,
                            crypto ? cryptoContext(accountId, hit, now) : applicationContext(accountId, hit, now), !hit.immediate());
                } catch (RuntimeException e) {
                    log.warn("XamPulse predefined {} failed for account {}: {}", hit.key(), accountId, e.getClass().getSimpleName());
                }
            }
        }
        health.healthy.addAll(healthy.keySet());
        if (healthy.isEmpty()) {
            return;
        }
        for (XpPredefinedAlertState row : states.findByCloudAccountId(accountId)) {
            try {
                if (row.getActiveIncidentId() == null || !accountId.equals(row.getCloudAccountId()) || !judged.contains(row.getConditionKey())) {
                    continue;
                }
                String text = healthy.get(AppSignals.healthKey(row.getConditionKey(), row.getResourceKey()));
                if (text == null) {
                    continue;
                }
                String hostName = hostNames == null ? null : hostNames.nameOf(accountId, row.getInstanceId());
                incidents.recordPredefinedRecovery(accountId, row.getActiveIncidentId(), HostNames.named(text, row.getInstanceId(), hostName));
                row.setActiveIncidentId(null);
                contexts.remove(contextKey(accountId, row.getConditionKey(), row.getResourceKey()));
                apply(row, List.of());
                row.setUpdatedAt(now);
                states.save(row);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined {} recovery failed for account {}: {}", row.getConditionKey(), accountId, e.getClass().getSimpleName());
            }
        }
    }
    /** The host and last-error sentences for an application hit; the log line is left out of a log alert (it is the log). */
    private java.util.function.Supplier<String> applicationContext(Long accountId, AppSignals.Hit hit, Instant now) {
        if (appAlertContext == null) {
            return null;
        }
        boolean withLog = !PredefinedAlertCatalog.LOG_ERROR_BURST.equals(hit.key());
        return () -> appAlertContext.hostAndLog(accountId, hit.instanceId(), hit.sourceAt(), now, withLog);
    }
    /** The crypto-mining incident's supporting evidence (server CPU and requests against yesterday), then the suggested next steps. */
    private java.util.function.Supplier<String> cryptoContext(Long accountId, AppSignals.Hit hit, Instant now) {
        return () -> {
            String evidence = "";
            try {
                evidence = cryptoMiningSignals == null ? "" : cryptoMiningSignals.context(accountId, hit.instanceId(), now);
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined {} context failed for account {}: {}", hit.key(), accountId, e.getClass().getSimpleName());
            }
            return (evidence == null ? "" : evidence) + CryptoMiningCatalog.NEXT_STEPS;
        };
    }
    private void process(Long accountId, Signal signal, Instant now) {
        process(accountId, signal, now, null);
    }
    private void process(Long accountId, Signal signal, Instant now, java.util.function.Supplier<String> context) {
        process(accountId, signal, now, context, false);
    }
    private static String contextKey(Long accountId, String conditionKey, String resourceKey) {
        return accountId + "\u0000" + conditionKey + "\u0000" + resourceKey;
    }
    /**
     * As {@link #process(Long, Signal, Instant)}; {@code context} is read only once the signal qualifies and added to its
     * text. With {@code reuseContext} (a breach that qualifies again every minute) it is read once for the resource's
     * incident and the same sentences are added while that incident stays its active one.
     */
    private void process(Long accountId, Signal signal, Instant now, java.util.function.Supplier<String> context, boolean reuseContext) {
        XpPredefinedAlertState state = states.findByCloudAccountIdAndConditionKeyAndResourceKey(
                accountId, signal.conditionKey(), signal.resourceKey()).orElseGet(() -> fresh(accountId, signal));
        // Breaching again: the condition is no longer recovered, so an incident's auto-resolve hold restarts.
        boolean recovering = state.getRecoveredAt() != null;
        state.setRecoveredAt(null);
        IncidentAutoResolver.PredefinedHealth health = tickHealth.get();
        if (health != null) {
            health.signalled.add(AppSignals.healthKey(signal.conditionKey(), signal.resourceKey()));
        }
        PredefinedAlertStateMachine.Result result = stateMachine.step(
                new PredefinedAlertStateMachine.Current(occurrences(state), state.getLastSignalAt()),
                signal.sourceAt(), signal.occurrences(), signal.immediate(), now);
        if (!result.accepted()) {
            if (recovering) {
                states.save(state);
            }
            return;
        }
        apply(state, result.occurrences());
        state.setLastSignalAt(result.lastSignalAt());
        state.setUpdatedAt(now);
        state = states.save(state);
        if (!result.qualifies()) {
            return;
        }
        String body = signal.text();
        String contextKey = reuseContext && context != null ? contextKey(accountId, signal.conditionKey(), signal.resourceKey()) : null;
        String extra = null;
        boolean reused = false;
        if (contextKey != null && state.getActiveIncidentId() != null) {
            CachedContext cached = contexts.get(contextKey);
            if (cached != null && cached.incidentId().equals(state.getActiveIncidentId()) && cached.at().isAfter(now.minus(CONTEXT_FOR))) {
                extra = cached.text();
                reused = true;
            }
        }
        if (extra == null && context != null) {
            try {
                extra = context.get();
            } catch (RuntimeException e) {
                log.warn("XamPulse predefined {} context failed for account {}: {}", signal.conditionKey(), accountId, e.getClass().getSimpleName());
            }
        }
        if (extra != null) {
            body = body + extra;
        }
        boolean hostDown = ec2HostContext != null && PredefinedAlertCatalog.HOST_UNREACHABLE.equals(signal.conditionKey());
        if (hostDown) {
            // Only what EC2 already said for this incident (read once, after it was written); never an EC2 call here.
            try {
                String ec2 = ec2HostContext.knownSentence(accountId, state.getActiveIncidentId(), signal.instanceId());
                if (ec2 != null) {
                    body = body + ec2;
                }
            } catch (RuntimeException e) {
                log.warn("XamPulse EC2 context text failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        String hostName = hostNames == null ? null : hostNames.nameOf(accountId, signal.instanceId());
        String text = HostNames.named(body, signal.instanceId(), hostName);
        // A crypto-mining incident is its own: it joins only an open incident that already holds it for this host.
        boolean own = PredefinedAlertCatalog.CRYPTO_MINING.equals(signal.conditionKey());
        XpIncident incident = own
                ? incidents.openOrJoinOwnPredefined(accountId, signal.severity(), HostNames.named(signal.title(), signal.instanceId(), hostName),
                        signal.conditionKey(), signal.resourceKey(), signal.instanceId(), text, now)
                : incidents.openOrJoinPredefined(accountId, signal.severity(), signal.title(),
                        signal.conditionKey(), signal.resourceKey(), signal.instanceId(), text, now);
        if (contextKey != null && extra != null && incident.getId() != null && !(reused && incident.getId().equals(state.getActiveIncidentId()))) {
            contexts.put(contextKey, new CachedContext(incident.getId(), extra, now));
        }
        state.setActiveIncidentId(incident.getId());
        state.setUpdatedAt(now);
        states.save(state);
        if (hostDown) {
            // The incident is written: queue the one EC2 read and carry on at once; its result or failure changes nothing here.
            try {
                ec2HostContext.onHostDown(accountId, incident.getId(), signal.instanceId());
            } catch (RuntimeException e) {
                log.warn("XamPulse EC2 context request failed for account {}: {}", accountId, e.getClass().getSimpleName());
            }
        }
        if (!signal.email()) {
            return; // email switched off for this predefined alert: the incident is still opened and shown
        }
        // The recipients chosen for this alert, or without them the account's primary user, get the email instead of
        // the account's alert email.
        List<String> to = signal.recipients() != null
                ? router.recipientAddresses(accountId, signal.recipients())
                : router.primaryAddresses(accountId);
        if (signal.recipients() != null || !to.isEmpty()) {
            if (!to.isEmpty() && incidents.claimPredefinedEmail(accountId, incident.getId(), now)) {
                router.routePredefinedTo(to, notification(accountId, incident, signal, text, hostName, now));
            }
            return;
        }
        // No recipients chosen and no primary user with an address: the account's alert email, as before.
        channels.firstEmailChannelId(accountId).ifPresent(channelId -> {
            if (incidents.claimPredefinedEmail(accountId, incident.getId(), now)) {
                router.routePredefined(accountId, channelId, notification(accountId, incident, signal, text, hostName, now));
            }
        });
    }

    private static Notification notification(Long accountId, XpIncident incident, Signal signal, String text,
                                             String hostName, Instant now) {
        return new Notification("FIRED", incident.getTitle(), text, incident.getSeverity(), accountId,
                signal.instanceId(), incident.getId(), "/xampulse/alerts?incident=" + incident.getId(), now, hostName);
    }

    private static XpPredefinedAlertState fresh(Long accountId, Signal signal) {
        XpPredefinedAlertState state = new XpPredefinedAlertState();
        state.setCloudAccountId(accountId);
        state.setConditionKey(signal.conditionKey());
        state.setResourceKey(signal.resourceKey());
        state.setInstanceId(signal.instanceId());
        return state;
    }

    private static List<Instant> occurrences(XpPredefinedAlertState state) {
        List<Instant> out = new ArrayList<>(3);
        if (state.getOccurrence1At() != null) out.add(state.getOccurrence1At());
        if (state.getOccurrence2At() != null) out.add(state.getOccurrence2At());
        if (state.getOccurrence3At() != null) out.add(state.getOccurrence3At());
        return out;
    }

    private static void apply(XpPredefinedAlertState state, List<Instant> occurrences) {
        state.setOccurrence1At(occurrences.size() > 0 ? occurrences.get(0) : null);
        state.setOccurrence2At(occurrences.size() > 1 ? occurrences.get(1) : null);
        state.setOccurrence3At(occurrences.size() > 2 ? occurrences.get(2) : null);
    }

    private static boolean active(XpAccountConfig config) {
        XpAccountState state = SetupStateMachine.parse(config.getState());
        return state == XpAccountState.CONNECTED || state == XpAccountState.DEGRADED;
    }
}

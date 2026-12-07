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
                          String severity, Instant sourceAt, int occurrences, boolean immediate) {}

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
        for (PredefinedAlertCatalog.Definition definition : catalog.metricDefinitions()) {
            try {
                for (ConditionEvaluator.Observation observation : conditions.observe(accountId, catalog.rule(accountId, definition), now)) {
                    if (!observation.breaching() || (observation.value() == null
                            && !PredefinedAlertCatalog.HOST_UNREACHABLE.equals(definition.key()))) {
                        continue;
                    }
                    try {
                        PredefinedAlertCatalog.Classification classification = catalog.classify(definition, observation);
                        String instanceId = AlertEvaluator.instanceOf(observation.group());
                        process(accountId, new Signal(definition.key(), observation.group(), instanceId,
                                definition.title(), catalog.describe(definition, observation), classification.severity(),
                                now, 1, classification.immediate()), now);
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
            for (ChangeIntelligenceService.ContainerFact fact : changes.predefinedContainerFacts(
                    accountId, now.minus(Duration.ofMinutes(15)), now)) {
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
                    String resource = fact.instanceId() + "|" + fact.container();
                    process(accountId, new Signal(key, resource, fact.instanceId(), definition.title(),
                            fact.title() + ". " + fact.detail(), definition.severity(), fact.ts(),
                            (int) Math.max(1, fact.count()), definition.immediate()), now);
                } catch (RuntimeException e) {
                    log.warn("XamPulse predefined container fact failed for account {}: {}", accountId,
                            e.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException e) {
            log.warn("XamPulse predefined container scan failed for account {}: {}", accountId, e.getClass().getSimpleName());
        }
    }

    private void process(Long accountId, Signal signal, Instant now) {
        XpPredefinedAlertState state = states.findByCloudAccountIdAndConditionKeyAndResourceKey(
                accountId, signal.conditionKey(), signal.resourceKey()).orElseGet(() -> fresh(accountId, signal));
        PredefinedAlertStateMachine.Result result = stateMachine.step(
                new PredefinedAlertStateMachine.Current(occurrences(state), state.getLastSignalAt()),
                signal.sourceAt(), signal.occurrences(), signal.immediate(), now);
        if (!result.accepted()) {
            return;
        }
        apply(state, result.occurrences());
        state.setLastSignalAt(result.lastSignalAt());
        state.setUpdatedAt(now);
        state = states.save(state);
        if (!result.qualifies()) {
            return;
        }
        XpIncident incident = incidents.openOrJoinPredefined(accountId, signal.severity(), signal.title(),
                signal.conditionKey(), signal.resourceKey(), signal.instanceId(), signal.text(), now);
        state.setActiveIncidentId(incident.getId());
        state.setUpdatedAt(now);
        states.save(state);
        channels.firstEmailChannelId(accountId).ifPresent(channelId -> {
            if (incidents.claimPredefinedEmail(accountId, incident.getId(), now)) {
                router.routePredefined(accountId, channelId,
                        new Notification("FIRED", incident.getTitle(), signal.text(), incident.getSeverity(), accountId,
                                signal.instanceId(), incident.getId(), "/xampulse/alerts?incident=" + incident.getId(), now));
            }
        });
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

package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpIncident;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertStateRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** CloudWatch alarm state changes forwarded by the account stack, as XamPulse incidents. */
class CloudWatchAlarmIngestServiceTest {

    static final String ARN = "arn:aws:cloudwatch:ap-south-1:605134457560:alarm:XamOps-Prod-Swap-WARNING-20";
    static final long ACCOUNT = 7L;

    private final ObjectMapper mapper = new ObjectMapper();
    private XpAccountConfigRepository configs;
    private XpPredefinedAlertStateRepository states;
    private IncidentService incidents;
    private PredefinedAlertSettingsService settings;
    private NotificationRouter router;
    private ChannelService channels;
    private CloudWatchAlarmIngestService service;
    private CloudAccount account;
    private XpPredefinedAlertState stored;

    @BeforeEach
    void setUp() {
        configs = mock(XpAccountConfigRepository.class);
        states = mock(XpPredefinedAlertStateRepository.class);
        incidents = mock(IncidentService.class);
        settings = mock(PredefinedAlertSettingsService.class);
        router = mock(NotificationRouter.class);
        channels = mock(ChannelService.class);
        service = new CloudWatchAlarmIngestService(configs, states, incidents, settings, router, channels,
                mock(PlatformTransactionManager.class));
        account = new CloudAccount();
        account.setId(ACCOUNT);
        when(configs.findByCloudAccountId(ACCOUNT)).thenReturn(Optional.of(new XpAccountConfig()));
        switchedOn(true, false);
        when(states.findByCloudAccountIdAndConditionKeyAndResourceKey(eq(ACCOUNT), eq("cloudwatch_alarm"), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(stored));
        when(states.save(any())).thenAnswer(inv -> {
            stored = inv.getArgument(0);
            return stored;
        });
        XpIncident incident = new XpIncident();
        incident.setId(41L);
        incident.setCloudAccountId(ACCOUNT);
        incident.setTitle("CloudWatch alarm: XamOps-Prod-Swap-WARNING-20");
        incident.setSeverity("MEDIUM");
        when(incidents.openOrJoinCloudWatch(anyLong(), anyString(), anyString(), anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(incident);
    }

    private void switchedOn(boolean on, boolean email) {
        when(settings.effective(ACCOUNT)).thenReturn(Map.of("cloudwatch_alarm",
                new PredefinedAlertSettingsService.Effective(on, null, email, null)));
    }

    /** The forwarder's envelope for one state change, shaped like the XamOps prod swap alarm. */
    private JsonNode event(String state, String timestamp) throws Exception {
        return mapper.readTree("""
                {"schemaVersion":3,"account":"605134457560","region":"ap-south-1","source":"aws.cloudwatch",
                 "detailType":"CloudWatch Alarm State Change","arns":["%s"],
                 "detail":{"alarmName":"XamOps-Prod-Swap-WARNING-20",
                   "state":{"value":"%s","reason":"Threshold Crossed: 5 out of the last 5 datapoints were greater than the threshold (30.0).","timestamp":"%s"},
                   "previousState":{"value":"OK","timestamp":"2026-12-29T20:00:00.000+0000"},
                   "configuration":{"description":"WARNING: Swap utilization on at least one production instance has exceeded 20%%.\\nREQUIRED ACTIONS: free -h",
                     "metrics":[{"metricStat":{"metric":{"namespace":"XamOps/Prod","name":"SwapUsedPercent","dimensions":{"Environment":"production"}},"stat":"Maximum","period":60}}]}}}
                """.formatted(ARN, state, timestamp));
    }

    @Test
    void readsTheAlarmFromTheForwardedEnvelope() throws Exception {
        var c = CloudWatchAlarmIngestService.parse(event("ALARM", "2026-12-29T23:25:02.123+0000")).orElseThrow();
        assertEquals(ARN, c.arn());
        assertEquals("XamOps-Prod-Swap-WARNING-20", c.name());
        assertEquals("ALARM", c.state());
        assertEquals(Instant.parse("2026-12-29T23:25:02.123Z"), c.at());
        assertEquals("XamOps/Prod SwapUsedPercent", c.metric());
        assertNull(c.instanceId(), "an ASG-wide alarm names no instance");
        assertFalse(c.description().contains("\n"), "a multi-line description is one line on the incident");
        String text = CloudWatchAlarmIngestService.firingText(c);
        assertTrue(text.startsWith("CloudWatch alarm XamOps-Prod-Swap-WARNING-20 in ALARM since 23:25 UTC (ap-south-1): Threshold Crossed"), text);
        assertTrue(text.contains("Alarm notes (the alarm's own description): WARNING: Swap utilization"), text);
    }

    @Test
    void anAlarmOfAnotherAccountOrWithoutItsArnIsNotRead() throws Exception {
        JsonNode other = mapper.readTree(event("ALARM", "2026-12-29T23:25:02.123+0000").toString()
                .replace("605134457560:alarm", "111111111111:alarm"));
        assertTrue(CloudWatchAlarmIngestService.parse(other).isEmpty());
        JsonNode noArn = mapper.readTree(event("ALARM", "2026-12-29T23:25:02.123+0000").toString().replace(ARN, "not-an-arn"));
        assertTrue(CloudWatchAlarmIngestService.parse(noArn).isEmpty());
    }

    @Test
    void severityComesFromTheNameThenTheDescriptionsFirstWord() {
        assertEquals("MEDIUM", CloudWatchAlarmIngestService.severity("XamOps-Prod-Swap-WARNING-20", null));
        assertEquals("CRITICAL", CloudWatchAlarmIngestService.severity("prod_api_CRITICAL_5xx", null));
        assertEquals("HIGH", CloudWatchAlarmIngestService.severity("db-high-cpu", null));
        assertEquals("CRITICAL", CloudWatchAlarmIngestService.severity("db-cpu", "Critical: page the on-call"));
        assertEquals("MEDIUM", CloudWatchAlarmIngestService.severity("HighlyAvailableCheck", "CPU stays high for long"),
                "a word inside another word, or later in the description, is not a severity");
        assertEquals("LOW", CloudWatchAlarmIngestService.severity("billing-info", null));
    }

    @Test
    void cloudWatchTimestampsAreRead() {
        assertEquals(Instant.parse("2026-12-29T23:25:02.123Z"), CloudWatchAlarmIngestService.instant("2026-12-29T23:25:02.123+0000"));
        assertEquals(Instant.parse("2026-12-29T23:25:02Z"), CloudWatchAlarmIngestService.instant("2026-12-29T23:25:02Z"));
        assertNull(CloudWatchAlarmIngestService.instant("yesterday"));
    }

    @Test
    void alarmOpensAnIncidentKeyedOnTheAlarmArn() throws Exception {
        assertEquals(CloudWatchAlarmIngestService.Outcome.OPENED, service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000")));
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(incidents).openOrJoinCloudWatch(eq(ACCOUNT), eq("MEDIUM"), eq("CloudWatch alarm: XamOps-Prod-Swap-WARNING-20"),
                eq("cloudwatch_alarm"), eq(ARN), isNull(), text.capture(), any());
        assertTrue(text.getValue().contains("Metric: XamOps/Prod SwapUsedPercent."));
        assertEquals(41L, stored.getActiveIncidentId());
        assertEquals(Instant.parse("2026-12-29T23:25:02.123Z"), stored.getLastSignalAt());
        assertNull(stored.getRecoveredAt());
        verify(incidents, never()).claimPredefinedEmail(anyLong(), anyLong(), any());
        verifyNoInteractions(router);
    }

    @Test
    void okMarksTheAlarmRecoveredSoTheIncidentAutoResolves() throws Exception {
        service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000"));
        assertEquals(CloudWatchAlarmIngestService.Outcome.RECOVERED, service.ingest(account, event("OK", "2026-12-29T23:40:02.000+0000")));
        assertEquals(Instant.parse("2026-12-29T23:40:02Z"), stored.getRecoveredAt());
        verify(incidents).recordPredefinedRecovery(eq(ACCOUNT), eq(41L), startsWith("CloudWatch alarm XamOps-Prod-Swap-WARNING-20 returned to OK at 23:40 UTC"));
    }

    @Test
    void aRetriedOrOlderChangeChangesNothing() throws Exception {
        service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000"));
        service.ingest(account, event("OK", "2026-12-29T23:40:02.000+0000"));
        assertEquals(CloudWatchAlarmIngestService.Outcome.IGNORED, service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000")),
                "the ALARM that came first, delivered again");
        assertNotNull(stored.getRecoveredAt());
        verify(incidents, times(1)).openOrJoinCloudWatch(anyLong(), anyString(), anyString(), anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void okWithoutAnAlarmSeenFirstIsIgnored() throws Exception {
        assertEquals(CloudWatchAlarmIngestService.Outcome.IGNORED, service.ingest(account, event("OK", "2026-12-29T23:40:02.000+0000")));
        verify(states, never()).save(any());
    }

    @Test
    void insufficientDataNotesTheOpenIncidentAndDoesNotRecoverIt() throws Exception {
        service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000"));
        assertEquals(CloudWatchAlarmIngestService.Outcome.NOTED, service.ingest(account, event("INSUFFICIENT_DATA", "2026-12-29T23:30:00.000+0000")));
        verify(incidents).recordNote(eq(ACCOUNT), eq(41L), contains("INSUFFICIENT_DATA"));
        assertNull(stored.getRecoveredAt());
    }

    @Test
    void switchedOffOrWithoutXamPulseNothingHappens() throws Exception {
        switchedOn(false, false);
        assertEquals(CloudWatchAlarmIngestService.Outcome.IGNORED, service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000")));
        switchedOn(true, false);
        when(configs.findByCloudAccountId(ACCOUNT)).thenReturn(Optional.empty());
        assertEquals(CloudWatchAlarmIngestService.Outcome.IGNORED, service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000")));
        verifyNoInteractions(incidents);
    }

    @Test
    void anAlarmOpenBeforeASwitchOffStillRecovers() throws Exception {
        service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000"));
        switchedOn(false, false);
        assertEquals(CloudWatchAlarmIngestService.Outcome.RECOVERED, service.ingest(account, event("OK", "2026-12-29T23:40:02.000+0000")));
        verify(incidents).recordPredefinedRecovery(eq(ACCOUNT), eq(41L), anyString());
    }

    @Test
    void emailFollowsTheAlertsSettingOncePerIncident() throws Exception {
        switchedOn(true, true);
        when(router.primaryAddresses(ACCOUNT)).thenReturn(List.of("ops@example.com"));
        when(incidents.claimPredefinedEmail(eq(ACCOUNT), eq(41L), any())).thenReturn(true, false);
        service.ingest(account, event("ALARM", "2026-12-29T23:25:02.123+0000"));
        service.ingest(account, event("OK", "2026-12-29T23:40:02.000+0000"));
        service.ingest(account, event("ALARM", "2026-12-29T23:45:02.000+0000"));
        verify(router, times(1)).routePredefinedTo(eq(List.of("ops@example.com")), any());
    }

    @Test
    void isAlarmEventMatchesOnlyTheStateChange() {
        assertTrue(CloudWatchAlarmIngestService.isAlarmEvent("aws.cloudwatch", "CloudWatch Alarm State Change"));
        assertFalse(CloudWatchAlarmIngestService.isAlarmEvent("aws.cloudwatch", "CloudWatch Alarm Configuration Change"));
        assertFalse(CloudWatchAlarmIngestService.isAlarmEvent("aws.ec2", "CloudWatch Alarm State Change"));
    }
}

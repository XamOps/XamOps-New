package com.xammer.cloud.xampulse.service.alert;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.Client;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpAlertRule;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import com.xammer.cloud.xampulse.dto.*;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpAlertRuleRepository;
import com.xammer.cloud.xampulse.repository.XpAlertStateRepository;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository;
import com.xammer.cloud.xampulse.service.alert.channel.ChannelConfig;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.alert.channel.NotificationChannel;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who an alert emails: its own list (who can be picked, what is saved, where it is sent) and, without one, the
 * account's primary user.
 */
class AlertRecipientServiceTest {

    private static final long ACCOUNT = 7L;
    private static final long OTHER_ACCOUNT = 8L;
    private final ObjectMapper mapper = new ObjectMapper();
    private final UserRepository users = mock(UserRepository.class);
    private final UserCloudAccountAccessRepository grants = mock(UserCloudAccountAccessRepository.class);
    private final CloudAccountRepository accounts = mock(CloudAccountRepository.class);
    private final XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
    private AlertRecipientService service;
    private ClientUserDetails me;

    // The team of client 3: primary Akshay (all accounts), sub-users Priya (granted this account), Rahul (granted
    // another account only), Neha (no grants: no account), and Sam with no address at all.
    private final User akshay = user(1L, "akshay", "akshay@gmail.com", null);
    private final User priya = user(2L, "priya", "priya@company.com", 1L);
    private final User rahul = user(3L, "rahul@company.com", null, 1L);
    private final User neha = user(4L, "neha", "neha@company.com", 1L);
    private final User sam = user(5L, "sam", null, 1L);

    @BeforeEach
    void setUp() {
        CloudAccount account = new CloudAccount();
        account.setId(ACCOUNT);
        Client client = new Client();
        client.setId(3L);
        account.setClient(client);
        when(accounts.findById(ACCOUNT)).thenReturn(Optional.of(account));
        when(guard.require(any(), eq(ACCOUNT))).thenReturn(account);
        when(users.findByClientId(3L)).thenReturn(List.of(akshay, priya, rahul, neha, sam));
        when(grants.findUserIdAndAccountIdsByUserIdIn(anyList())).thenReturn(List.of(
                new Object[] {2L, ACCOUNT}, new Object[] {3L, OTHER_ACCOUNT}));
        service = new AlertRecipientService(users, grants, accounts, guard, mapper);
        me = mock(ClientUserDetails.class);
        when(me.getId()).thenReturn(2L);
    }

    private static User user(Long id, String username, String email, Long createdBy) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        u.setEmail(email);
        u.setCreatedBy(createdBy);
        return u;
    }

    @Test
    void listsOnlyTeamMembersWhoCanSeeTheAccount_signedInUserFirst() {
        List<XpRecipientCandidate> c = service.candidates(me, ACCOUNT);
        assertEquals(List.of(2L, 1L), c.stream().map(XpRecipientCandidate::userId).toList(),
                "Priya (you) then the primary; Rahul has another account, Neha none, Sam no address");
        assertTrue(c.get(0).you());
        assertTrue(c.get(1).primary());
        assertEquals("akshay@gmail.com", c.get(1).email());
    }

    @Test
    void tidiesAListBeforeSaving() {
        XpEmailRecipients r = service.normalize(ACCOUNT, new XpEmailRecipients(List.of(1L, 2L, 1L),
                List.of(" ops@company.com ", "OPS@company.com", "client@other.com")));
        assertEquals(List.of(1L, 2L), r.userIds());
        assertEquals(List.of("ops@company.com", "client@other.com"), r.emails());
        assertNull(service.normalize(ACCOUNT, new XpEmailRecipients(List.of(), List.of(" "))),
                "nobody on the list puts the alert back on its default, the primary user");
    }

    @Test
    void refusesPeopleWhoCannotSeeTheAccount_badAddresses_andTooMany() {
        assertThrows(XamPulseException.class, () -> service.normalize(ACCOUNT, new XpEmailRecipients(List.of(3L), List.of())));
        assertThrows(XamPulseException.class, () -> service.normalize(ACCOUNT, new XpEmailRecipients(List.of(99L), List.of())));
        assertThrows(XamPulseException.class, () -> service.normalize(ACCOUNT, new XpEmailRecipients(List.of(), List.of("not-an-address"))));
        List<String> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add("person" + i + "@company.com");
        }
        assertThrows(XamPulseException.class, () -> service.normalize(ACCOUNT, new XpEmailRecipients(List.of(), eleven)));
    }

    @Test
    void resolvesAddressesWhenTheAlertFires_followingAccessAndWithoutRepeats() {
        // Rahul was picked once but has since lost this account; Priya's address is also typed in.
        List<String> to = service.addresses(ACCOUNT, new XpEmailRecipients(List.of(1L, 2L, 3L), List.of("PRIYA@company.com", "ops@company.com")));
        assertEquals(List.of("akshay@gmail.com", "priya@company.com", "ops@company.com"), to);
    }

    @Test
    void storedListRoundTrips_andUnreadableFallsBackToTheDefault() {
        XpEmailRecipients r = new XpEmailRecipients(List.of(1L), List.of("ops@company.com"));
        assertEquals(r, AlertRecipientService.read(mapper, AlertRecipientService.write(mapper, r)));
        assertNull(AlertRecipientService.read(mapper, null));
        assertNull(AlertRecipientService.read(mapper, "not json"));
    }

    // ---------------- router ----------------

    private static final class Recorder implements NotificationChannel {
        private final String kind;
        final List<List<String>> to = new ArrayList<>();
        Recorder(String kind) { this.kind = kind; }
        @Override public String kind() { return kind; }
        @Override public void send(ChannelConfig config, Notification n) {
            if (config.to() != null && config.to().contains("broken@company.com")) {
                throw new IllegalStateException("refused");
            }
            to.add(config.to());
        }
    }

    private static Notification fired() {
        return new Notification("FIRED", "High CPU", "text", "HIGH", ACCOUNT, "i-1", 1L, "/xampulse/alerts?incident=1", Instant.now());
    }

    @Test
    void ruleRecipientsReplaceTheEmailChannel_otherChannelsStillSend_andOneBadAddressDoesNotStopTheRest() {
        ChannelService channels = mock(ChannelService.class);
        Recorder email = new Recorder("EMAIL");
        Recorder slack = new Recorder("SLACK");
        when(channels.kindOf(10L, ACCOUNT)).thenReturn("EMAIL");
        when(channels.load(10L, ACCOUNT)).thenReturn(new ChannelConfig(List.of("alerts@account.com"), null));
        when(channels.kindOf(11L, ACCOUNT)).thenReturn("SLACK");
        when(channels.load(11L, ACCOUNT)).thenReturn(new ChannelConfig(null, "https://hooks.slack.com/x"));
        when(channels.sender("EMAIL")).thenReturn(email);
        when(channels.sender("SLACK")).thenReturn(slack);
        NotificationRouter router = new NotificationRouter(channels);
        router.setRecipients(service);

        NotificationRouter.Result res = router.route(ACCOUNT, 5L, "i-1", Duration.ofMinutes(15), List.of(10L, 11L),
                new XpEmailRecipients(List.of(1L), List.of("broken@company.com", "ops@company.com")), fired(), false, Instant.now());

        assertEquals(NotificationRouter.Status.SENT, res.status());
        assertEquals(List.of(List.of("akshay@gmail.com"), List.of("ops@company.com")), email.to,
                "one email per recipient; the account's alert email channel is not used");
        assertEquals(1, slack.to.size());
        assertEquals(3, res.delivered());
        assertEquals(1, res.failed());
    }

    @Test
    void withoutOwnRecipientsARulesEmailGoesToThePrimaryUserInPlaceOfTheEmailChannels() {
        ChannelService channels = mock(ChannelService.class);
        Recorder email = new Recorder("EMAIL");
        when(channels.kindOf(10L, ACCOUNT)).thenReturn("EMAIL");
        when(channels.load(10L, ACCOUNT)).thenReturn(new ChannelConfig(List.of("alerts@account.com"), null));
        when(channels.kindOf(12L, ACCOUNT)).thenReturn("EMAIL");
        when(channels.load(12L, ACCOUNT)).thenReturn(new ChannelConfig(List.of("team@account.com"), null));
        when(channels.sender("EMAIL")).thenReturn(email);
        NotificationRouter router = new NotificationRouter(channels);
        router.setRecipients(service);

        NotificationRouter.Result res = router.route(ACCOUNT, 5L, "i-1", Duration.ofMinutes(15), List.of(10L, 12L), null,
                fired(), false, Instant.now());

        assertEquals(List.of(List.of("akshay@gmail.com")), email.to, "the primary user, once; neither email channel");
        assertEquals(1, res.delivered());
    }

    @Test
    void theEmailChannelIsUsedWithoutAPrimaryUserWithAnAddress_andAlwaysForArchiveAlerts() {
        ChannelService channels = mock(ChannelService.class);
        Recorder email = new Recorder("EMAIL");
        when(channels.kindOf(10L, ACCOUNT)).thenReturn("EMAIL");
        when(channels.load(10L, ACCOUNT)).thenReturn(new ChannelConfig(List.of("alerts@account.com"), null));
        when(channels.sender("EMAIL")).thenReturn(email);
        NotificationRouter router = new NotificationRouter(channels);
        router.setRecipients(service);

        // An archive alert (no recipients argument) goes to the channels as they are, even with a primary user.
        router.route(ACCOUNT, 0L, "archive", Duration.ofHours(24), List.of(10L), fired(), false, Instant.now());
        assertEquals(List.of(List.of("alerts@account.com")), email.to);

        akshay.setEmail(null); // and the username "akshay" is not an address: no primary user can be emailed
        router.route(ACCOUNT, 5L, "i-1", Duration.ofMinutes(15), List.of(10L), null, fired(), false, Instant.now());
        assertEquals(List.of(List.of("alerts@account.com"), List.of("alerts@account.com")), email.to);
    }

    @Test
    void aRuleWithNoEmailChannelAndNoRecipientsEmailsNobody() {
        ChannelService channels = mock(ChannelService.class);
        Recorder email = new Recorder("EMAIL");
        Recorder slack = new Recorder("SLACK");
        when(channels.kindOf(11L, ACCOUNT)).thenReturn("SLACK");
        when(channels.load(11L, ACCOUNT)).thenReturn(new ChannelConfig(null, "https://hooks.slack.com/x"));
        when(channels.sender("EMAIL")).thenReturn(email);
        when(channels.sender("SLACK")).thenReturn(slack);
        NotificationRouter router = new NotificationRouter(channels);
        router.setRecipients(service);

        router.route(ACCOUNT, 5L, "i-1", Duration.ofMinutes(15), List.of(11L), null, fired(), false, Instant.now());

        assertTrue(email.to.isEmpty(), "email is off for this rule, so the primary user is not emailed either");
        assertEquals(1, slack.to.size());
    }

    @Test
    void thePrimaryUserIsTheDefaultOnlyWhileTheyCanSeeTheAccount() {
        assertEquals(List.of("akshay@gmail.com"), service.primaryAddresses(ACCOUNT));
        assertEquals(List.of(), service.primaryAddresses(99L), "an unknown account has nobody");
        // Explicit grants that leave this account out mean the primary user cannot see it, so is not its default.
        when(grants.findUserIdAndAccountIdsByUserIdIn(anyList())).thenReturn(List.of(
                new Object[] {1L, OTHER_ACCOUNT}, new Object[] {2L, ACCOUNT}));
        assertEquals(List.of(), service.primaryAddresses(ACCOUNT));
    }

    // ---------------- where the list is kept ----------------

    @Test
    void ruleKeepsItsRecipientsInTheEncryptedColumn_notInTheDefinitionJson() {
        XpAlertRuleRepository repo = mock(XpAlertRuleRepository.class);
        AlertRuleService rules = new AlertRuleService(repo, mock(XpAlertStateRepository.class), guard, new RuleCompiler(), mapper);
        rules.setRecipients(service);
        XpCondition c = new XpCondition("METRIC_THRESHOLD", "system.cpu.utilization", List.of(new XpMetricFilter("state", "=", "idle")), null, "avg",
                "5m", "<", 0.1, "5m", "KEEP", null);
        XpAlertRule[] saved = new XpAlertRule[1];
        when(repo.save(any())).thenAnswer(i -> { saved[0] = i.getArgument(0); return saved[0]; });

        com.xammer.cloud.xampulse.dto.XpAlertRule out = rules.create(me, new com.xammer.cloud.xampulse.dto.XpAlertRule(null, null, "High CPU", true, "HIGH",
                new XpAlertScope(List.of(ACCOUNT), null, null), c, new XpGrouping(List.of("instance_id"), "15m"),
                new XpRouting(List.of(), false, null, new XpEmailRecipients(List.of(2L), List.of("ops@company.com")))));

        assertFalse(saved[0].getDefinitionJson().contains("ops@company.com"), "addresses never go into definition_json");
        assertTrue(saved[0].getEmailRecipientsEnc().contains("ops@company.com"));
        assertEquals(new XpEmailRecipients(List.of(2L), List.of("ops@company.com")), out.routing().emailRecipients());
    }

    @Test
    void builtInAlertKeepsItsOwnList_andAnEmptyListGoesBackToTheDefault() {
        XpPredefinedAlertSettingRepository repo = mock(XpPredefinedAlertSettingRepository.class);
        XpPredefinedAlertSetting[] row = new XpPredefinedAlertSetting[1];
        when(repo.findByCloudAccountIdAndConditionKey(eq(ACCOUNT), any())).thenAnswer(i -> Optional.ofNullable(row[0]));
        when(repo.save(any())).thenAnswer(i -> { row[0] = i.getArgument(0); return row[0]; });
        PredefinedAlertSettingsService settings = new PredefinedAlertSettingsService(repo, new PredefinedAlertCatalog(new HealthScoreService()), guard);
        settings.setRecipients(service);

        XpPredefinedAlert a = settings.update(me, ACCOUNT, PredefinedAlertCatalog.CPU_USAGE,
                new XpPredefinedAlert.Update(null, null, null, new XpEmailRecipients(List.of(1L, 2L), List.of())));
        assertEquals(List.of(1L, 2L), a.emailRecipients().userIds());
        assertTrue(a.customized());
        when(repo.findByCloudAccountId(ACCOUNT)).thenReturn(List.of(row[0]));
        assertEquals(List.of(1L, 2L), PredefinedAlertSettingsService.of(settings.effective(ACCOUNT), PredefinedAlertCatalog.CPU_USAGE).recipients().userIds());

        a = settings.update(me, ACCOUNT, PredefinedAlertCatalog.CPU_USAGE, new XpPredefinedAlert.Update(null, null, null, new XpEmailRecipients(List.of(), List.of())));
        assertNull(a.emailRecipients());
        assertNull(row[0].getEmailRecipientsEnc());
    }
}

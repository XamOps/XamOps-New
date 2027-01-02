package com.xammer.cloud.xampulse.service.alert;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import com.xammer.cloud.xampulse.dto.XpPredefinedAlert;
import com.xammer.cloud.xampulse.repository.XpPredefinedAlertSettingRepository;
import com.xammer.cloud.xampulse.service.insight.HealthScoreService;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
/** The application alerts' settings: listed apart, the noisier four off until switched on. */
class AppAlertSettingsTest {
    private final List<XpPredefinedAlertSetting> rows = new ArrayList<>();
    private PredefinedAlertSettingsService service;
    private final ClientUserDetails user = new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");
    @BeforeEach
    void setUp() {
        XpPredefinedAlertSettingRepository repo = mock(XpPredefinedAlertSettingRepository.class);
        XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
        when(guard.requireAll(any(), anyList())).thenAnswer(inv -> inv.getArgument(1));
        when(repo.findByCloudAccountId(7L)).thenAnswer(inv -> List.copyOf(rows));
        when(repo.findByCloudAccountIdAndConditionKey(eq(7L), any())).thenAnswer(inv ->
                rows.stream().filter(r -> r.getConditionKey().equals(inv.getArgument(1))).findFirst());
        when(repo.save(any())).thenAnswer(inv -> {
            XpPredefinedAlertSetting s = inv.getArgument(0);
            rows.remove(s);
            rows.add(s);
            return s;
        });
        doAnswer(inv -> rows.remove((XpPredefinedAlertSetting) inv.getArgument(0))).when(repo).delete(any());
        service = new PredefinedAlertSettingsService(repo, new PredefinedAlertCatalog(new HealthScoreService()), guard,
                Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC));
    }
    private XpPredefinedAlert one(String key) {
        return service.listApplication(user, List.of(7L)).stream().filter(a -> a.key().equals(key)).findFirst().orElseThrow();
    }
    @Test
    void listApplicationGivesTheSixWithTheirDefaults() {
        List<XpPredefinedAlert> all = service.listApplication(user, List.of(7L));
        assertEquals(6, all.size());
        for (XpPredefinedAlert a : all) {
            assertEquals(a.defaultEnabled(), a.enabled(), a.key());
            assertFalse(a.customized(), a.key());
            assertTrue(a.email(), a.key());
            assertNull(a.threshold(), a.key());
        }
        assertTrue(one("port_stopped").defaultEnabled());
        assertTrue(one("service_down").defaultEnabled());
        assertFalse(one("apm_error_spike").defaultEnabled());
        assertFalse(one("log_error_burst").enabled());
        assertEquals(25, service.list(user, List.of(7L)).size(), "the built-in list is unchanged");
        assertTrue(service.list(user, List.of(7L)).stream()
                .filter(a -> !PredefinedAlertCatalog.DEFAULT_OFF.contains(a.key()))
                .allMatch(XpPredefinedAlert::defaultEnabled));
        assertEquals(5, service.list(user, List.of(7L)).stream().filter(a -> !a.defaultEnabled()).count(),
                "only the swap, container-limit and CloudWatch alarm alerts start off");
    }
    @Test
    void ofGivesTheDefaultOfEachKeyWithoutARow() {
        Map<String, PredefinedAlertSettingsService.Effective> none = Map.of();
        assertFalse(PredefinedAlertSettingsService.of(none, "apm_error_spike").enabled());
        assertTrue(PredefinedAlertSettingsService.of(none, "port_stopped").enabled());
        assertTrue(PredefinedAlertSettingsService.of(none, "cpu_usage").enabled());
        assertTrue(PredefinedAlertSettingsService.of(none, "apm_error_spike").email());
    }
    @Test
    void switchingAnOffAlertOnStoresARowAndResetPutsItBackOff() {
        XpPredefinedAlert on = service.update(user, 7L, "apm_error_spike", new XpPredefinedAlert.Update(true, null, null));
        assertTrue(on.enabled());
        assertTrue(on.customized());
        assertFalse(on.defaultEnabled());
        assertEquals(1, rows.size());
        assertTrue(one("apm_error_spike").enabled());
        assertTrue(PredefinedAlertSettingsService.of(service.effective(7L), "apm_error_spike").enabled());
        XpPredefinedAlert reset = service.reset(user, 7L, "apm_error_spike");
        assertFalse(reset.enabled());
        assertFalse(reset.customized());
        assertTrue(rows.isEmpty());
        assertFalse(one("apm_error_spike").enabled());
    }
    @Test
    void switchingADefaultOnApplicationAlertOffIsCustomized() {
        XpPredefinedAlert off = service.update(user, 7L, "port_stopped", new XpPredefinedAlert.Update(false, null, null));
        assertFalse(off.enabled());
        assertTrue(off.customized());
        assertFalse(PredefinedAlertSettingsService.of(service.effective(7L), "port_stopped").enabled());
    }
}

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
/** The security alerts' settings: listed apart, crypto mining on by default, switchable and resettable. */
class CryptoMiningSettingsTest {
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
    @Test
    void listSecurityGivesCryptoMiningOnWithoutASettingsRow() {
        List<XpPredefinedAlert> all = service.listSecurity(user, List.of(7L));
        assertEquals(1, all.size());
        XpPredefinedAlert a = all.get(0);
        assertEquals(7L, a.accountId());
        assertEquals("crypto_mining", a.key());
        assertEquals("Possible crypto mining", a.title());
        assertEquals("CRITICAL", a.severity());
        assertTrue(a.enabled());
        assertTrue(a.defaultEnabled());
        assertTrue(a.email());
        assertFalse(a.customized());
        assertNull(a.threshold());
        assertEquals(25, service.list(user, List.of(7L)).size(), "the built-in list is unchanged");
        assertEquals(6, service.listApplication(user, List.of(7L)).size(), "the application list is unchanged");
    }
    @Test
    void switchingItOffStoresARowAndResetPutsItBackOn() {
        XpPredefinedAlert off = service.update(user, 7L, "crypto_mining", new XpPredefinedAlert.Update(false, null, null));
        assertFalse(off.enabled());
        assertTrue(off.customized());
        assertEquals(1, rows.size());
        assertFalse(service.listSecurity(user, List.of(7L)).get(0).enabled());
        assertTrue(service.listSecurity(user, List.of(7L)).get(0).customized());
        assertFalse(PredefinedAlertSettingsService.of(service.effective(7L), "crypto_mining").enabled());
        XpPredefinedAlert reset = service.reset(user, 7L, "crypto_mining");
        assertTrue(reset.enabled());
        assertFalse(reset.customized());
        assertTrue(rows.isEmpty());
        assertTrue(service.listSecurity(user, List.of(7L)).get(0).enabled());
    }
    @Test
    void ofIsOnWithoutARow() {
        assertTrue(PredefinedAlertSettingsService.of(Map.of(), "crypto_mining").enabled());
        assertTrue(PredefinedAlertSettingsService.of(Map.of(), "crypto_mining").email());
    }
}

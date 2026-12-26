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
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
/** A change that does not set enabled keeps an alert on its default: an off-by-default alert stays off. */
class AppAlertSettingsDefaultOffTest {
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
        service = new PredefinedAlertSettingsService(repo, new PredefinedAlertCatalog(new HealthScoreService()), guard,
                Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC));
    }
    @Test
    void anEmailOnlyChangeOnAnOffByDefaultAlertLeavesItOff() {
        XpPredefinedAlert changed = service.update(user, 7L, "apm_error_spike", new XpPredefinedAlert.Update(null, false, null));
        assertFalse(changed.enabled());
        assertFalse(changed.email());
        assertTrue(changed.customized(), "email is off");
        assertEquals(1, rows.size());
        assertFalse(rows.get(0).isEnabled(), "the stored row keeps the default");
        assertFalse(PredefinedAlertSettingsService.of(service.effective(7L), "apm_error_spike").enabled(), "the evaluator does not run it");
    }
    @Test
    void anEmailOnlyChangeOnAnOnByDefaultAlertLeavesItOn() {
        assertTrue(service.update(user, 7L, "port_stopped", new XpPredefinedAlert.Update(null, false, null)).enabled());
        assertTrue(service.update(user, 7L, "cpu_usage", new XpPredefinedAlert.Update(null, false, null)).enabled());
        assertTrue(PredefinedAlertSettingsService.of(service.effective(7L), "cpu_usage").enabled());
    }
}

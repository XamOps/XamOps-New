package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpPredefinedAlertSetting;
import com.xammer.cloud.xampulse.dto.XpPredefinedAlert;
import com.xammer.cloud.xampulse.exception.XamPulseException;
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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/** The predefined alerts in the Rules tab: each account's own on/off, threshold and email, within each alert's range. */
class PredefinedAlertSettingsServiceTest {

    private final List<XpPredefinedAlertSetting> rows = new ArrayList<>();
    private XpPredefinedAlertSettingRepository repo;
    private XamPulseAccessGuard guard;
    private PredefinedAlertSettingsService service;
    private final ClientUserDetails user = new ClientUserDetails("u", "x", List.of(new SimpleGrantedAuthority("ROLE_XAMOPS")), 1L, 10L, "t");

    @BeforeEach
    void setUp() {
        repo = mock(XpPredefinedAlertSettingRepository.class);
        guard = mock(XamPulseAccessGuard.class);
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
        return service.list(user, List.of(7L)).stream().filter(a -> a.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void everyPredefinedAlertIsListedWithItsDefaults() {
        List<XpPredefinedAlert> all = service.list(user, List.of(7L));
        assertEquals(25, all.size());
        XpPredefinedAlert cpu = one(PredefinedAlertCatalog.CPU_USAGE);
        assertTrue(cpu.enabled());
        assertTrue(cpu.email());
        assertEquals(90.0, cpu.threshold());
        assertEquals("%", cpu.unit());
        assertFalse(cpu.customized());
        assertEquals("CPU busy above 90% (5-minute average); opens an incident when seen 3 times in 15 minutes.", cpu.description());
        assertEquals("No data from a host for 5 minutes; opens an incident at once.", one(PredefinedAlertCatalog.HOST_UNREACHABLE).description());
        assertNull(one(PredefinedAlertCatalog.CONTAINER_DOWN).threshold(), "a container stopping has no threshold");
        XpPredefinedAlert heap = one(PredefinedAlertCatalog.JVM_HEAP);
        assertTrue(heap.enabled(), "on by default, like every predefined alert");
        assertEquals(90.0, heap.threshold());
        assertEquals("%", heap.unit());
        assertEquals(20.0, one(PredefinedAlertCatalog.JVM_GC).threshold());
        XpPredefinedAlert swap = one(PredefinedAlertCatalog.SWAP_USAGE);
        assertFalse(swap.enabled(), "the swap, container-limit and CloudWatch alarm alerts start off");
        assertEquals(20.0, swap.threshold());
        assertFalse(one(PredefinedAlertCatalog.CLOUDWATCH_ALARM).enabled());
        assertNull(one(PredefinedAlertCatalog.CLOUDWATCH_ALARM).threshold());
    }

    @Test
    void anAccountChangesOneAlertWithinItsRangeAndResetsIt() {
        XpPredefinedAlert cpu = service.update(user, 7L, PredefinedAlertCatalog.CPU_USAGE, new XpPredefinedAlert.Update(null, false, 80.0));
        assertEquals(80.0, cpu.threshold());
        assertFalse(cpu.email());
        assertTrue(cpu.enabled(), "a field left out stays as it was");
        assertTrue(cpu.customized());
        assertEquals("CPU busy above 80% (5-minute average); opens an incident when seen 3 times in 15 minutes.", cpu.description());
        assertEquals(new PredefinedAlertSettingsService.Effective(true, 80.0, false),
                PredefinedAlertSettingsService.of(service.effective(7L), PredefinedAlertCatalog.CPU_USAGE));
        assertEquals(10L, rows.get(0).getUpdatedBy());

        XamPulseException out = assertThrows(XamPulseException.class,
                () -> service.update(user, 7L, PredefinedAlertCatalog.DISK_PRESSURE, new XpPredefinedAlert.Update(null, null, 100.0)));
        assertTrue(out.getMessage().contains("between 50 and 99 %"), out.getMessage());
        assertThrows(XamPulseException.class, () -> service.update(user, 7L, PredefinedAlertCatalog.CPU_SPIKE, new XpPredefinedAlert.Update(null, null, 80.0)),
                "a spike has no threshold");
        assertThrows(XamPulseException.class, () -> service.update(user, 7L, "made_up", new XpPredefinedAlert.Update(false, null, null)));

        XpPredefinedAlert back = service.reset(user, 7L, PredefinedAlertCatalog.CPU_USAGE);
        assertEquals(90.0, back.threshold());
        assertTrue(back.email());
        assertFalse(back.customized());
        assertTrue(rows.isEmpty());
        verify(guard, atLeast(3)).require(user, 7L);
    }

    @Test
    void theDefaultThresholdIsStoredAsNoChange() {
        service.update(user, 7L, PredefinedAlertCatalog.MEMORY_USAGE, new XpPredefinedAlert.Update(null, null, 90.0));
        assertNull(rows.get(0).getThreshold(), "90% is the default: nothing to keep");
        assertFalse(one(PredefinedAlertCatalog.MEMORY_USAGE).customized());
        assertEquals(Optional.empty(), Optional.ofNullable(PredefinedAlertSettingsService.of(service.effective(7L), PredefinedAlertCatalog.MEMORY_USAGE).threshold()));
    }
}

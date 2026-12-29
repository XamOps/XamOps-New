package com.xammer.cloud.xampulse.service.security;

import com.xammer.cloud.xampulse.domain.XpHostSecurityAllow;
import com.xammer.cloud.xampulse.dto.XpHostSecurityAllowList;
import com.xammer.cloud.xampulse.dto.XpHostSecurityAllowList.Entry;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpHostSecurityAllowRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HostSecurityAllowListServiceTest {

    private static final Instant NOW = Instant.parse("2026-09-01T10:00:00Z");
    private final List<XpHostSecurityAllow> table = new ArrayList<>();
    private XpHostSecurityAllowRepository repo;
    private HostSecurityAllowListService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        repo = mock(XpHostSecurityAllowRepository.class);
        when(repo.findByCloudAccountIdOrderByKindAscValueAsc(anyLong())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            return table.stream().filter(r -> account.equals(r.getCloudAccountId()))
                    .sorted(Comparator.comparing(XpHostSecurityAllow::getKind).thenComparing(XpHostSecurityAllow::getValue))
                    .toList();
        });
        when(repo.deleteByCloudAccountId(anyLong())).thenAnswer(inv -> {
            Long account = inv.getArgument(0);
            long before = table.size();
            table.removeIf(r -> account.equals(r.getCloudAccountId()));
            return before - table.size();
        });
        when(repo.saveAll(anyIterable())).thenAnswer(inv -> {
            ((Iterable<XpHostSecurityAllow>) inv.getArgument(0)).forEach(table::add);
            return inv.getArgument(0);
        });
        service = new HostSecurityAllowListService(repo, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static XpHostSecurityAllowList lists(List<String> cidrs, List<String> users) {
        return new XpHostSecurityAllowList(cidrs.stream().map(v -> new Entry(v, null)).toList(),
                users.stream().map(v -> new Entry(v, null)).toList());
    }

    @SuppressWarnings("unchecked")
    private static List<String> errors(XamPulseException e) {
        return (List<String>) e.getDetails().get("errors");
    }

    @Test
    void validNetworksAndBareIpsAreStoredNormalised() {
        XpHostSecurityAllowList out = service.replace(7L, new XpHostSecurityAllowList(List.of(
                new Entry(" 203.0.113.7 ", "office VPN"),
                new Entry("198.51.100.77/24", null),
                new Entry("10.0.0.0/8", "  "),
                new Entry("2001:db8::1", null),
                new Entry("2001:db8:abcd::/48", null),
                new Entry("203.0.113.7/32", "duplicate, kept once")),
                List.of(new Entry("deploy", "CI"), new Entry("ec2-user", null))), "admin@example.com");

        assertEquals(List.of("10.0.0.0/8", "198.51.100.0/24", "2001:db8:0:0:0:0:0:1/128", "2001:db8:abcd:0:0:0:0:0/48",
                "203.0.113.7/32"), out.cidrs().stream().map(Entry::value).toList());
        assertEquals("office VPN", out.cidrs().get(4).note());
        assertNull(out.cidrs().get(0).note(), "a blank note is stored as none");
        assertEquals(List.of("deploy", "ec2-user"), out.users().stream().map(Entry::value).toList());
        assertEquals(7, table.size());
        assertTrue(table.stream().allMatch(r -> r.getCloudAccountId() == 7L && NOW.equals(r.getCreatedAt())
                && "admin@example.com".equals(r.getCreatedBy())));
        assertEquals(out, service.list(7L));
    }

    @Test
    void replaceDeletesAndFlushesBeforeInserting() {
        service.replace(7L, lists(List.of("203.0.113.0/24"), List.of("deploy")), "a");
        service.replace(7L, lists(List.of("203.0.113.0/24"), List.of()), "b");
        InOrder order = inOrder(repo);
        order.verify(repo).deleteByCloudAccountId(7L);
        order.verify(repo).flush();
        order.verify(repo).saveAll(anyIterable());
        assertEquals(1, table.size());
        assertEquals("b", table.get(0).getCreatedBy());
    }

    @Test
    void invalidNetworksAreAllRejectedAndNothingIsWritten() {
        XamPulseException e = assertThrows(XamPulseException.class, () -> service.replace(7L, lists(
                List.of("0.0.0.0/0", "10.0.0.0/4", "office.example.com", "1.2.3.999", "1.2.3.4/33", "2001:db8::/16",
                        "1.2.3.4/x", "1.2.3.4/24/8", ""),
                List.of()), "admin"));
        assertEquals("XP_INVALID_REQUEST", e.getCode());
        assertEquals(400, e.getHttpStatus());
        assertEquals(9, errors(e).size());
        assertEquals(errors(e).get(0), e.getMessage());
        verify(repo, never()).deleteByCloudAccountId(anyLong());
        verify(repo, never()).saveAll(anyIterable());
    }

    @Test
    void invalidUsersNotesAndOverLimitListsAreAllRejected() {
        List<Entry> tooMany = IntStream.range(0, 101).mapToObj(i -> new Entry("10.0." + (i / 200) + "." + i, null)).toList();
        List<Entry> users = List.of(new Entry("-rf", null), new Entry("bob smith", null), new Entry("a".repeat(65), null),
                new Entry("ok", "x".repeat(201)), new Entry("fine", "line\nbreak"), new Entry("$(id)", null));
        XamPulseException e = assertThrows(XamPulseException.class,
                () -> service.replace(7L, new XpHostSecurityAllowList(tooMany, users), "admin"));
        List<String> errors = errors(e);
        assertTrue(errors.contains("At most 100 networks."));
        assertEquals(4, errors.stream().filter(m -> m.startsWith("User ")).count());
        assertEquals(2, errors.stream().filter(m -> m.startsWith("A note")).count());
        assertEquals(7, errors.size());
        verify(repo, never()).saveAll(anyIterable());

        List<Entry> manyUsers = IntStream.range(0, 101).mapToObj(i -> new Entry("u" + i, null)).toList();
        XamPulseException e2 = assertThrows(XamPulseException.class,
                () -> service.replace(7L, new XpHostSecurityAllowList(List.of(), manyUsers), "admin"));
        assertEquals(List.of("At most 100 users."), errors(e2));
    }

    @Test
    void validUserNamesAreAccepted() {
        XpHostSecurityAllowList out = service.replace(7L, lists(List.of(),
                List.of("root", "_svc", "jane.doe", "jane@corp", "build-agent", "A".repeat(64))), "admin");
        assertEquals(6, out.users().size());
    }

    @Test
    void anEmptyRequestClearsTheLists() {
        service.replace(7L, lists(List.of("203.0.113.0/24"), List.of("deploy")), "a");
        XpHostSecurityAllowList out = service.replace(7L, new XpHostSecurityAllowList(null, null), "a");
        assertTrue(out.cidrs().isEmpty() && out.users().isEmpty());
        assertTrue(table.isEmpty());
    }

    @Test
    void allowsIpInsideTheNetworkOnly() {
        service.replace(7L, lists(List.of("203.0.113.0/24", "2001:db8::/32", "198.51.100.9"), List.of()), "a");
        HostSecurityAllowListService.AllowList allow = service.matcher(7L);
        assertTrue(allow.allowsIp("203.0.113.200"));
        assertTrue(allow.allowsIp("2001:db8:1::5"));
        assertTrue(allow.allowsIp("198.51.100.9"));
        assertFalse(allow.allowsIp("203.0.114.1"));
        assertFalse(allow.allowsIp("198.51.100.10"));
        assertFalse(allow.allowsIp("2001:db9::1"));
        assertFalse(allow.allowsIp(null));
        assertFalse(allow.allowsIp(""));
        assertFalse(allow.allowsIp("[REDACTED]"));
        assertFalse(allow.allowsIp("203.0.113.999"));
    }

    @Test
    void aHostnameLikeStringNeverMatchesAndIsNeverResolved() {
        service.replace(7L, lists(List.of("0.0.0.0/8", "127.0.0.0/8"), List.of()), "a");
        HostSecurityAllowListService.AllowList allow = service.matcher(7L);
        // "localhost" would resolve to 127.0.0.1 if it were looked up.
        assertFalse(allow.allowsIp("localhost"));
        assertFalse(allow.allowsIp("ip-10-0-0-5.ec2.internal"));
        assertFalse(allow.allowsIp("0"));
        assertNull(HostSecurityAllowListService.parseIp("localhost"));
        assertNull(HostSecurityAllowListService.normaliseCidr("localhost/32"));
    }

    @Test
    void allowsUserExactlyAndCaseSensitively() {
        service.replace(7L, lists(List.of(), List.of("deploy")), "a");
        HostSecurityAllowListService.AllowList allow = service.matcher(7L);
        assertTrue(allow.allowsUser("deploy"));
        assertFalse(allow.allowsUser("Deploy"));
        assertFalse(allow.allowsUser("deploy2"));
        assertFalse(allow.allowsUser(null));
    }

    @Test
    void oneAccountsListNeverMatchesForAnother() {
        service.replace(7L, lists(List.of("203.0.113.0/24"), List.of("deploy")), "a");
        HostSecurityAllowListService.AllowList other = service.matcher(8L);
        assertFalse(other.allowsIp("203.0.113.5"));
        assertFalse(other.allowsUser("deploy"));
        assertTrue(other.isEmpty());
        assertTrue(service.list(8L).cidrs().isEmpty());
        // Replacing account 8 leaves account 7 untouched.
        service.replace(8L, lists(List.of("198.51.100.0/24"), List.of()), "b");
        assertTrue(service.matcher(7L).allowsIp("203.0.113.5"));
        assertFalse(service.matcher(7L).allowsIp("198.51.100.5"));
        assertFalse(service.matcher(8L).allowsIp("203.0.113.5"));
    }

    @Test
    void aRowOfAnotherAccountReturnedByTheRepositoryIsIgnored() {
        XpHostSecurityAllow foreign = new XpHostSecurityAllow();
        foreign.setCloudAccountId(9L);
        foreign.setKind(XpHostSecurityAllow.KIND_USER);
        foreign.setValue("intruder");
        when(repo.findByCloudAccountIdOrderByKindAscValueAsc(7L)).thenReturn(List.of(foreign));
        assertFalse(service.matcher(7L).allowsUser("intruder"));
        assertTrue(service.list(7L).users().isEmpty());
    }
}

package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpChangeIngestToken;
import com.xammer.cloud.xampulse.dto.XpChangeToken;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpChangeIngestTokenRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChangeIngestTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");
    private static final long A = 7L;
    private static final long B = 8L;

    /** An in-memory repository with the finders' real semantics. */
    private final List<XpChangeIngestToken> rows = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong(1);
    private final XpChangeIngestTokenRepository repo = mock(XpChangeIngestTokenRepository.class);
    private final XamPulseAccessGuard guard = mock(XamPulseAccessGuard.class);
    private final ClientUserDetails user = mock(ClientUserDetails.class);
    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private ChangeIngestTokenService service;

    @BeforeEach
    void setUp() {
        when(user.getUsername()).thenReturn("admin@example.com");
        when(repo.save(any())).thenAnswer(inv -> {
            XpChangeIngestToken t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(ids.getAndIncrement());
                rows.add(t);
            }
            return t;
        });
        when(repo.findByTokenHashAndRevokedAtIsNull(anyString())).thenAnswer(inv -> rows.stream()
                .filter(t -> t.getTokenHash().equals(inv.getArgument(0)) && t.getRevokedAt() == null).findFirst());
        when(repo.countByCloudAccountIdAndRevokedAtIsNull(anyLong())).thenAnswer(inv -> rows.stream()
                .filter(t -> t.getCloudAccountId().equals(inv.getArgument(0)) && t.getRevokedAt() == null).count());
        when(repo.findByCloudAccountIdAndRevokedAtIsNullOrderByCreatedAtDesc(anyLong())).thenAnswer(inv -> rows.stream()
                .filter(t -> t.getCloudAccountId().equals(inv.getArgument(0)) && t.getRevokedAt() == null).toList());
        when(repo.findByIdAndCloudAccountIdIn(anyLong(), anyCollection())).thenAnswer(inv -> {
            Collection<Long> in = inv.getArgument(1);
            return rows.stream().filter(t -> t.getId().equals(inv.getArgument(0)) && in.contains(t.getCloudAccountId())).findFirst();
        });
        when(repo.touchLastUsed(anyLong(), any())).thenAnswer(inv -> {
            int n = 0;
            for (XpChangeIngestToken t : rows) {
                if (t.getId().equals(inv.getArgument(0)) && t.getRevokedAt() == null) {
                    t.setLastUsedAt(inv.getArgument(1));
                    n++;
                }
            }
            return n;
        });
        CloudAccount a = new CloudAccount();
        a.setId(A);
        when(guard.accessibleAccounts(user)).thenReturn(List.of(a));
        when(guard.require(eq(user), eq(B))).thenThrow(XamPulseException.notFound());
        service = new ChangeIngestTokenService(repo, guard, clock);
    }

    @Test
    void theTokenIsShownOnceAndOnlyItsHashIsStored() {
        XpChangeToken created = service.create(user, A, "  GitHub Actions  ");
        assertThat(created.token()).matches("^xpc_[A-Za-z0-9_-]{43}$");
        assertThat(created.name()).isEqualTo("GitHub Actions");
        assertThat(created.prefix()).isEqualTo(created.token().substring(4, 12));
        assertThat(created.createdBy()).isEqualTo("admin@example.com");
        assertThat(created.createdAt()).isEqualTo(NOW);
        XpChangeIngestToken stored = rows.get(0);
        assertThat(stored.getTokenHash()).hasSize(64).isEqualTo(ChangeIngestTokenService.sha256Hex(created.token()))
                .isNotEqualTo(created.token());
        List<XpChangeToken> listed = service.list(user, A);
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0).token()).isNull();
        assertThat(listed.get(0).prefix()).isEqualTo(created.prefix());
    }

    @Test
    void theAccountGuardIsApplied() {
        assertThrows(XamPulseException.class, () -> service.create(user, B, "ci"));
        assertThrows(XamPulseException.class, () -> service.list(user, B));
        assertThat(rows).isEmpty();
    }

    @Test
    void theEleventhActiveTokenIsRefused() {
        for (int i = 0; i < 10; i++) {
            service.create(user, A, "ci " + i);
        }
        XamPulseException e = assertThrows(XamPulseException.class, () -> service.create(user, A, "one more"));
        assertThat(e.getHttpStatus()).isEqualTo(400);
        service.revoke(user, rows.get(0).getId());
        assertThat(service.create(user, A, "after a revoke").token()).isNotNull();
    }

    @Test
    void theNameIsRequiredAndBounded() {
        assertThrows(XamPulseException.class, () -> service.create(user, A, "  "));
        assertThrows(XamPulseException.class, () -> service.create(user, A, null));
        assertThrows(XamPulseException.class, () -> service.create(user, A, "n".repeat(81)));
    }

    @Test
    void aValidTokenAuthenticatesToItsAccountAndARevokedOneDoesNot() {
        XpChangeToken created = service.create(user, A, "ci");
        Optional<ChangeIngestTokenService.Authenticated> auth = service.authenticate(created.token());
        assertThat(auth).contains(new ChangeIngestTokenService.Authenticated(A, created.id()));
        service.revoke(user, created.id());
        assertThat(rows.get(0).getRevokedAt()).isEqualTo(NOW);
        assertThat(service.authenticate(created.token())).isEmpty();
    }

    @Test
    void unknownAndMalformedTokensDoNotAuthenticate() {
        service.create(user, A, "ci");
        assertThat(service.authenticate("xpc_" + "a".repeat(43))).isEmpty();
        assertThat(service.authenticate("not-a-token")).isEmpty();
        assertThat(service.authenticate(null)).isEmpty();
        assertThat(service.authenticate(rows.get(0).getTokenHash())).as("the stored hash is not a credential").isEmpty();
    }

    @Test
    void revokingAnotherAccountsTokenIs404() {
        XpChangeIngestToken other = new XpChangeIngestToken();
        other.setCloudAccountId(B);
        other.setName("theirs");
        other.setTokenHash("h".repeat(64));
        other.setTokenPrefix("abcdefgh");
        other.setCreatedAt(NOW);
        repo.save(other);
        XamPulseException e = assertThrows(XamPulseException.class, () -> service.revoke(user, other.getId()));
        assertThat(e.getHttpStatus()).isEqualTo(404);
        assertThat(other.getRevokedAt()).isNull();
        assertThrows(XamPulseException.class, () -> service.revoke(user, 999L));
    }

    @Test
    void lastUseIsRecordedAtMostEveryFiveMinutes() {
        XpChangeToken created = service.create(user, A, "ci");
        service.authenticate(created.token());
        assertThat(rows.get(0).getLastUsedAt()).isEqualTo(NOW);
        service = new ChangeIngestTokenService(repo, guard, Clock.fixed(NOW.plusSeconds(120), ZoneOffset.UTC));
        service.authenticate(created.token());
        assertThat(rows.get(0).getLastUsedAt()).isEqualTo(NOW);
        service = new ChangeIngestTokenService(repo, guard, Clock.fixed(NOW.plusSeconds(301), ZoneOffset.UTC));
        service.authenticate(created.token());
        assertThat(rows.get(0).getLastUsedAt()).isEqualTo(NOW.plusSeconds(301));
    }

    @Test
    void aRevokeThatLandsDuringAuthenticationStaysRevoked() {
        XpChangeToken created = service.create(user, A, "ci");
        XpChangeIngestToken stored = rows.get(0);
        // The lookup hands back a detached copy; the admin's revoke commits before the last-used update runs.
        when(repo.findByTokenHashAndRevokedAtIsNull(anyString())).thenAnswer(inv -> {
            XpChangeIngestToken copy = new XpChangeIngestToken();
            copy.setId(stored.getId());
            copy.setCloudAccountId(stored.getCloudAccountId());
            copy.setName(stored.getName());
            copy.setTokenHash(stored.getTokenHash());
            copy.setTokenPrefix(stored.getTokenPrefix());
            copy.setCreatedAt(stored.getCreatedAt());
            service.revoke(user, stored.getId());
            return Optional.of(copy);
        });
        service.authenticate(created.token());
        assertThat(stored.getRevokedAt()).isEqualTo(NOW);
        assertThat(stored.getLastUsedAt()).as("the update skips a revoked row").isNull();
        verify(repo, times(2)).save(any()); // create and revoke; authenticate never merges the entity
        assertThat(service.list(user, A)).isEmpty();
    }
}

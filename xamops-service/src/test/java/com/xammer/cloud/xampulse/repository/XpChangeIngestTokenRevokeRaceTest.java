package com.xammer.cloud.xampulse.repository;

import com.xammer.cloud.xampulse.domain.XpChangeIngestToken;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The race between an ingest call recording a token's last use and an admin revoking it, against a real database:
 * the ingest call read the token as active, then the revoke commits, then the last-used update runs.
 */
@DataJpaTest
@ContextConfiguration(classes = XpChangeIngestTokenRevokeRaceTest.XpChangeTokenRaceJpaConfig.class)
@TestPropertySource(properties = {
        "spring.autoconfigure.exclude=",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:xp-change-token-race;DB_CLOSE_DELAY=-1"
})
class XpChangeIngestTokenRevokeRaceTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"com.xammer.cloud.domain", "com.xammer.cloud.xampulse.domain"})
    static class XpChangeTokenRaceJpaConfig { // a unique name: XamPulseWiringTest rejects two XamPulse classes sharing one
    }

    @Autowired
    XpChangeIngestTokenRepository tokens;

    @Autowired
    EntityManager em;

    private final Instant created = Instant.parse("2026-12-29T10:00:00Z");
    private final Instant revokedAt = created.plusSeconds(600);
    private final Instant usedAt = created.plusSeconds(601);

    @Test
    void theLastUseUpdateAfterAConcurrentRevokeLeavesTheTokenRevoked() {
        XpChangeIngestToken t = tokens.saveAndFlush(token("a".repeat(64)));
        em.clear();
        // The ingest call's read: the token is active.
        XpChangeIngestToken seen = tokens.findByTokenHashAndRevokedAtIsNull("a".repeat(64)).orElseThrow();
        em.detach(seen);
        revoke(t.getId());
        // The ingest call's last-used update, after the revoke committed.
        assertEquals(0, tokens.touchLastUsed(seen.getId(), usedAt), "a revoked row is not updated");
        XpChangeIngestToken back = tokens.findById(t.getId()).orElseThrow();
        assertEquals(revokedAt, back.getRevokedAt());
        assertNull(back.getLastUsedAt());
        assertTrue(tokens.findByTokenHashAndRevokedAtIsNull("a".repeat(64)).isEmpty(), "it no longer authenticates");
        assertTrue(tokens.findByCloudAccountIdAndRevokedAtIsNullOrderByCreatedAtDesc(7L).isEmpty(), "nor is it listed");
    }

    @Test
    void savingTheDetachedTokenInsteadWouldHaveUndoneTheRevoke() {
        // Why authenticate() no longer calls save(): the merge writes the stale revoked_at = NULL back.
        XpChangeIngestToken t = tokens.saveAndFlush(token("b".repeat(64)));
        em.clear();
        XpChangeIngestToken seen = tokens.findByTokenHashAndRevokedAtIsNull("b".repeat(64)).orElseThrow();
        em.detach(seen);
        revoke(t.getId());
        seen.setLastUsedAt(usedAt);
        tokens.saveAndFlush(seen);
        em.clear();
        assertNull(tokens.findById(t.getId()).orElseThrow().getRevokedAt());
    }

    @Test
    void anActiveTokensLastUseIsRecordedAndNothingElseChanges() {
        XpChangeIngestToken t = tokens.saveAndFlush(token("c".repeat(64)));
        em.clear();
        assertEquals(1, tokens.touchLastUsed(t.getId(), usedAt));
        XpChangeIngestToken back = tokens.findById(t.getId()).orElseThrow();
        assertEquals(usedAt, back.getLastUsedAt());
        assertNull(back.getRevokedAt());
        assertEquals("ci", back.getName());
        assertEquals(created, back.getCreatedAt());
    }

    /** The admin's revoke, committed on its own. */
    private void revoke(Long id) {
        XpChangeIngestToken r = tokens.findById(id).orElseThrow();
        r.setRevokedAt(revokedAt);
        tokens.saveAndFlush(r);
        em.clear();
    }

    private XpChangeIngestToken token(String hash) {
        XpChangeIngestToken t = new XpChangeIngestToken();
        t.setCloudAccountId(7L);
        t.setName("ci");
        t.setTokenHash(hash);
        t.setTokenPrefix("abcdefgh");
        t.setCreatedAt(created);
        return t;
    }
}

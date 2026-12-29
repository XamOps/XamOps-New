package com.xammer.cloud.xampulse.service.change;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpChangeIngestToken;
import com.xammer.cloud.xampulse.dto.XpChangeToken;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpChangeIngestTokenRepository;
import com.xammer.cloud.xampulse.service.query.XamPulseAccessGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Tokens CI/CD pipelines use to post changes. A token is {@code xpc_} and 32 random bytes in base64url; only its
 * SHA-256 hex and an 8-character display prefix are stored, and the raw value is returned once, by {@link #create}.
 * Management runs as the signed-in user inside the accounts the user may reach; {@link #authenticate} is the ingest
 * endpoint's check and names the account the token belongs to. Tokens and hashes are never logged.
 */
@Service("xpChangeIngestTokenService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ChangeIngestTokenService {

    static final String PREFIX = "xpc_";
    static final int MAX_ACTIVE = 10;
    static final int MAX_NAME = 80;
    static final Duration LAST_USED_EVERY = Duration.ofMinutes(5);
    /** xpc_ and 43 base64url characters; anything else is refused before a lookup. */
    private static final Pattern FORMAT = Pattern.compile("^xpc_[A-Za-z0-9_-]{43}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The account and token a valid bearer token belongs to. */
    public record Authenticated(long accountId, long tokenId) {}

    private final XpChangeIngestTokenRepository repo;
    private final XamPulseAccessGuard guard;
    private final Clock clock;

    @Autowired
    public ChangeIngestTokenService(XpChangeIngestTokenRepository repo, XamPulseAccessGuard guard) {
        this(repo, guard, Clock.systemUTC());
    }

    ChangeIngestTokenService(XpChangeIngestTokenRepository repo, XamPulseAccessGuard guard, Clock clock) {
        this.repo = repo;
        this.guard = guard;
        this.clock = clock;
    }

    public List<XpChangeToken> list(ClientUserDetails user, Long accountId) {
        guard.require(user, accountId);
        return repo.findByCloudAccountIdAndRevokedAtIsNullOrderByCreatedAtDesc(accountId).stream().map(t -> dto(t, null)).toList();
    }

    public XpChangeToken create(ClientUserDetails user, Long accountId, String name) {
        guard.require(user, accountId);
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw XamPulseException.invalid("name must be 1 to " + MAX_NAME + " characters.");
        }
        if (repo.countByCloudAccountIdAndRevokedAtIsNull(accountId) >= MAX_ACTIVE) {
            throw XamPulseException.invalid("An account can have at most " + MAX_ACTIVE + " active change tokens. Revoke one first.");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        XpChangeIngestToken t = new XpChangeIngestToken();
        t.setCloudAccountId(accountId);
        t.setName(n);
        t.setTokenHash(sha256Hex(token));
        t.setTokenPrefix(token.substring(PREFIX.length(), PREFIX.length() + 8));
        t.setCreatedBy(user == null ? null : user.getUsername());
        t.setCreatedAt(clock.instant());
        return dto(repo.save(t), token);
    }

    /** Revokes a token in one of the user's accounts and returns that account; any other id is the uniform 404. */
    public Long revoke(ClientUserDetails user, Long id) {
        List<Long> accessible = guard.accessibleAccounts(user).stream().map(CloudAccount::getId).toList();
        if (id == null || accessible.isEmpty()) {
            throw XamPulseException.notFound();
        }
        XpChangeIngestToken t = repo.findByIdAndCloudAccountIdIn(id, accessible).orElseThrow(XamPulseException::notFound);
        if (t.getRevokedAt() == null) {
            t.setRevokedAt(clock.instant());
            repo.save(t);
        }
        return t.getCloudAccountId();
    }

    /** The account of an active token, or empty. Records the last use at most once per five minutes. */
    public Optional<Authenticated> authenticate(String bearer) {
        if (bearer == null || !FORMAT.matcher(bearer).matches()) {
            return Optional.empty();
        }
        String hash = sha256Hex(bearer);
        Optional<XpChangeIngestToken> found = repo.findByTokenHashAndRevokedAtIsNull(hash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        XpChangeIngestToken t = found.get();
        if (t.getRevokedAt() != null || t.getTokenHash() == null
                || !MessageDigest.isEqual(t.getTokenHash().getBytes(StandardCharsets.US_ASCII), hash.getBytes(StandardCharsets.US_ASCII))) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (t.getLastUsedAt() == null || t.getLastUsedAt().plus(LAST_USED_EVERY).isBefore(now)) {
            try {
                // A targeted update, not save(t): merging the entity read above would write its revoked_at = NULL
                // over a revoke committed since.
                repo.touchLastUsed(t.getId(), now);
            } catch (RuntimeException ignored) {
                // The last-used time is informational: a failed update must not refuse a valid token.
            }
        }
        return Optional.of(new Authenticated(t.getCloudAccountId(), t.getId()));
    }

    static String sha256Hex(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static XpChangeToken dto(XpChangeIngestToken t, String token) {
        return new XpChangeToken(t.getId(), t.getCloudAccountId(), t.getName(), t.getTokenPrefix(), t.getCreatedAt(), t.getCreatedBy(),
                t.getLastUsedAt(), token);
    }
}

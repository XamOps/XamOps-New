package com.xammer.cloud.security;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.repository.UserCloudAccountAccessRepository;
import com.xammer.cloud.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * Single place to answer "may this user touch this CloudAccount?".
 *
 * The rules here are deliberately identical to
 * {@code AccountHealthController.accessibleAccounts} and
 * {@code AccountManagerController}:
 *
 * <ol>
 *   <li>Platform admins (SUPER_ADMIN / XAMOPS_ADMIN / BILLOPS_ADMIN) may reach any account.</li>
 *   <li>A user with explicit rows in {@code user_cloud_account_access} is restricted to
 *       exactly those accounts — an explicit grant list is a whitelist, not an addition
 *       to the client-wide default.</li>
 *   <li>A primary ("root") user, i.e. one with no {@code createdBy}, implicitly holds
 *       access to every account belonging to their own client.</li>
 *   <li>Everyone else: denied.</li>
 * </ol>
 *
 * Callers that run outside a servlet request thread (WebSocket handlers, async tasks)
 * cannot rely on {@code ImpersonationContext}, which is a ThreadLocal populated by
 * {@code ImpersonationFilter} during the HTTP request. Those callers get the rules above
 * evaluated against the real authenticated user, which is the conservative choice.
 *
 * TODO: migrate AccountHealthController and AccountManagerController onto this service so
 * the rule lives in exactly one place. Left alone for now to avoid changing their behaviour.
 */
@Service
public class CloudAccountAccessService {

    private static final Logger log = LoggerFactory.getLogger(CloudAccountAccessService.class);

    private final UserRepository userRepository;
    private final UserCloudAccountAccessRepository userCloudAccountAccessRepository;
    private final CloudAccountRepository cloudAccountRepository;

    public CloudAccountAccessService(UserRepository userRepository,
            UserCloudAccountAccessRepository userCloudAccountAccessRepository,
            CloudAccountRepository cloudAccountRepository) {
        this.userRepository = userRepository;
        this.userCloudAccountAccessRepository = userCloudAccountAccessRepository;
        this.cloudAccountRepository = cloudAccountRepository;
    }

    /**
     * Resolves a CloudAccount by primary key and asserts the caller may use it.
     *
     * <p>
     * The AutoSpotting controllers take {@code accountId} as a path variable and passed it
     * straight to the service layer, so any authenticated user — and before the
     * SecurityConfig change, any unauthenticated one — could drive spot infrastructure in
     * another tenant's cloud account by incrementing an integer. This is the single
     * chokepoint those endpoints now go through.
     *
     * <p>
     * "Not found" and "not yours" both raise {@link AccessDeniedException} with the same
     * message on purpose. Distinguishing them turns the endpoint into an oracle for which
     * account IDs exist, which is most of the value of the original IDOR.
     *
     * @throws AccessDeniedException if the caller is absent, the account does not exist, or
     *                               the caller is not entitled to it.
     */
    public CloudAccount requireAccess(ClientUserDetails userDetails, Long cloudAccountId) {
        if (userDetails == null) {
            // Reachable if an endpoint is left in the permitAll list by mistake; failing
            // closed here means the guard does not depend on SecurityConfig being right.
            throw new AccessDeniedException("Authentication required.");
        }
        if (cloudAccountId == null) {
            throw new AccessDeniedException("Account not found or access denied.");
        }

        CloudAccount account = cloudAccountRepository.findById(cloudAccountId).orElse(null);
        if (account == null || !canAccess(userDetails, account)) {
            log.warn("Denied account access: user={} requested cloudAccountId={}",
                    userDetails.getId(), cloudAccountId);
            throw new AccessDeniedException("Account not found or access denied.");
        }
        return account;
    }

    /**
     * String-identifier variant, for the GCP and Azure endpoints whose {@code accountId} is
     * either a provider account identifier (GCP project, Azure subscription) or a numeric
     * primary key.
     *
     * <p>
     * The resolution order matches {@code GcpAutoSpottingService.resolveAccount} so guarded
     * endpoints keep accepting the identifiers the frontend already sends. The difference is
     * that the result is then checked against the caller's entitlement, and that the numeric
     * fallback cannot be used to reach an account the caller does not hold.
     *
     * @throws AccessDeniedException if the identifier resolves to nothing the caller may use.
     */
    public CloudAccount requireAccessByIdentifier(ClientUserDetails userDetails, String identifier) {
        if (userDetails == null) {
            throw new AccessDeniedException("Authentication required.");
        }
        if (identifier == null || identifier.isBlank()) {
            throw new AccessDeniedException("Account not found or access denied.");
        }

        CloudAccount byProvider = cloudAccountRepository.findByProviderAccountId(identifier).orElse(null);
        if (byProvider != null && canAccess(userDetails, byProvider)) {
            return byProvider;
        }

        // Numeric fallback, preserved from the original resolver.
        try {
            CloudAccount byId = cloudAccountRepository.findById(Long.parseLong(identifier)).orElse(null);
            if (byId != null && canAccess(userDetails, byId)) {
                return byId;
            }
        } catch (NumberFormatException ignored) {
            // Not a primary key; the provider lookup above was the only option.
        }

        log.warn("Denied account access: user={} requested account identifier", userDetails.getId());
        throw new AccessDeniedException("Account not found or access denied.");
    }

    /**
     * AWS-only variant for endpoints whose {@code accountId} is the 12-digit AWS account
     * number (the frontend's {@code AccountDto.id} for AWS), not a primary key.
     *
     * <p>
     * The value is trimmed and must be 1-12 digits. It is tried left-padded to 12 digits
     * first, then as given, so an account stored as {@code 012345678901} resolves from
     * either form. Only rows whose provider is AWS are considered, so an AWS endpoint can
     * never act on a GCP or Azure row that happens to share the identifier, and there is no
     * primary-key fallback.
     *
     * <p>
     * Invalid, unknown and not-yours all raise the same message, for the reason given on
     * {@link #requireAccess(ClientUserDetails, Long)}.
     *
     * @throws AccessDeniedException if the caller is absent or the identifier does not
     *                               resolve to an AWS account the caller may use.
     */
    public CloudAccount requireAwsAccess(ClientUserDetails userDetails, String awsAccountId) {
        if (userDetails == null) {
            throw new AccessDeniedException("Authentication required.");
        }

        String padded = normalizeAwsAccountId(awsAccountId);
        CloudAccount account = null;
        if (padded != null) {
            account = java.util.stream.Stream.of(padded, awsAccountId.trim())
                    .distinct()
                    .flatMap(candidate -> cloudAccountRepository.findByAwsAccountId(candidate).stream())
                    .filter(a -> a != null && "AWS".equalsIgnoreCase(a.getProvider()))
                    .findFirst()
                    .orElse(null);
        }

        if (account == null || !canAccess(userDetails, account)) {
            log.warn("Denied AWS account access: user={} requested AWS account identifier", userDetails.getId());
            throw new AccessDeniedException("Account not found or access denied.");
        }
        return account;
    }

    /**
     * @return the trimmed value left-padded with zeros to 12 digits, or {@code null} unless
     *         it is 1-12 ASCII digits.
     */
    static String normalizeAwsAccountId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.matches("^[0-9]{1,12}$")) {
            return null;
        }
        return "0".repeat(12 - trimmed.length()) + trimmed;
    }

    /**
     * @return true only if {@code userDetails} is entitled to operate on {@code account}.
     *         Fails closed on any missing input.
     */
    public boolean canAccess(ClientUserDetails userDetails, CloudAccount account) {
        if (userDetails == null || account == null || account.getId() == null) {
            return false;
        }

        if (isPlatformAdmin(userDetails)) {
            return true;
        }

        Long userId = userDetails.getId();
        if (userId == null) {
            return false;
        }

        List<Long> mappedAccountIds = userCloudAccountAccessRepository.findCloudAccountIdsByUserId(userId);
        if (!mappedAccountIds.isEmpty()) {
            // An explicit grant list is exhaustive — no client-wide fallback.
            return mappedAccountIds.contains(account.getId());
        }

        Optional<User> user = userRepository.findById(userId);
        if (user.isEmpty() || user.get().getCreatedBy() != null) {
            // Sub-user with no explicit grants holds no account access.
            return false;
        }

        Long callerClientId = userDetails.getClientId();
        Long accountClientId = account.getClient() != null ? account.getClient().getId() : null;
        if (callerClientId == null || accountClientId == null) {
            log.warn("Denying account access: unresolved client (caller={}, account={})",
                    callerClientId, accountClientId);
            return false;
        }
        return callerClientId.equals(accountClientId);
    }

    /**
     * The accounts a restricted caller may use, for endpoints that list data client-wide by
     * client id rather than resolving one account.
     *
     * <p>
     * Same rules as {@link #canAccess}: empty means unrestricted (platform admin, or a primary
     * user, who holds every account of their own client); otherwise the exhaustive list, which
     * is empty for a sub-user with no grants. Only accounts of the caller's own client are
     * returned, so a client-scoped caller never receives an id it would then be refused.
     *
     * @throws AccessDeniedException if the caller is absent.
     */
    public Optional<List<CloudAccount>> restrictedAccounts(ClientUserDetails userDetails) {
        if (userDetails == null) {
            throw new AccessDeniedException("Authentication required.");
        }
        if (isPlatformAdmin(userDetails)) {
            return Optional.empty();
        }
        Long userId = userDetails.getId();
        if (userId == null) {
            return Optional.of(List.of());
        }
        List<Long> mappedAccountIds = userCloudAccountAccessRepository.findCloudAccountIdsByUserId(userId);
        if (!mappedAccountIds.isEmpty()) {
            Long callerClientId = userDetails.getClientId();
            return Optional.of(cloudAccountRepository.findAllById(mappedAccountIds).stream()
                    .filter(a -> a.getClient() != null && callerClientId != null
                            && callerClientId.equals(a.getClient().getId()))
                    .toList());
        }
        Optional<User> user = userRepository.findById(userId);
        if (user.isEmpty() || user.get().getCreatedBy() != null) {
            return Optional.of(List.of());
        }
        return Optional.empty();
    }

    /**
     * Narrows a client-scoped account selection (one provider account id, a comma-separated
     * list, or null/blank for "all") to the caller's grants.
     *
     * <p>
     * Unrestricted callers get the selection back unchanged, so client-wide resolution still
     * applies to them. For a restricted caller, "all" becomes the explicit comma-separated list
     * of granted provider account ids, and any named id outside the grants is refused. Ids are
     * compared case-insensitively (Azure subscription GUIDs arrive in either case).
     *
     * @throws AccessDeniedException if the caller is absent, holds no accounts, or names an
     *                               account outside their grants.
     */
    public String narrowToGrants(ClientUserDetails userDetails, String requested) {
        Optional<List<CloudAccount>> restricted = restrictedAccounts(userDetails);
        if (restricted.isEmpty()) {
            return requested;
        }
        List<String> allowed = restricted.get().stream()
                .map(CloudAccount::getProviderAccountId)
                .filter(java.util.Objects::nonNull)
                .toList();
        if (allowed.isEmpty()) {
            throw new AccessDeniedException("Account not found or access denied.");
        }
        if (requested == null || requested.isBlank()) {
            return String.join(",", allowed);
        }
        for (String part : requested.split(",")) {
            String id = part.trim();
            if (!id.isEmpty() && allowed.stream().noneMatch(a -> a.equalsIgnoreCase(id))) {
                log.warn("Denied account access: user={} requested an account outside their grants",
                        userDetails.getId());
                throw new AccessDeniedException("Account not found or access denied.");
            }
        }
        return requested;
    }

    /**
     * SEC-9 customer-facing interim for the two sensitive console endpoints (access-graph, health).
     * Layered ON TOP of {@link #requireAccessByIdentifier} (which already closed the cross-tenant
     * IDOR), this admits the account's <em>primary</em> user — {@code createdBy == null}, the same
     * root-user semantics {@link #canAccess} uses — and platform staff, while refusing the read-only
     * and trial sub-users SEC-9 targets (they carry a {@code createdBy}). It is an interim, not SEC-9
     * itself: it does not model per-feature authorities (view-query-text vs manage-agents) and does
     * not stop a staff "Login as" of the primary user. Swap it for the real {@code @PreAuthorize}
     * authority when SEC-9 lands.
     *
     * @throws AccessDeniedException if the caller is absent or is not a primary user / platform admin.
     */
    public void requirePrimaryUser(ClientUserDetails userDetails, CloudAccount account) {
        if (userDetails == null) {
            throw new AccessDeniedException("Authentication required.");
        }
        if (isPlatformAdmin(userDetails)) {
            return; // internal staff — may validate / demo
        }
        Long userId = userDetails.getId();
        if (userId != null) {
            Optional<User> user = userRepository.findById(userId);
            if (user.isPresent() && user.get().getCreatedBy() == null) {
                return; // account's primary (root) user — the customer-usable interim
            }
        }
        log.warn("Denied governance endpoint: user={} is not a primary user of account {}",
                userId, account != null ? account.getId() : null);
        throw new AccessDeniedException("Account not found or access denied.");
    }

    private boolean isPlatformAdmin(ClientUserDetails userDetails) {
        return userDetails.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(role -> "ROLE_SUPER_ADMIN".equals(role)
                        || "ROLE_XAMOPS_ADMIN".equals(role)
                        || "ROLE_BILLOPS_ADMIN".equals(role));
    }
}

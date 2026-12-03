package com.xammer.cloud.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who may read the Kytte proxy ({@code /api/xamops/kytte/**}), which returns Xammer's own agent
 * traces and issues.
 *
 * <p>Two ways in, both behind the same Login-As and demo-account denials as the AutoSpotting admin
 * reads ({@link AutoSpottingAdminAccess#permits}):
 * <ul>
 *   <li><b>Platform admins</b> (SUPER_ADMIN / XAMOPS_ADMIN / BILLOPS_ADMIN), whatever account is
 *       selected.</li>
 *   <li><b>Xammer's own users</b>: the request names the accounts selected in the account dropdown
 *       ({@value #ACCOUNT_PARAM}, comma-separated), and one of them is a Xammer AWS account listed
 *       in {@code kytte.allowed-aws-account-ids} that this user may use, by the same rules as
 *       every other account-scoped endpoint ({@link CloudAccountAccessService#requireAwsAccess}).
 *       The selection comes from the browser, so it is only a claim; the access check is what makes
 *       it safe. A customer who sends Xammer's account id is refused because they do not hold it.</li>
 * </ul>
 */
@Component("kytteAccess")
public class KytteAccess {

    private static final Logger log = LoggerFactory.getLogger(KytteAccess.class);
    public static final String ACCOUNT_PARAM = "accountIds";
    private static final Set<String> ADMIN_ROLES = Set.of("ROLE_SUPER_ADMIN", "ROLE_XAMOPS_ADMIN", "ROLE_BILLOPS_ADMIN");
    /** Bounds the access lookups one request can cause. */
    private static final int MAX_SELECTED = 25;

    private final AutoSpottingAdminAccess adminAccess;
    private final CloudAccountAccessService cloudAccountAccess;
    private final Set<String> allowedAwsAccountIds;

    public KytteAccess(AutoSpottingAdminAccess adminAccess,
                       CloudAccountAccessService cloudAccountAccess,
                       @Value("${kytte.allowed-aws-account-ids:}") String allowedAwsAccountIds) {
        this.adminAccess = adminAccess;
        this.cloudAccountAccess = cloudAccountAccess;
        this.allowedAwsAccountIds = Arrays.stream(allowedAwsAccountIds.split(","))
                .map(KytteAccess::normalize)
                .filter(id -> id != null)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** SpEL entry point for {@code @PreAuthorize}; reads the selected accounts from the current request. */
    public boolean permits(Authentication authentication) {
        return permits(authentication, selectedAccountsFromRequest());
    }

    public boolean permits(Authentication authentication, String selectedAccountIds) {
        if (authentication == null || !adminAccess.permits(authentication)) {
            return false;
        }
        if (hasAnyRole(authentication)) {
            return true;
        }
        if (!(authentication.getPrincipal() instanceof ClientUserDetails user)
                || allowedAwsAccountIds.isEmpty() || selectedAccountIds == null || selectedAccountIds.isBlank()) {
            return false;
        }
        String[] selected = selectedAccountIds.split(",");
        for (int i = 0; i < Math.min(selected.length, MAX_SELECTED); i++) {
            String candidate = selected[i].trim();
            if (!allowedAwsAccountIds.contains(normalize(candidate))) {
                continue;
            }
            try {
                cloudAccountAccess.requireAwsAccess(user, candidate);
                return true;
            } catch (AccessDeniedException e) {
                log.warn("Denied Kytte read: user={} selected a Xammer account they cannot use", user.getId());
            }
        }
        return false;
    }

    private static boolean hasAnyRole(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(ADMIN_ROLES::contains);
    }

    /** A 1-12 digit AWS account id, left-padded to 12 digits; anything else is null. */
    static String normalize(String id) {
        if (id == null) {
            return null;
        }
        String t = id.trim();
        if (!t.matches("\\d{1,12}")) {
            return null;
        }
        return "0".repeat(12 - t.length()) + t;
    }

    private static String selectedAccountsFromRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servlet) {
            return servlet.getRequest().getParameter(ACCOUNT_PARAM);
        }
        return null;
    }
}

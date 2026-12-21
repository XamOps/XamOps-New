package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * XamPulse's tenancy gate. Wraps {@link CloudAccountAccessService} and turns its denial into the uniform
 * 404 {@code XP_NOT_FOUND}, so "missing" and "not yours" are indistinguishable to the caller.
 */
@Service("xpAccessGuard")
public class XamPulseAccessGuard {

    private final CloudAccountAccessService access;
    private final CloudAccountRepository accounts;
    private boolean azureEnabled;

    public XamPulseAccessGuard(CloudAccountAccessService access, CloudAccountRepository accounts) {
        this.access = access;
        this.accounts = accounts;
    }

    /** With {@code xampulse.azure.enabled} on, XamPulse also lists Azure accounts (those with a subscription id). */
    @Value("${xampulse.azure.enabled:false}")
    public void setAzureEnabled(boolean azureEnabled) {
        this.azureEnabled = azureEnabled;
    }

    public boolean azureEnabled() {
        return azureEnabled;
    }

    /**
     * The account XamPulse can watch: an AWS account, or an Azure one while Azure is on. Anything else (GCP, or Azure
     * while it is off) is the same 404 as an account that is not the caller's.
     */
    public CloudAccount requireWatchable(ClientUserDetails user, Long cloudAccountId) {
        CloudAccount a = require(user, cloudAccountId);
        if (isAws(a) || (azureEnabled && XpClouds.isAzure(a))) {
            return a;
        }
        throw XamPulseException.notFound();
    }

    /**
     * The XamPulse rule for an AWS account: an AWS account id, and no provider or the AWS one. It is the rule the account
     * list and the AWS setup routes have always used, kept as it was so no AWS account changes; XpClouds.isAws, used by
     * the jobs that call AWS, also refuses a blank id.
     */
    public static boolean isAws(CloudAccount a) {
        return a.getAwsAccountId() != null && (a.getProvider() == null || "AWS".equalsIgnoreCase(a.getProvider()));
    }

    public CloudAccount require(ClientUserDetails user, Long cloudAccountId) {
        try {
            return access.requireAccess(user, cloudAccountId);
        } catch (AccessDeniedException e) {
            throw XamPulseException.notFound();
        }
    }

    /** Authorises every id; any failure is the same 404. Returns ids de-duplicated in request order. */
    public List<Long> requireAll(ClientUserDetails user, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw XamPulseException.invalid("At least one account is required.");
        }
        LinkedHashSet<Long> unique = new LinkedHashSet<>(ids);
        if (unique.size() > 20) {
            throw XamPulseException.invalid("At most 20 accounts per request.");
        }
        List<Long> out = new ArrayList<>();
        for (Long id : unique) {
            out.add(require(user, id).getId());
        }
        return out;
    }

    /**
     * Accounts XamPulse lists for the caller: AWS accounts, and Azure accounts while {@code xampulse.azure.enabled} is
     * on, filtered through the same {@code canAccess} rule as every other check.
     */
    public List<CloudAccount> accessibleAccounts(ClientUserDetails user) {
        if (user == null) {
            return List.of();
        }
        boolean admin = user.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .anyMatch(r -> "ROLE_SUPER_ADMIN".equals(r) || "ROLE_BILLOPS_ADMIN".equals(r));
        List<CloudAccount> candidates;
        if (admin) {
            candidates = accounts.findAll();
        } else if (user.getClientId() != null) {
            candidates = accounts.findByClientId(user.getClientId());
        } else {
            candidates = List.of();
        }
        List<CloudAccount> out = new ArrayList<>();
        for (CloudAccount a : candidates) {
            boolean watchable = isAws(a) || (azureEnabled && XpClouds.isAzure(a));
            if (watchable && access.canAccess(user, a)) {
                out.add(a);
            }
        }
        return out;
    }
}

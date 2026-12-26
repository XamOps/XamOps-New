package com.xammer.cloud.service.autospotting.aws.connection;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.repository.FeatureConnectionRepository;
import com.xammer.cloud.service.autospotting.AutoSpottingBlockedException;
import com.xammer.cloud.service.autospotting.aws.AwsSessionPolicies;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity.Kind;
import com.xammer.cloud.service.autospotting.aws.connection.AutoSpottingIdentity.StackRef;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Decides who signs AutoSpotting writes for an account (design 5.2). Makes no AWS call and never writes. The
 * identity is cached for 30 seconds per account; {@link AsConnectionService} invalidates it on every state
 * change. A database failure propagates: falling back to READ_ONLY would silently turn writes off, and the
 * other fallback would be a privilege decision made on an error.
 */
@Component
public class AutoSpottingIdentityResolver {
    private final FeatureConnectionRepository connections;
    private final Cache<Long, AutoSpottingIdentity> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(30)).maximumSize(1_000).build();

    private AsConnectionProperties properties;

    public AutoSpottingIdentityResolver(FeatureConnectionRepository connections) {
        this.connections = connections;
    }

    /** Only the refusal message depends on it: it offers the AutoSpotting-only connection when the flag is on. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProperties(AsConnectionProperties properties) {
        this.properties = properties;
    }

    private AutoSpottingBlockedException readOnly() {
        return AutoSpottingBlockedException.readOnlyConnection(properties != null && properties.enabled());
    }

    /** The identity for an AWS account. */
    public AutoSpottingIdentity resolve(CloudAccount account) {
        if (account == null || !"AWS".equalsIgnoreCase(account.getProvider())) {
            throw new IllegalArgumentException("AutoSpotting identity is resolved for AWS accounts only");
        }
        if (isReadWrite(account)) {
            // Rule 2: FULL; any connection row is ignored.
            return full(account);
        }
        Long id = account.getId();
        if (id == null) {
            return AutoSpottingIdentity.readOnlyIdentity();
        }
        return cache.get(id, k -> fromConnection(id));
    }

    /**
     * The only way to get the secret. Throws for READ_ONLY. Uses {@code external_id} only: during a rotation the
     * write role keeps the old ExternalId until the customer updates the stack and the next probe promotes
     * {@code next_external_id} (design 17, OQ-23). Writes fail in that window and the setup panel says so.
     */
    public AutoSpottingWriteCredentials writeCredentials(CloudAccount account) {
        AutoSpottingIdentity identity = resolve(account);
        return switch (identity.kind()) {
            case FULL -> new AutoSpottingWriteCredentials(account.getRoleArn(), account.getExternalId(),
                    AwsSessionPolicies.SESSION_NAME);
            case AUTOSPOTTING_ONLY -> {
                FeatureConnection c = connections.findByCloudAccountIdAndFeature(account.getId(),
                        FeatureConnection.FEATURE_AUTOSPOTTING).orElseThrow(
                        this::readOnly);
                yield new AutoSpottingWriteCredentials(c.getRoleArn(), c.getExternalId(),
                        AwsSessionPolicies.SESSION_NAME);
            }
            case READ_ONLY -> throw readOnly();
        };
    }

    /** Drop the cached identity after a state change. */
    public void invalidate(Long cloudAccountId) {
        if (cloudAccountId != null) {
            cache.invalidate(cloudAccountId);
        }
    }

    private AutoSpottingIdentity fromConnection(Long accountId) {
        Optional<FeatureConnection> row = connections.findByCloudAccountIdAndFeature(accountId,
                FeatureConnection.FEATURE_AUTOSPOTTING);
        if (row.isPresent() && AsConnectionState.CONNECTED.name().equals(row.get().getState())
                && !Boolean.FALSE.equals(row.get().getPermissionsVerified())
                && row.get().getRoleArn() != null && !row.get().getRoleArn().isBlank()) {
            FeatureConnection c = row.get();
            StackRef stack = c.getStackId() == null || c.getStackId().isBlank() ? null
                    : new StackRef(c.getStackId(), c.getStackRegion());
            return new AutoSpottingIdentity(Kind.AUTOSPOTTING_ONLY, c.getRoleArn(), stack, c.getTemplateVersion(),
                    AutoSpottingIdentity.FAMILY_AS);
        }
        return AutoSpottingIdentity.readOnlyIdentity();
    }

    private static AutoSpottingIdentity full(CloudAccount account) {
        StackRef stack = account.getStackId() == null || account.getStackId().isBlank() ? null
                : new StackRef(account.getStackId(), account.getStackRegion());
        return new AutoSpottingIdentity(Kind.FULL, account.getRoleArn(), stack, account.getStackTemplateVersion(),
                AutoSpottingIdentity.FAMILY_RW);
    }

    static boolean isReadWrite(CloudAccount account) {
        return account.getAccessType() != null && "read-write".equalsIgnoreCase(account.getAccessType().trim());
    }
}

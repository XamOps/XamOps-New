package com.xammer.cloud.service.autospotting.aws.connection;

import java.time.Instant;

/**
 * The role, ExternalId and session name that sign an AutoSpotting write. During a rotation, {@code fallbackExternalId}
 * is the unexpired {@code next_external_id} (null otherwise) and {@code fallbackExpiresAt} its expiry. {@code toString}
 * carries no secret.
 */
public record AutoSpottingWriteCredentials(String roleArn, String externalId, String sessionName,
                                           String fallbackExternalId, Instant fallbackExpiresAt) {
    public AutoSpottingWriteCredentials(String roleArn, String externalId, String sessionName) {
        this(roleArn, externalId, sessionName, null, null);
    }

    @Override
    public String toString() {
        return "AutoSpottingWriteCredentials[" + roleArn + "]";
    }
}

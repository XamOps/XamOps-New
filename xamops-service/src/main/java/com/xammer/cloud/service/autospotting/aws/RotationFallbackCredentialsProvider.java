package com.xammer.cloud.service.autospotting.aws;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

import java.time.Clock;
import java.time.Instant;

/**
 * Write credentials during an ExternalId rotation (OPEN-2). Assumes with the stored {@code external_id}. When the
 * customer's trust no longer accepts it (403 or 404 from STS, not an own-credential error), it assumes with the
 * unexpired {@code next_external_id} for the calls that need it. It never promotes anything: promotion stays with
 * the health probe. After a fallback has worked it keeps using the next ID, so each write does not repeat the failed
 * assume, but only while {@code fallbackExpiresAt} is in the future. Nothing here logs an ExternalId or an AWS
 * message; the log line carries the status code only.
 */
public final class RotationFallbackCredentialsProvider implements AwsCredentialsProvider, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(RotationFallbackCredentialsProvider.class);

    private final AwsCredentialsProvider primary;
    private final AwsCredentialsProvider fallback;
    private final Instant fallbackExpiresAt;
    private final Clock clock;
    private volatile boolean fallbackWorks;

    public RotationFallbackCredentialsProvider(AwsCredentialsProvider primary, AwsCredentialsProvider fallback,
                                               Instant fallbackExpiresAt, Clock clock) {
        this.primary = primary;
        this.fallback = fallback;
        this.fallbackExpiresAt = fallbackExpiresAt;
        this.clock = clock;
    }

    @Override
    public AwsCredentials resolveCredentials() {
        if (fallbackWorks) {
            if (!fallbackAllowed()) {
                fallbackWorks = false;
            } else {
                try {
                    return fallback.resolveCredentials();
                } catch (RuntimeException e) {
                    // The next ID stopped working (or STS failed): go back to the stored ID and decide again.
                    fallbackWorks = false;
                }
            }
        }
        try {
            return primary.resolveCredentials();
        } catch (RuntimeException e) {
            if (!trustRefused(e) || !fallbackAllowed()) {
                throw e;
            }
            AwsCredentials creds;
            try {
                creds = fallback.resolveCredentials();
            } catch (RuntimeException second) {
                // Both IDs failed: surface the failure of the stored ID, as before the fallback existed.
                throw e;
            }
            fallbackWorks = true;
            log.info("AutoSpotting write used the rotation ExternalId because the stored one was refused");
            return creds;
        }
    }

    private boolean fallbackAllowed() {
        return fallbackExpiresAt != null && clock.instant().isBefore(fallbackExpiresAt);
    }

    private static boolean trustRefused(Throwable t) {
        for (Throwable x = t; x != null; x = x.getCause()) {
            if (x instanceof AwsServiceException e) {
                int status = e.statusCode();
                return (status == 403 || status == 404) && !AwsErrors.isOwnCredentialError(e);
            }
            if (x.getCause() == x) {
                break;
            }
        }
        return false;
    }

    @Override
    public void close() {
        closeQuietly(primary);
        closeQuietly(fallback);
    }

    private static void closeQuietly(AwsCredentialsProvider p) {
        if (p instanceof AutoCloseable c) {
            try {
                c.close();
            } catch (Exception ignored) {
                // closing a credentials provider must not fail an eviction
            }
        }
    }
}

package com.xammer.cloud.service.autospotting.aws;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** OPEN-2: the write credentials retry with the unexpired next ExternalId when the trust refuses the stored one. */
class RotationFallbackCredentialsProviderTest {
    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private static class Counting implements AwsCredentialsProvider {
        final AtomicInteger calls = new AtomicInteger();
        final String key;
        RuntimeException failure;

        Counting(String key, RuntimeException failure) {
            this.key = key;
            this.failure = failure;
        }

        @Override
        public AwsCredentials resolveCredentials() {
            calls.incrementAndGet();
            if (failure != null) {
                throw failure;
            }
            return AwsBasicCredentials.create(key, "secret");
        }
    }

    private static AwsServiceException denied(String code, int status) {
        return AwsServiceException.builder().statusCode(status)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
    }

    private RotationFallbackCredentialsProvider provider(Counting primary, Counting next, Instant expires) {
        return new RotationFallbackCredentialsProvider(primary, next, expires, clock);
    }

    @Test
    void theStoredIdWorksAndTheNextIdIsNotTouched() {
        Counting primary = new Counting("OLD", null);
        Counting next = new Counting("NEW", null);
        assertThat(provider(primary, next, NOW.plusSeconds(60)).resolveCredentials().accessKeyId()).isEqualTo("OLD");
        assertThat(next.calls.get()).isZero();
    }

    @Test
    void aRefusedStoredIdFallsBackToTheUnexpiredNextIdAndRemembersIt() {
        Counting primary = new Counting("OLD", denied("AccessDenied", 403));
        Counting next = new Counting("NEW", null);
        RotationFallbackCredentialsProvider p = provider(primary, next, NOW.plusSeconds(60));
        assertThat(p.resolveCredentials().accessKeyId()).isEqualTo("NEW");
        assertThat(p.resolveCredentials().accessKeyId()).isEqualTo("NEW");
        assertThat(primary.calls.get()).isEqualTo(1);
    }

    @Test
    void anExpiredNextIdIsNeverUsedAndTheStoredFailureSurfaces() {
        AwsServiceException refused = denied("AccessDenied", 403);
        Counting primary = new Counting("OLD", refused);
        Counting next = new Counting("NEW", null);
        assertThatThrownBy(() -> provider(primary, next, NOW).resolveCredentials()).isSameAs(refused);
        assertThat(next.calls.get()).isZero();
    }

    @Test
    void aFallbackThatWorkedStopsWorkingOnceTheNextIdExpires() {
        Counting primary = new Counting("OLD", denied("AccessDenied", 403));
        Counting next = new Counting("NEW", null);
        Instant[] now = {NOW};
        Clock moving = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId z) { return this; }
            @Override public Instant instant() { return now[0]; }
        };
        RotationFallbackCredentialsProvider p = new RotationFallbackCredentialsProvider(primary, next,
                NOW.plusSeconds(60), moving);
        assertThat(p.resolveCredentials().accessKeyId()).isEqualTo("NEW");
        now[0] = NOW.plusSeconds(61);
        int before = next.calls.get();
        assertThatThrownBy(p::resolveCredentials).isInstanceOf(AwsServiceException.class);
        assertThat(next.calls.get()).isEqualTo(before);
    }

    @Test
    void noNextIdMeansTheStoredFailureSurfaces() {
        AwsServiceException refused = denied("AccessDenied", 403);
        Counting primary = new Counting("OLD", refused);
        assertThatThrownBy(() -> new RotationFallbackCredentialsProvider(primary, null, null, clock)
                .resolveCredentials()).isSameAs(refused);
    }

    @Test
    void bothIdsRefusedSurfacesTheStoredIdFailure() {
        AwsServiceException refused = denied("AccessDenied", 403);
        Counting primary = new Counting("OLD", refused);
        Counting next = new Counting("NEW", denied("AccessDenied", 403));
        assertThatThrownBy(() -> provider(primary, next, NOW.plusSeconds(60)).resolveCredentials())
                .isSameAs(refused);
        assertThat(next.calls.get()).isEqualTo(1);
    }

    @Test
    void anOutageOrOwnCredentialErrorDoesNotTriggerTheFallback() {
        for (AwsServiceException e : new AwsServiceException[] {denied("ServiceUnavailable", 503),
                denied("ExpiredToken", 403), denied("InvalidClientTokenId", 403)}) {
            Counting primary = new Counting("OLD", e);
            Counting next = new Counting("NEW", null);
            assertThatThrownBy(() -> provider(primary, next, NOW.plusSeconds(60)).resolveCredentials()).isSameAs(e);
            assertThat(next.calls.get()).isZero();
        }
    }
}

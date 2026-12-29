package com.xammer.cloud.xampulse.service.aws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.service.AwsClientProvider;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityPage;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.ActivityQuery;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.Filter;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.FilterKind;
import com.xammer.cloud.xampulse.service.activity.CloudActivityLookup.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.cloudtrail.CloudTrailClient;
import software.amazon.awssdk.services.cloudtrail.model.CloudTrailException;
import software.amazon.awssdk.services.cloudtrail.model.Event;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsRequest;
import software.amazon.awssdk.services.cloudtrail.model.LookupEventsResponse;
import software.amazon.awssdk.services.cloudtrail.model.Resource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CloudTrailLookupServiceTest {

    private static final Instant FROM = Instant.parse("2026-12-24T09:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-24T11:00:00Z");

    /** A clock tests move by hand; the sleeper moves it as if time passed. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-24T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private CloudAccountRepository accounts;
    private AwsClientProvider aws;
    private CloudTrailClient client;
    private MutableClock clock;
    private final List<Duration> slept = new ArrayList<>();
    private CloudTrailLookupService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        accounts = mock(CloudAccountRepository.class);
        aws = mock(AwsClientProvider.class);
        client = mock(CloudTrailClient.class);
        clock = new MutableClock();
        account = account(42L, "123456789012");
        when(accounts.findById(42L)).thenReturn(Optional.of(account));
        when(aws.getCloudTrailClient(any(), anyString())).thenReturn(client);
        service = new CloudTrailLookupService(accounts, aws, clock, d -> {
            slept.add(d);
            clock.now = clock.now.plus(d);
        });
    }

    private static CloudAccount account(Long id, String awsId) {
        CloudAccount a = new CloudAccount();
        a.setId(id);
        a.setAwsAccountId(awsId);
        a.setProvider("AWS");
        return a;
    }

    private static ActivityQuery query(Long accountId, Filter filter, String scope) {
        return new ActivityQuery(accountId, List.of("us-east-1"), FROM, TO, filter, false, 200, scope);
    }

    private static Event event(String id, String name, boolean readOnly, String detailJson) {
        return Event.builder().eventId(id).eventName(name).eventSource("ec2.amazonaws.com")
                .eventTime(FROM.plusSeconds(60)).readOnly(String.valueOf(readOnly)).username("alice")
                .resources(Resource.builder().resourceType("AWS::EC2::Instance").resourceName("i-0abc").build())
                .cloudTrailEvent(detailJson).build();
    }

    private static LookupEventsResponse page(int n, String next) {
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            events.add(event("e" + i, "DescribeInstances", true, "{}"));
        }
        return LookupEventsResponse.builder().events(events).nextToken(next).build();
    }

    private static CloudTrailException awsError(int status, String code) {
        return (CloudTrailException) CloudTrailException.builder().statusCode(status).message("secret-host internal text")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).errorMessage("secret-host internal text").build())
                .build();
    }

    @Test
    void oneCallPerSecondPerAccountAndRegion() {
        clock.now = Instant.parse("2026-12-24T12:00:00Z");
        CloudTrailLookupService fixed = new CloudTrailLookupService(accounts, aws, clock, d -> { });
        // Burst of two, then nothing until a second has passed.
        assertThat(fixed.acquire("123456789012", "us-east-1", Duration.ZERO)).isTrue();
        assertThat(fixed.acquire("123456789012", "us-east-1", Duration.ZERO)).isTrue();
        assertThat(fixed.acquire("123456789012", "us-east-1", Duration.ZERO)).isFalse();
        // Another region and another account have their own buckets.
        assertThat(fixed.acquire("123456789012", "eu-west-1", Duration.ZERO)).isTrue();
        assertThat(fixed.acquire("999999999999", "us-east-1", Duration.ZERO)).isTrue();
        clock.now = clock.now.plusSeconds(1);
        assertThat(fixed.acquire("123456789012", "us-east-1", Duration.ZERO)).isTrue();
        assertThat(fixed.acquire("123456789012", "us-east-1", Duration.ZERO)).isFalse();

        // Sustained: after the burst, each further call waits one second.
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(1, null));
        for (int i = 0; i < 4; i++) {
            service.lookup(query(42L, null, null));
        }
        verify(client, times(4)).lookupEvents(any(LookupEventsRequest.class));
        assertThat(slept.stream().mapToLong(Duration::toMillis).sum()).isEqualTo(2_000);
    }

    @Test
    void acquireIsSharedWithLookups() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(1, null));
        assertThat(service.acquire("123456789012", "us-east-1", Duration.ZERO)).isTrue();
        assertThat(service.acquire("123456789012", "us-east-1", Duration.ZERO)).isTrue();

        assertThat(service.lookup(query(42L, null, null)).status()).isEqualTo(Status.OK);

        assertThat(slept).containsExactly(Duration.ofSeconds(1));
    }

    @Test
    void pagesAreCapped() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(50, "more"));

        ActivityPage result = service.lookup(query(42L, null, null));

        verify(client, times(CloudTrailLookupService.MAX_PAGES_PER_REGION)).lookupEvents(any(LookupEventsRequest.class));
        assertThat(result.status()).isEqualTo(Status.OK);
        assertThat(result.events()).hasSize(150);
        assertThat(result.truncated()).isTrue();
        ArgumentCaptor<LookupEventsRequest> req = ArgumentCaptor.forClass(LookupEventsRequest.class);
        verify(client, times(3)).lookupEvents(req.capture());
        assertThat(req.getAllValues()).allSatisfy(r -> {
            assertThat(r.maxResults()).isEqualTo(50);
            assertThat(r.startTime()).isEqualTo(FROM);
            assertThat(r.endTime()).isEqualTo(TO);
            assertThat(r.lookupAttributes()).isEmpty();
        });
    }

    @Test
    void maxEventsIsHonouredAndHardCapped() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(50, "more"));
        ActivityPage few = service.lookup(new ActivityQuery(42L, List.of("us-east-1"), FROM, TO, null, false, 10, null));
        assertThat(few.events()).hasSize(10);
        assertThat(few.truncated()).isTrue();

        ActivityPage many = service.lookup(new ActivityQuery(42L, List.of("us-east-1", "eu-west-1", "ap-south-1",
                "us-west-2", "eu-central-1"), FROM, TO, null, false, 10_000, null));
        assertThat(many.events()).hasSize(200);
    }

    @Test
    void requestParametersAreDenyByDefault() throws Exception {
        String detail = """
                {"eventVersion":"1.08","awsRegion":"eu-west-1","sourceIPAddress":"203.0.113.9",
                 "userAgent":"%s",
                 "userIdentity":{"type":"IAMUser","arn":"arn:aws:iam::123456789012:user/alice","accessKeyId":"AKIAABCDEFGHIJKLMNOP"},
                 "requestParameters":{"groupId":"sg-0123","userData":"c2VjcmV0","password":"hunter2",
                   "policyDocument":"{\\"Statement\\":[]}",
                   "ipPermissions":{"items":[{"ipProtocol":"tcp","fromPort":22,"toPort":22,
                     "ipRanges":{"items":[{"cidrIp":"0.0.0.0/0","description":"secret note"}]}}]}},
                 "responseElements":{"credentials":{"sessionToken":"tok-123","secretAccessKey":"sek"}},
                 "additionalEventData":{"x":"y"},"errorMessage":"internal"}
                """.formatted("Mozilla/" + "x".repeat(400));
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(LookupEventsResponse.builder()
                .events(event("e1", "AuthorizeSecurityGroupIngress", false, detail)).build());

        ActivityPage result = service.lookup(query(42L, null, null));

        var e = result.events().get(0);
        assertThat(e.requestParameters()).containsOnlyKeys("groupId", "ipProtocol", "fromPort", "toPort", "cidrIp");
        assertThat(e.requestParameters()).containsEntry("groupId", "sg-0123").containsEntry("fromPort", "22")
                .containsEntry("cidrIp", "0.0.0.0/0");
        assertThat(e.principal()).isEqualTo("arn:aws:iam::123456789012:user/alice");
        assertThat(e.principalType()).isEqualTo("IAMUser");
        assertThat(e.sourceIp()).isEqualTo("203.0.113.9");
        assertThat(e.region()).isEqualTo("eu-west-1");
        assertThat(e.userAgent()).hasSize(CloudTrailLookupService.USER_AGENT_MAX);
        assertThat(e.readOnly()).isFalse();
        assertThat(e.resources()).containsExactly("i-0abc");
        String all = new ObjectMapper().findAndRegisterModules().writeValueAsString(result);
        assertThat(all).doesNotContain("tok-123").doesNotContain("sek").doesNotContain("hunter2")
                .doesNotContain("c2VjcmV0").doesNotContain("secret note").doesNotContain("AKIAABCDEFGHIJKLMNOP")
                .doesNotContain("internal");
    }

    @Test
    void writesOnlyDropsReadOnlyEvents() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(LookupEventsResponse.builder()
                .events(event("r", "DescribeInstances", true, "{}"), event("w", "StopInstances", false, "{}")).build());
        ActivityPage result = service.lookup(new ActivityQuery(42L, List.of("us-east-1"), FROM, TO, null, true, 50, null));
        assertThat(result.events()).extracting(x -> x.eventName()).containsExactly("StopInstances");
    }

    @Test
    void aPrincipalFilterUsesTheUserOrSessionName() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(1, null));
        service.lookup(query(42L, new Filter(FilterKind.PRINCIPAL, "arn:aws:sts::123456789012:assumed-role/Admin/bob-session"), null));
        clock.now = clock.now.plusSeconds(5);
        service.lookup(query(42L, new Filter(FilterKind.PRINCIPAL, "arn:aws:iam::123456789012:user/ops/alice"), null));
        clock.now = clock.now.plusSeconds(5);
        service.lookup(query(42L, new Filter(FilterKind.ACCESS_KEY_ID, "AKIAABCDEFGHIJKLMNOP"), null));

        ArgumentCaptor<LookupEventsRequest> req = ArgumentCaptor.forClass(LookupEventsRequest.class);
        verify(client, times(3)).lookupEvents(req.capture());
        assertThat(req.getAllValues()).extracting(r -> r.lookupAttributes().get(0).attributeKeyAsString()
                + "=" + r.lookupAttributes().get(0).attributeValue())
                .containsExactly("Username=bob-session", "Username=alice", "AccessKeyId=AKIAABCDEFGHIJKLMNOP");
        assertThat(req.getAllValues()).allSatisfy(r -> assertThat(r.lookupAttributes()).hasSize(1));
    }

    @Test
    void aRepeatedQueryWithTheSameScopeIsServedFromCache() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(2, null));

        ActivityPage first = service.lookup(query(42L, null, "incident:7"));
        ActivityPage second = service.lookup(query(42L, null, "incident:7"));

        verify(client, times(1)).lookupEvents(any(LookupEventsRequest.class));
        assertThat(second).isEqualTo(first);
        // No scope, no cache.
        service.lookup(query(42L, null, null));
        verify(client, times(2)).lookupEvents(any(LookupEventsRequest.class));
    }

    @Test
    void theCacheIsKeyedByAccount() {
        CloudAccount other = account(43L, "999999999999");
        when(accounts.findById(43L)).thenReturn(Optional.of(other));
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(2, null), page(5, null));

        ActivityPage mine = service.lookup(query(42L, null, "incident:7"));
        ActivityPage theirs = service.lookup(query(43L, null, "incident:7"));

        verify(client, times(2)).lookupEvents(any(LookupEventsRequest.class));
        verify(aws).getCloudTrailClient(eq(other), eq("us-east-1"));
        assertThat(mine.events()).hasSize(2);
        assertThat(theirs.events()).hasSize(5);
    }

    @Test
    void throttlingIsReportedAsThrottled() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenThrow(awsError(400, "ThrottlingException"));

        ActivityPage result = service.lookup(query(42L, null, "incident:7"));

        assertThat(result.status()).isEqualTo(Status.THROTTLED);
        assertThat(result.events()).isEmpty();
        assertThat(result.note()).isEqualTo(CloudTrailLookupService.NOTE_THROTTLED).doesNotContain("secret-host");
        // An error is not cached: the next call asks AWS again.
        service.lookup(query(42L, null, "incident:7"));
        verify(client, times(2)).lookupEvents(any(LookupEventsRequest.class));
    }

    @Test
    void accessDeniedIsReportedAsAccessDenied() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenThrow(awsError(403, "AccessDeniedException"));

        ActivityPage result = service.lookup(query(42L, null, null));

        assertThat(result.status()).isEqualTo(Status.ACCESS_DENIED);
        assertThat(result.note()).isEqualTo(CloudTrailLookupService.NOTE_ACCESS_DENIED);
    }

    @Test
    void anErrorAfterSomeEventsIsPartial() {
        when(client.lookupEvents(any(LookupEventsRequest.class))).thenReturn(page(50, "more")).thenThrow(awsError(500, "InternalFailure"));

        ActivityPage result = service.lookup(query(42L, null, null));

        assertThat(result.status()).isEqualTo(Status.PARTIAL);
        assertThat(result.events()).hasSize(50);
        assertThat(result.note()).isEqualTo(CloudTrailLookupService.NOTE_PARTIAL);
    }

    @Test
    void anEmptyBucketReturnsThrottledWithoutCallingAws() {
        CloudTrailLookupService stuck = new CloudTrailLookupService(accounts, aws, clock, d -> { });
        stuck.acquire("123456789012", "us-east-1", Duration.ZERO);
        stuck.acquire("123456789012", "us-east-1", Duration.ZERO);

        ActivityPage result = stuck.lookup(query(42L, null, null));

        assertThat(result.status()).isEqualTo(Status.THROTTLED);
        verify(client, never()).lookupEvents(any(LookupEventsRequest.class));
    }

    @Test
    void aNonAwsAccountIsNotSupported() {
        CloudAccount azure = new CloudAccount();
        azure.setId(44L);
        azure.setProvider("Azure");
        azure.setAzureSubscriptionId("904f8213-cabb-4591-b6e4-2cb80ac93158");
        when(accounts.findById(44L)).thenReturn(Optional.of(azure));

        assertThat(service.lookup(query(44L, null, null)).status()).isEqualTo(Status.NOT_SUPPORTED);
        assertThat(service.lookup(query(45L, null, null)).status()).isEqualTo(Status.NOT_SUPPORTED);
        verify(aws, never()).getCloudTrailClient(any(), anyString());
    }
}

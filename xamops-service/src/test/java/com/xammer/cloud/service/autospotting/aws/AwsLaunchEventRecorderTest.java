package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.service.autospotting.aws.AwsLaunchEventRecorder.InstanceFact;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.services.autoscaling.model.Activity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Launch rows are written with the type, lifecycle and zone EC2 reports; a failing lookup never fails the poll. */
class AwsLaunchEventRecorderTest {
    private static Activity launch(String id, String instance) {
        return Activity.builder().activityId(id).description("Launching a new EC2 instance: " + instance)
                .statusCode("Successful").startTime(Instant.parse("2026-12-22T10:00:00Z")).build();
    }

    @Test
    void aSuccessfulLaunchGetsItsFactsFromTheLookup() {
        Map<String, InstanceFact> facts = AwsLaunchEventRecorder.factsFor(List.of(launch("a1", "i-1")),
                ids -> Map.of("i-1", new InstanceFact("c5a.large", "spot", "ap-south-1a")));
        assertThat(facts.get("i-1")).isEqualTo(new InstanceFact("c5a.large", "spot", "ap-south-1a"));
    }

    @Test
    void aFailingLookupGivesNoFactsAndNoException() {
        Map<String, InstanceFact> facts = AwsLaunchEventRecorder.factsFor(List.of(launch("a1", "i-1")), ids -> {
            throw new IllegalStateException("denied");
        });
        assertThat(facts).isEmpty();
        // the public entry point still returns, writing nothing here because the JDBC mock has no connection
        new AwsLaunchEventRecorder(mock(JdbcTemplate.class)).record(UUID.randomUUID(), List.of(), Instant.now(), ids -> {
            throw new IllegalStateException("denied");
        });
    }

    @Test
    void aFailedOrTerminateActivityIsNotLookedUp() {
        Activity failed = Activity.builder().activityId("a2").description("Launching a new EC2 instance")
                .statusCode("Failed").startTime(Instant.now()).build();
        Map<String, InstanceFact> facts = AwsLaunchEventRecorder.factsFor(List.of(failed), ids -> {
            throw new AssertionError("must not be called");
        });
        assertThat(facts).isEmpty();
    }

    @Test
    void aCancelledLaunchIsNotAFailure() {
        Activity cancelled = Activity.builder().activityId("a3").description("Launching a new EC2 instance")
                .statusCode("Cancelled").startTime(Instant.now()).build();
        assertThat(AwsLaunchEventRecorder.typeOf(cancelled)).isEqualTo("LAUNCH_CANCELLED");
        Activity failed = cancelled.toBuilder().statusCode("Failed").build();
        assertThat(AwsLaunchEventRecorder.typeOf(failed)).isEqualTo("LAUNCH_FAILED");
    }

    @Test
    void theFailureInsertStoresOnlyTheMappedCodeAndFillsItOnARePoll() {
        assertThat(AwsLaunchEventRecorder.SQL).contains("failure_code").doesNotContain("status_message");
        assertThat(AwsLaunchEventRecorder.SQL).contains("DO UPDATE").contains("failure_code IS NULL");
    }
}

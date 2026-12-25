package com.xammer.cloud.service.autospotting.aws;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.permissions.AwsPermissionInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sts.StsClient;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The target-group scope of the stateful client (review #4, round-2 reviews #4 and #7): read once per TTL, a changed
 * list builds a new client (new session policy), a failed read keeps the last good list and carries the error, and a
 * group never read successfully gets no ELB write. STS is a mock and the describe call is a seam: no AWS call.
 */
class StatefulClientScopeTest {
    private static final String TG1 = "arn:aws:elasticloadbalancing:ap-south-1:123456789012:targetgroup/web/0123456789abcdef";
    private static final String TG2 = "arn:aws:elasticloadbalancing:ap-south-1:123456789012:targetgroup/api/fedcba9876543210";

    private final List<Object> answers = new ArrayList<>();
    private final AtomicInteger reads = new AtomicInteger();
    private final AwsAutoSpottingClientFactory factory = new AwsAutoSpottingClientFactory(mock(StsClient.class),
            mock(AwsPermissionInterceptor.class), 16) {
        @Override
        @SuppressWarnings("unchecked")
        java.util.List<String> describeTargetGroups(CloudAccount account, String region, String groupName) {
            reads.incrementAndGet();
            Object a = answers.remove(0);
            if (a instanceof RuntimeException e) {
                throw e;
            }
            return (List<String>) a;
        }
    };

    @AfterEach
    void shutdown() {
        factory.shutdown();
    }

    private static RuntimeException throttled() {
        return software.amazon.awssdk.awscore.exception.AwsServiceException.builder().awsErrorDetails(
                software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("Throttling").build()).build();
    }

    @Test
    void theTargetGroupsAreReadOncePerTtlAndAChangedListGivesANewClient() {
        CloudAccount account = FakeAws.account();
        answers.add(List.of(TG1));
        AwsStatefulClient first = factory.statefulClient(account, "ap-south-1", "web-asg");
        AwsStatefulClient again = factory.statefulClient(account, "ap-south-1", "web-asg");
        assertThat(again).isSameAs(first);
        assertThat(reads).hasValue(1);
        assertThat(first.targetGroupArns()).containsExactly(TG1);
        assertThat(first.targetGroupScopeError()).isNull();

        factory.expireTargetGroupReads();
        answers.add(List.of(TG1, TG2));
        AwsStatefulClient changed = factory.statefulClient(account, "ap-south-1", "web-asg");
        assertThat(changed).isNotSameAs(first);
        assertThat(changed.targetGroupArns()).containsExactlyInAnyOrder(TG1, TG2);
    }

    @Test
    void aFailedReadKeepsTheLastGoodListAndCarriesTheError() {
        CloudAccount account = FakeAws.account();
        answers.add(List.of(TG1));
        factory.statefulClient(account, "ap-south-1", "web-asg");
        factory.expireTargetGroupReads();
        answers.add(throttled());
        AwsStatefulClient stale = factory.statefulClient(account, "ap-south-1", "web-asg");
        assertThat(stale.targetGroupArns()).containsExactly(TG1);
        assertThat(stale.targetGroupScopeError()).isEqualTo("AWS_THROTTLING");
    }

    @Test
    void aGroupNeverReadSuccessfullyGetsNoElbWriteAndTheError() {
        CloudAccount account = FakeAws.account();
        answers.add(throttled());
        AwsStatefulClient none = factory.statefulClient(account, "ap-south-1", "web-asg");
        assertThat(none.targetGroupArns()).isEmpty();
        assertThat(none.targetGroupScopeError()).isEqualTo("AWS_THROTTLING");
    }
}

package com.xammer.cloud.autospotting.reconcile;

import com.xammer.cloud.domain.autospotting.GroupState;
import com.xammer.cloud.domain.autospotting.Provider;
import com.xammer.cloud.domain.autospotting.SpotGroup;
import com.xammer.cloud.service.autospotting.core.reconcile.GroupRecreation;
import com.xammer.cloud.service.autospotting.core.reconcile.GroupRecreation.Verdict;
import com.xammer.cloud.service.autospotting.spi.GroupStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** F-UAT-01: an ASG deleted and recreated under the same name must not inherit the old row. */
class GroupRecreatedTest {
    private static final Instant ROW_CREATED = Instant.parse("2026-12-01T00:00:00Z");

    private static SpotGroup group(String storedId) {
        SpotGroup g = new SpotGroup();
        g.setId(UUID.randomUUID());
        g.setProvider(Provider.AWS);
        g.setGroupKey("ap-south-1/e2e-as-asg-sf");
        g.setState(GroupState.ACTIVE);
        g.setProviderStableId(storedId);
        g.setCreatedAt(ROW_CREATED);
        return g;
    }

    private static GroupStatus live(String arn, Instant created) {
        return new GroupStatus(true, "fp", "{}", "{}", false, arn, created);
    }

    @Test
    void aDifferentArnIsANewGroupAtTheFirstSweep() {
        assertThat(GroupRecreation.check(group("arn:asg:1"), live("arn:asg:2", ROW_CREATED.minusSeconds(60))))
                .isEqualTo(Verdict.RECREATED);
    }

    @Test
    void theSameArnIsTheSameGroup() {
        assertThat(GroupRecreation.check(group("arn:asg:1"), live("arn:asg:1", ROW_CREATED.minusSeconds(60))))
                .isEqualTo(Verdict.SAME);
    }

    @Test
    void aMissingStoredIdWithAnAsgCreatedAfterTheRowIsRecreated() {
        assertThat(GroupRecreation.check(group(null), live("arn:asg:2", ROW_CREATED.plusSeconds(3600))))
                .isEqualTo(Verdict.RECREATED);
    }

    @Test
    void aMissingStoredIdWithAnOlderAsgStoresTheArn() {
        assertThat(GroupRecreation.check(group(null), live("arn:asg:1", ROW_CREATED.minusSeconds(3600))))
                .isEqualTo(Verdict.STORE_ID);
    }

    @Test
    void aStatusWithoutIdentityOrNotFoundChangesNothing() {
        assertThat(GroupRecreation.check(group("arn:asg:1"), new GroupStatus(true, "fp", "{}", "{}", false)))
                .isEqualTo(Verdict.SAME);
        assertThat(GroupRecreation.check(group("arn:asg:1"), GroupStatus.notFound())).isEqualTo(Verdict.SAME);
    }
}

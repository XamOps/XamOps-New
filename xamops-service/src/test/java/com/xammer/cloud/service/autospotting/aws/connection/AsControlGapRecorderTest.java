package com.xammer.cloud.service.autospotting.aws.connection;
import com.xammer.cloud.domain.FeatureConnection;
import com.xammer.cloud.domain.FeatureConnectionControlGap;
import com.xammer.cloud.repository.FeatureConnectionControlGapRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AsControlGapRecorderTest {
    final List<FeatureConnectionControlGap> rows = new ArrayList<>();
    final FeatureConnectionControlGapRepository repo = mock(FeatureConnectionControlGapRepository.class);
    final AsControlGapRecorder recorder = new AsControlGapRecorder(repo);
    final Instant t0 = Instant.parse("2027-01-10T10:00:00Z");

    @BeforeEach
    void setUp() {
        when(repo.findFirstByCloudAccountIdAndFeatureAndEndedAtIsNull(anyLong(), anyString())).thenAnswer(inv ->
                rows.stream().filter(g -> g.getCloudAccountId().equals(inv.getArgument(0)) && g.getEndedAt() == null)
                        .findFirst());
        when(repo.save(any(FeatureConnectionControlGap.class))).thenAnswer(inv -> {
            FeatureConnectionControlGap g = inv.getArgument(0);
            if (!rows.contains(g)) {
                rows.add(g);
            }
            return g;
        });
    }

    private FeatureConnection conn(String state, Boolean permissions, Instant roleMissingSince) {
        FeatureConnection c = new FeatureConnection();
        c.setCloudAccountId(5L);
        c.setState(state);
        c.setPermissionsVerified(permissions);
        c.setRoleMissingSince(roleMissingSince);
        return c;
    }

    @Test
    void roleMissingOpensAtRoleMissingSinceNotAtTheProbe() {
        Instant since = t0.minus(Duration.ofMinutes(30));
        recorder.sync(conn("ROLE_MISSING", null, since), t0);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStartedAt()).isEqualTo(since);
        assertThat(rows.get(0).getReason()).isEqualTo("ROLE_MISSING");
        assertThat(rows.get(0).getEndedAt()).isNull();
    }

    @Test
    void aRepeatedSyncDoesNotOpenASecondGap() {
        FeatureConnection c = conn("ROLE_MISSING", null, t0);
        recorder.sync(c, t0);
        recorder.sync(c, t0.plusSeconds(900));
        assertThat(rows).hasSize(1);
    }

    @Test
    void restoreClosesTheGap() {
        recorder.sync(conn("ROLE_MISSING", null, t0), t0);
        recorder.sync(conn("CONNECTED", true, null), t0.plus(Duration.ofHours(5)));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getEndedAt()).isEqualTo(t0.plus(Duration.ofHours(5)));
    }

    @Test
    void theReasonSwitchClosesTheOldGapAndOpensTheNewOneAtTheSameInstant() {
        recorder.sync(conn("STACK_UNREADABLE", null, null), t0);
        Instant since = t0.plus(Duration.ofHours(1));
        recorder.sync(conn("ROLE_MISSING", null, since), since.plusSeconds(60));
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).getEndedAt()).isEqualTo(since);
        assertThat(rows.get(1).getStartedAt()).isEqualTo(since);
        assertThat(rows.get(1).getReason()).isEqualTo("ROLE_MISSING");
    }

    @Test
    void deniedPermissionsOpenAGapAndVerifiedPermissionsCloseIt() {
        recorder.sync(conn("CONNECTED", false, null), t0);
        assertThat(rows.get(0).getReason()).isEqualTo("PERMISSIONS_DENIED");
        recorder.sync(conn("CONNECTED", null, null), t0.plusSeconds(10));
        assertThat(rows.get(0).getEndedAt()).isEqualTo(t0.plusSeconds(10));
    }

    @Test
    void unknownPermissionsOnAHealthyConnectionOpenNoGap() {
        recorder.sync(conn("CONNECTED", null, null), t0);
        recorder.sync(conn("PENDING", null, null), t0);
        assertThat(rows).isEmpty();
    }

    @Test
    void disconnectClosesTheGapAndDeletionClosesItToo() {
        recorder.sync(conn("ROLE_MISSING", null, t0), t0);
        recorder.sync(conn("DISCONNECTED", null, null), t0.plusSeconds(100));
        assertThat(rows.get(0).getEndedAt()).isEqualTo(t0.plusSeconds(100));
        recorder.sync(conn("STACK_UNREADABLE", null, null), t0.plusSeconds(200));
        recorder.closeOnDeletion(5L, "AUTOSPOTTING", t0.plusSeconds(300));
        assertThat(rows).hasSize(2);
        assertThat(rows.get(1).getEndedAt()).isEqualTo(t0.plusSeconds(300));
    }

    @Test
    void aGapNeverEndsBeforeItStarted() {
        recorder.sync(conn("ROLE_MISSING", null, t0.plusSeconds(500)), t0);
        recorder.sync(conn("CONNECTED", true, null), t0);
        assertThat(rows.get(0).getEndedAt()).isEqualTo(rows.get(0).getStartedAt());
    }

    private FeatureConnection failing(String state, Instant failingSince) {
        FeatureConnection c = conn(state, true, null);
        c.setCheckFailingSince(failingSince);
        return c;
    }

    @Test
    void theGapStartsAtTheFirstFailedCheckWhileStillConnected() {
        recorder.sync(failing("CONNECTED", t0), t0);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getReason()).isEqualTo("ROLE_MISSING");
        assertThat(rows.get(0).getStartedAt()).isEqualTo(t0);
        assertThat(rows.get(0).getEndedAt()).isNull();
    }

    @Test
    void reachingRoleMissingKeepsTheGapFromTheFirstFailure() {
        recorder.sync(failing("CONNECTED", t0), t0);
        FeatureConnection missing = failing("ROLE_MISSING", t0);
        missing.setRoleMissingSince(t0.plus(Duration.ofMinutes(30)));
        recorder.sync(missing, t0.plus(Duration.ofMinutes(30)));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStartedAt()).isEqualTo(t0);
        assertThat(rows.get(0).getEndedAt()).isNull();
    }

    @Test
    void aSuccessBeforeRoleMissingClosesTheGapAtTheSuccessNotAtTheFirstFailure() {
        recorder.sync(failing("CONNECTED", t0), t0);
        Instant ok = t0.plus(Duration.ofMinutes(15));
        recorder.sync(conn("CONNECTED", true, null), ok);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStartedAt()).isEqualTo(t0);
        assertThat(rows.get(0).getEndedAt()).isEqualTo(ok);
    }

    @Test
    void aSuccessThatLeavesPermissionsDeniedSwitchesTheGapAtTheSuccess() {
        recorder.sync(failing("CONNECTED", t0), t0);
        Instant ok = t0.plus(Duration.ofMinutes(15));
        recorder.sync(conn("CONNECTED", false, null), ok);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).getEndedAt()).isEqualTo(ok);
        assertThat(rows.get(1).getReason()).isEqualTo("PERMISSIONS_DENIED");
        assertThat(rows.get(1).getStartedAt()).isEqualTo(ok);
    }
}

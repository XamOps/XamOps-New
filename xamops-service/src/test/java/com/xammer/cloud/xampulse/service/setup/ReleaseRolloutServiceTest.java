package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpReleaseHalt;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpReleaseHaltRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Staged rollout: which release each server installs, and the automatic halt. */
class ReleaseRolloutServiceTest {

    private static final String ACCOUNT = "123456789012";
    private static final String CANARY = "605134457560";
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    private final XamPulseProperties props = new XamPulseProperties();
    private final XpAgentRepository agents = mock(XpAgentRepository.class);
    private final XpReleaseHaltRepository halts = mock(XpReleaseHaltRepository.class);
    private ReleaseRolloutService rollout;

    @BeforeEach
    void setUp() {
        rollout = new ReleaseRolloutService(props, agents, halts, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static String instance(int n) {
        return String.format("i-0%016x", n);
    }

    @Test
    void withNoStableReleaseServersAreToldNothingAndUseLatest() {
        assertEquals("UNKNOWN", rollout.versionFor(ACCOUNT, instance(1)));
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCandidatePercent(100);
        assertEquals("UNKNOWN", rollout.versionFor(ACCOUNT, instance(1)), "a candidate needs a stable release to fall back to");
    }

    @Test
    void everyServerRunsTheStableReleaseWhenThereIsNoCandidate() {
        props.getRelease().setStableVersion("1.6.0");
        assertEquals("1.6.0", rollout.versionFor(ACCOUNT, instance(1)));
        assertEquals("1.6.0", rollout.versionFor(null, "not-an-instance"), "bad input still gets the stable release");
    }

    @Test
    void stepOneReachesOnlyTheCanaryAccounts() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCanaryAwsAccounts(List.of(CANARY));
        for (int n = 0; n < 200; n++) {
            assertEquals("1.7.0", rollout.versionFor(CANARY, instance(n)));
            assertEquals("1.6.0", rollout.versionFor(ACCOUNT, instance(n)));
        }
    }

    @Test
    void aPercentageReachesThatShareOfServersAndTheSameServersEveryRun() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCandidatePercent(10);
        int on = 0;
        List<String> first = new ArrayList<>();
        for (int n = 0; n < 5000; n++) {
            String v = rollout.versionFor(ACCOUNT, instance(n));
            first.add(v);
            on += "1.7.0".equals(v) ? 1 : 0;
        }
        assertTrue(on > 400 && on < 600, "about 10% of 5000, got " + on);
        for (int n = 0; n < 5000; n++) {
            assertEquals(first.get(n), rollout.versionFor(ACCOUNT, instance(n)), "a server must not flip between runs");
        }
        // Raising the percentage only adds servers: everyone already upgraded stays upgraded.
        props.getRelease().setCandidatePercent(50);
        for (int n = 0; n < 5000; n++) {
            if ("1.7.0".equals(first.get(n))) {
                assertEquals("1.7.0", rollout.versionFor(ACCOUNT, instance(n)));
            }
        }
        props.getRelease().setCandidatePercent(100);
        for (int n = 0; n < 500; n++) {
            assertEquals("1.7.0", rollout.versionFor(ACCOUNT, instance(n)));
        }
    }

    @Test
    void aVersionNameThatIsNotAPlainFolderNameIsIgnored() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidatePercent(100);
        for (String bad : new String[] {"../latest", "1.7.0/../../x", "1.7 .0", "..", "a".repeat(33), "1.7.0;rm"}) {
            props.getRelease().setCandidateVersion(bad);
            assertEquals("1.6.0", rollout.versionFor(ACCOUNT, instance(1)), bad);
        }
        props.getRelease().setStableVersion("../etc");
        assertEquals("UNKNOWN", rollout.versionFor(ACCOUNT, instance(1)));
    }

    @Test
    void aHaltedCandidateSendsEveryServerBackToTheStableRelease() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCandidatePercent(100);
        props.getRelease().setCanaryAwsAccounts(List.of(CANARY));
        when(halts.existsById("1.7.0")).thenReturn(true);
        assertEquals("1.6.0", rollout.versionFor(ACCOUNT, instance(1)));
        assertEquals("1.6.0", rollout.versionFor(CANARY, instance(1)), "the canary accounts too");
    }

    // ------------------------------------------------------------------ automatic halt

    private List<XpAgentRepository.RolloutSample> fleet(int servers, int silentInCohort, int silentElsewhere) {
        List<XpAgentRepository.RolloutSample> out = new ArrayList<>();
        int cohortSilent = 0, restSilent = 0;
        for (int n = 0; n < servers; n++) {
            String id = instance(n);
            boolean inCohort = ReleaseRolloutService.bucket(id, "1.7.0") < props.getRelease().getCandidatePercent();
            boolean silent = inCohort ? cohortSilent++ < silentInCohort : restSilent++ < silentElsewhere;
            out.add(sample(ACCOUNT, id, silent ? NOW.minus(Duration.ofHours(1)) : NOW.minus(Duration.ofMinutes(1))));
        }
        return out;
    }

    private static XpAgentRepository.RolloutSample sample(String account, String id, Instant seen) {
        return new XpAgentRepository.RolloutSample() {
            public String getAwsAccountId() { return account; }
            public String getInstanceId() { return id; }
            public Instant getLastSeenAt() { return seen; }
        };
    }

    private void tenPercentOfOneThousand() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCandidatePercent(10);
    }

    @Test
    void serversThatStopReportingOnTheNewReleaseHaltItOnceWithTheNumbers() {
        tenPercentOfOneThousand();
        when(agents.findSeenSinceForReleaseRollout(NOW.minus(ReleaseRolloutService.WINDOW))).thenReturn(fleet(1000, 50, 20));
        rollout.checkCandidate();
        ArgumentCaptor<XpReleaseHalt> saved = ArgumentCaptor.forClass(XpReleaseHalt.class);
        verify(halts).save(saved.capture());
        assertEquals("1.7.0", saved.getValue().getVersion());
        assertEquals(NOW, saved.getValue().getHaltedAt());
        assertTrue(saved.getValue().getReason().startsWith("50 of "), saved.getValue().getReason());
        assertTrue(saved.getValue().getReason().contains("on 1.7.0") && saved.getValue().getReason().contains("on 1.6.0"));

        when(halts.existsById("1.7.0")).thenReturn(true);
        rollout.checkCandidate();
        verify(halts, times(1)).save(any());
        assertEquals("1.6.0", rollout.versionFor(ACCOUNT, instance(1)));
    }

    @Test
    void scaleInsThatHitBothGroupsAlikeDoNotHalt() {
        tenPercentOfOneThousand();
        // About 30% of every group went quiet (a scale-in or a stopped environment), the new release no worse.
        List<XpAgentRepository.RolloutSample> fleet = new ArrayList<>();
        for (int n = 0; n < 1000; n++) {
            fleet.add(sample(ACCOUNT, instance(n), n % 10 < 3 ? NOW.minus(Duration.ofHours(2)) : NOW.minus(Duration.ofMinutes(2))));
        }
        when(agents.findSeenSinceForReleaseRollout(any())).thenReturn(fleet);
        rollout.checkCandidate();
        verify(halts, never()).save(any());
    }

    @Test
    void tooFewServersOnTheNewReleaseToJudgeDoNotHalt() {
        tenPercentOfOneThousand();
        props.getRelease().setHaltMinServers(500);
        when(agents.findSeenSinceForReleaseRollout(any())).thenReturn(fleet(1000, 100, 0));
        rollout.checkCandidate();
        verify(halts, never()).save(any());
    }

    @Test
    void theCanaryAccountsAreLeftOutOfTheComparison() {
        tenPercentOfOneThousand();
        props.getRelease().setCanaryAwsAccounts(List.of(CANARY));
        List<XpAgentRepository.RolloutSample> fleet = new ArrayList<>(fleet(1000, 0, 0));
        // Our own Auto Scaling group scaled in: 40 canary servers silent. That says nothing about the release.
        for (int n = 0; n < 40; n++) {
            fleet.add(sample(CANARY, instance(100_000 + n), NOW.minus(Duration.ofHours(1))));
        }
        when(agents.findSeenSinceForReleaseRollout(any())).thenReturn(fleet);
        rollout.checkCandidate();
        verify(halts, never()).save(any());
    }

    @Test
    void theCheckDoesNothingWithoutACandidateOrWithAutoHaltOff() {
        props.getRelease().setStableVersion("1.6.0");
        rollout.checkCandidate();
        props.getRelease().setCandidateVersion("1.7.0");
        rollout.checkCandidate(); // percent 0: only the canary accounts, watched by people
        props.getRelease().setCandidatePercent(10);
        props.getRelease().setAutoHalt(false);
        rollout.checkCandidate();
        verifyNoInteractions(agents);
        verify(halts, never()).save(any());
    }

    @Test
    void theWholeFleetOnTheCandidateIsJudgedOnItsOwnSilence() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCandidatePercent(100);
        assertNull(rollout.evaluate(fleet(100, 19, 0), "1.7.0", NOW), "19% is under the 20-point margin");
        assertNotNull(rollout.evaluate(fleet(100, 20, 0), "1.7.0", NOW));
    }

    // ------------------------------------------------------------------ Azure VMs

    private static final String SUBSCRIPTION = "11111111-2222-4333-8444-555555555555";
    private static String vm(int n) {
        return String.format("az-0a1b2c3d-0000-4000-8000-%012x", n);
    }

    @Test
    void azureVmsInstallTheReleaseNamedForAzureAndNeverTheStagedOne() {
        props.getRelease().setStableVersion("1.8.1");
        props.getRelease().setCandidateVersion("1.8.2");
        props.getRelease().setCandidatePercent(100);
        assertEquals("UNKNOWN", rollout.versionFor(SUBSCRIPTION, vm(1)),
                "1.8.1 cannot enrol on Azure, and latest/ may hold it: Azure VMs are told nothing");
        assertEquals("1.8.2", rollout.versionFor(ACCOUNT, instance(1)), "EC2 servers follow the staged rollout as before");
        props.getRelease().setAzureVersion("1.9.0");
        for (int n = 0; n < 50; n++) {
            assertEquals("1.9.0", rollout.versionFor(SUBSCRIPTION, vm(n)));
        }
        assertEquals("1.8.2", rollout.versionFor(ACCOUNT, instance(1)), "naming an Azure release changes nothing on EC2");
    }

    @Test
    void withoutAnAzureReleaseTheStableOneIsUsedOnceItCanEnrolOnAzure() {
        assertNull(rollout.azureVersion());
        props.getRelease().setStableVersion("1.8.9");
        assertNull(rollout.azureVersion());
        props.getRelease().setStableVersion("1.9.0");
        assertEquals("1.9.0", rollout.azureVersion());
        props.getRelease().setStableVersion("1.10.0");
        assertEquals("1.10.0", rollout.azureVersion(), "versions compare as numbers, not text");
        props.getRelease().setStableVersion("dev-build");
        assertNull(rollout.azureVersion(), "a name that is not a version is never trusted for Azure");
        props.getRelease().setAzureVersion("../latest");
        assertNull(rollout.azureVersion(), "a path is never a release");
    }

    @Test
    void versionsCompareByTheirNumbers() {
        assertTrue(ReleaseRolloutService.atLeast("1.9.0", "1.9.0"));
        assertTrue(ReleaseRolloutService.atLeast("2.0.0", "1.9.0"));
        assertTrue(ReleaseRolloutService.atLeast("1.9.1-rc1", "1.9.0"));
        assertFalse(ReleaseRolloutService.atLeast("1.9.0-rc1", "1.9.0"), "a pre-release of 1.9.0 predates it");
        assertTrue(ReleaseRolloutService.atLeast("1.9.0+build7", "1.9.0"), "build metadata is not a pre-release");
        assertFalse(ReleaseRolloutService.atLeast("1.8.12", "1.9.0"));
        assertFalse(ReleaseRolloutService.atLeast("1.9", "1.9.0"));
        assertFalse(ReleaseRolloutService.atLeast(null, "1.9.0"));
    }

    @Test
    void azureVmsAreLeftOutOfTheHaltComparison() {
        props.getRelease().setStableVersion("1.6.0");
        props.getRelease().setCandidateVersion("1.7.0");
        props.getRelease().setCandidatePercent(10);
        List<XpAgentRepository.RolloutSample> fleet = new ArrayList<>(fleet(1000, 0, 0));
        for (int n = 0; n < 500; n++) {
            fleet.add(sample(null, vm(n), NOW.minus(Duration.ofHours(2)))); // every Azure VM silent
        }
        assertNull(rollout.evaluate(fleet, "1.7.0", NOW), "Azure VMs do not run the candidate, so they say nothing about it");
    }
}

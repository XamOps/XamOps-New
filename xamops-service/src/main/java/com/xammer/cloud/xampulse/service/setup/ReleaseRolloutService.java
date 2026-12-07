package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.xampulse.config.XamPulseProperties;
import com.xammer.cloud.xampulse.domain.XpReleaseHalt;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.repository.XpReleaseHaltRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Staged rollout of the agent: which release each server runs. The install document asks
 * ({@code desired-state?feature=version}) on every run, downloads that release's files and checks its signature.
 *
 * <ul>
 *   <li>No stable version configured: {@code UNKNOWN}, and installers use the latest/ folder as before.</li>
 *   <li>Otherwise every server runs the stable version, except the candidate's cohort: servers in the canary AWS
 *       accounts (step 1, our own) and {@code candidatePercent} of the others, picked by a hash of the release and the
 *       instance ID, so a server stays in or out of the cohort from one run to the next.</li>
 *   <li>Every minute the servers in the percentage cohort are compared with the rest: when the share that stopped
 *       reporting is {@code haltMarginPercent} points higher, the candidate is halted for good (xp_release_halt) and its
 *       servers are sent back to the stable release on their next install run. Scale-ins and terminations fall on both
 *       groups alike, because the cohort is a random split; the canary accounts are left out of the comparison for that
 *       reason (one Auto Scaling group scaling in would look like a failure).</li>
 * </ul>
 */
@Service("xpReleaseRolloutService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class ReleaseRolloutService {

    public static final String UNKNOWN = "UNKNOWN";
    /** The same rule as the installer's: a plain name that is safe in a URL path, never a path itself. */
    static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");
    /** Servers that reported within this window are compared; older silence predates the release. */
    static final Duration WINDOW = Duration.ofHours(6);
    /** Agents heartbeat every minute: 15 minutes without one is a server that stopped reporting. */
    static final Duration SILENT_AFTER = Duration.ofMinutes(15);
    private static final Duration HALT_CACHE = Duration.ofMinutes(1);
    private static final Logger log = LoggerFactory.getLogger(ReleaseRolloutService.class);

    private final XamPulseProperties.Release cfg;
    private final XpAgentRepository agents;
    private final XpReleaseHaltRepository halts;
    private final Clock clock;
    private volatile String cachedHaltVersion;
    private volatile boolean cachedHalted;
    private volatile Instant cachedAt = Instant.EPOCH;

    @org.springframework.beans.factory.annotation.Autowired
    public ReleaseRolloutService(XamPulseProperties props, XpAgentRepository agents, XpReleaseHaltRepository halts) {
        this(props, agents, halts, Clock.systemUTC());
    }

    ReleaseRolloutService(XamPulseProperties props, XpAgentRepository agents, XpReleaseHaltRepository halts, Clock clock) {
        this.cfg = props.getRelease();
        this.agents = agents;
        this.halts = halts;
        this.clock = clock;
    }

    /** The release folder this server should install, or {@code UNKNOWN} when no release is pinned. */
    public String versionFor(String awsAccountId, String instanceId) {
        String stable = validVersion(cfg.getStableVersion());
        if (stable == null) {
            return UNKNOWN;
        }
        String candidate = validVersion(cfg.getCandidateVersion());
        if (candidate == null || candidate.equals(stable) || awsAccountId == null || !awsAccountId.matches("^\\d{12}$")
                || instanceId == null || !SetupPlanValidator.INSTANCE_ID.matcher(instanceId).matches()) {
            return stable;
        }
        if (!inCohort(awsAccountId, instanceId, candidate) || halted(candidate)) {
            return stable;
        }
        return candidate;
    }

    boolean inCohort(String awsAccountId, String instanceId, String candidate) {
        return cfg.getCanaryAwsAccounts().contains(awsAccountId) || inPercentCohort(instanceId, candidate);
    }

    private boolean inPercentCohort(String instanceId, String candidate) {
        return bucket(instanceId, candidate) < cfg.getCandidatePercent();
    }

    /** 0..99, stable for a server and a release; another release picks a different first 10%. */
    static int bucket(String instanceId, String version) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest((version + "/" + instanceId).getBytes(StandardCharsets.UTF_8));
            long v = ((h[0] & 0xFFL) << 24) | ((h[1] & 0xFFL) << 16) | ((h[2] & 0xFFL) << 8) | (h[3] & 0xFFL);
            return (int) (v % 100);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String validVersion(String v) {
        return v != null && VERSION.matcher(v).matches() && !v.contains("..") ? v : null;
    }

    private boolean halted(String candidate) {
        Instant now = clock.instant();
        if (!candidate.equals(cachedHaltVersion) || now.isAfter(cachedAt.plus(HALT_CACHE))) {
            cachedHalted = halts.existsById(candidate);
            cachedHaltVersion = candidate;
            cachedAt = now;
        }
        return cachedHalted;
    }

    /** The comparison behind an automatic halt; {@code null} when the candidate looks no worse than the rest. */
    record Verdict(int cohort, int cohortSilent, int rest, int restSilent) {
        String reason(String candidate, String stable) {
            return String.format("%d of %d servers on %s stopped reporting (%d%%), against %d of %d on %s (%d%%)",
                    cohortSilent, cohort, candidate, pct(cohortSilent, cohort), restSilent, rest, stable, pct(restSilent, rest));
        }
    }

    Verdict evaluate(List<XpAgentRepository.RolloutSample> samples, String candidate, Instant now) {
        Instant silentBefore = now.minus(SILENT_AFTER);
        int cohort = 0, cohortSilent = 0, rest = 0, restSilent = 0;
        for (XpAgentRepository.RolloutSample s : samples) {
            if (s.getInstanceId() == null || s.getLastSeenAt() == null || cfg.getCanaryAwsAccounts().contains(s.getAwsAccountId())) {
                continue;
            }
            boolean silent = s.getLastSeenAt().isBefore(silentBefore);
            if (inPercentCohort(s.getInstanceId(), candidate)) {
                cohort++;
                cohortSilent += silent ? 1 : 0;
            } else {
                rest++;
                restSilent += silent ? 1 : 0;
            }
        }
        if (cohort < cfg.getHaltMinServers()) {
            return null;
        }
        // In whole percentage points, compared without rounding: cohortSilent/cohort - restSilent/rest >= margin/100.
        long lhs = 100L * cohortSilent * Math.max(rest, 1) - 100L * restSilent * cohort;
        long rhs = (long) cfg.getHaltMarginPercent() * cohort * Math.max(rest, 1);
        return lhs >= rhs ? new Verdict(cohort, cohortSilent, rest, restSilent) : null;
    }

    /** Several backends run side by side in production: only the one holding the lease runs this job. */
    private com.xammer.cloud.xampulse.service.platform.XpJobLeader jobLeader;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setJobLeader(com.xammer.cloud.xampulse.service.platform.XpJobLeader jobLeader) {
        this.jobLeader = jobLeader;
    }

    /** False on a backend that is not running XamPulse's jobs (another one is). */
    private boolean leads() {
        return jobLeader == null || jobLeader.isLeader();
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 120_000)
    public void checkCandidate() {
        if (!leads()) {
            return;
        }
        String stable = validVersion(cfg.getStableVersion());
        String candidate = validVersion(cfg.getCandidateVersion());
        if (!cfg.isAutoHalt() || stable == null || candidate == null || candidate.equals(stable) || cfg.getCandidatePercent() == 0
                || halts.existsById(candidate)) {
            return;
        }
        Instant now = clock.instant();
        Verdict v = evaluate(agents.findSeenSinceForReleaseRollout(now.minus(WINDOW)), candidate, now);
        if (v == null) {
            return;
        }
        String reason = v.reason(candidate, stable);
        halts.save(new XpReleaseHalt(candidate, now, reason.length() > 500 ? reason.substring(0, 500) : reason));
        cachedHaltVersion = null;
        log.error("XamPulse agent release {} HALTED: {}. Its servers go back to {} on their next install run (within 30 minutes). "
                + "Ship the fix under a new version name.", candidate, reason, stable);
    }

    private static int pct(int part, int whole) {
        return whole == 0 ? 0 : Math.round(100f * part / whole);
    }
}

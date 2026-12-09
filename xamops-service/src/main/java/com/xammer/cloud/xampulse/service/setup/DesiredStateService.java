package com.xammer.cloud.xampulse.service.setup;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The install document's authority (plan 3.7): {@code INSTALL} or {@code SKIP}, nothing else, no tenant data.
 * Anything unknown, disconnected, paused, revoked or not in scope answers SKIP, so the answer reveals only whether
 * this exact instance is covered. For tag and all-managed targeting the instance must match the region's target:
 * the inventory plane is asked first, and when it does not confirm the instance (Resource Explorer can take a long
 * while to show a new instance or a tag that was just added) AWS is asked about that one instance, cached and
 * rate-limited (see InstanceCandidateService.liveLookup). So an Auto Scaling group's new instance gets the agent on the
 * association's first run instead of waiting for the inventory.
 *
 * <p>The same document asks a second question, {@code feature=ebpf}: should this server run the application tracer
 * (Grafana Beyla, see install-linux.sh)? {@link #tracing} answers {@code ON} only for a covered server whose account has
 * application tracing on (the default) and whose collection level receives traces (T1, T2); otherwise {@code OFF},
 * which makes the installer remove the tracer.
 */
@Service("xpDesiredStateService")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class DesiredStateService {

    public static final String INSTALL = "INSTALL";
    public static final String SKIP = "SKIP";
    public static final String ON = "ON";
    public static final String OFF = "OFF";
    private static final Set<XpAccountState> ACTIVE = EnumSet.of(XpAccountState.PLANNED, XpAccountState.DEPLOYING,
            XpAccountState.VERIFYING, XpAccountState.CONNECTED, XpAccountState.DEGRADED);

    private final CloudAccountRepository accounts;
    private final XpAccountConfigRepository configs;
    private final XpAccountRegionRepository regions;
    private final XpAgentRepository agents;
    private final InstanceCandidateService candidates;

    public DesiredStateService(CloudAccountRepository accounts, XpAccountConfigRepository configs,
                               XpAccountRegionRepository regions, XpAgentRepository agents, InstanceCandidateService candidates) {
        this.candidates = candidates;
        this.accounts = accounts;
        this.configs = configs;
        this.regions = regions;
        this.agents = agents;
    }

    public String answer(String awsAccountId, String instanceId) {
        if (awsAccountId == null || !awsAccountId.matches("^\\d{12}$") || instanceId == null
                || !SetupPlanValidator.INSTANCE_ID.matcher(instanceId).matches()) {
            return SKIP;
        }
        // The same AWS account can be connected more than once; the instance is covered if any connection covers it.
        for (CloudAccount a : accounts.findByAwsAccountId(awsAccountId)) {
            if (covers(a, instanceId)) {
                return INSTALL;
            }
        }
        return SKIP;
    }

    /** {@code ON} or {@code OFF}: whether the installer should run the application tracer on this server. */
    public String tracing(String awsAccountId, String instanceId) {
        if (awsAccountId == null || !awsAccountId.matches("^\\d{12}$") || instanceId == null
                || !SetupPlanValidator.INSTANCE_ID.matcher(instanceId).matches()) {
            return OFF;
        }
        for (CloudAccount a : accounts.findByAwsAccountId(awsAccountId)) {
            boolean on = configs.findByCloudAccountId(a.getId()).map(XamPulseSetupService::appTracingOf).orElse(false);
            if (on && receivesTraces(a.getId(), instanceId) && covers(a, instanceId)) {
                return ON;
            }
        }
        return OFF;
    }

    /**
     * {@code ON} or {@code OFF}: whether the tracer on this server adds a trace header to outgoing HTTP requests. Only
     * where the tracer runs ({@link #tracing}) and the account turned connected traces on.
     */
    public String propagation(String awsAccountId, String instanceId) {
        if (!ON.equals(tracing(awsAccountId, instanceId))) {
            return OFF;
        }
        for (CloudAccount a : accounts.findByAwsAccountId(awsAccountId)) {
            boolean on = configs.findByCloudAccountId(a.getId()).map(XamPulseSetupService::traceHeadersOf).orElse(false);
            if (on && covers(a, instanceId)) {
                return ON;
            }
        }
        return OFF;
    }

    /** T0 is metrics only: the agent runs no trace receiver there. A server not enrolled yet starts at T1. */
    private boolean receivesTraces(Long cloudAccountId, String instanceId) {
        return agents.findByCloudAccountIdAndInstanceId(cloudAccountId, instanceId)
                .map(XpAgent::getCollectionLevel).map(level -> !"T0".equals(level)).orElse(true);
    }

    private boolean covers(CloudAccount account, String instanceId) {
        Long cloudAccountId = account.getId();
        Optional<XpAccountConfig> cfg = configs.findByCloudAccountId(cloudAccountId);
        if (cfg.isEmpty() || !ACTIVE.contains(SetupStateMachine.parse(cfg.get().getState()))) {
            return false;
        }
        Optional<XpAgent> agent = agents.findByCloudAccountIdAndInstanceId(cloudAccountId, instanceId);
        if (agent.isPresent() && ("PAUSED".equals(agent.get().getState()) || "REVOKED".equals(agent.get().getState()))) {
            return false;
        }
        for (XpAccountRegion row : regions.findByCloudAccountId(cloudAccountId)) {
            switch (String.valueOf(row.getTargetMode())) {
                case "INSTANCES" -> {
                    if (InstanceCandidateService.targetIds(row).contains(instanceId)) {
                        return true;
                    }
                }
                default -> {
                    if ("TAG".equals(row.getTargetMode()) && InstanceCandidateService.targetIds(row).contains(instanceId)) {
                        return true; // added by id next to the tag rule
                    }
                    // Tag and all-managed: the instance must match the row, as the inventory sees it or, when the
                    // inventory does not confirm it, as AWS describes it right now.
                    var found = candidates.inventoryLookup(cloudAccountId, instanceId);
                    if (found.isPresent() && row.getRegion().equals(found.get().seen().region())
                            && InstanceCandidateService.inScope(row, found.get().seen(), found.get().ssmManaged())) {
                        return true;
                    }
                    if (found.isPresent() && !row.getRegion().equals(found.get().seen().region())) {
                        continue; // the inventory knows it lives in another region
                    }
                    var live = candidates.liveLookup(account, instanceId, row.getRegion(), "ALL_MANAGED".equals(row.getTargetMode()));
                    if (live.isPresent() && InstanceCandidateService.inScope(row, live.get().seen(), live.get().ssmManaged())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}

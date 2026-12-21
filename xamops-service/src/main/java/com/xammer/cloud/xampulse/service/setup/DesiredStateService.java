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
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.platform.XpClouds;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.List;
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
 *
 * <p>An Azure VM asks as its subscription and {@code az-<vmId>} (install-linux-azure.sh). It is covered when an Azure
 * connection of that subscription has it in its plan. While {@code xampulse.azure.enabled} is off, or no agent release
 * for Azure is named ({@link ReleaseRolloutService#azureVersion}), an Azure VM gets {@code UNKNOWN}: its installer then
 * leaves things as they are, so switching the flag off never uninstalls running agents.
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
    private boolean azureEnabled;
    private ReleaseRolloutService releases;

    @Value("${xampulse.azure.enabled:false}")
    public void setAzureEnabled(boolean azureEnabled) {
        this.azureEnabled = azureEnabled;
    }

    /** Names the agent release Azure VMs install; without it no Azure VM is told to install. */
    @Autowired(required = false)
    public void setReleases(ReleaseRolloutService releases) {
        this.releases = releases;
    }

    public DesiredStateService(CloudAccountRepository accounts, XpAccountConfigRepository configs,
                               XpAccountRegionRepository regions, XpAgentRepository agents, InstanceCandidateService candidates) {
        this.candidates = candidates;
        this.accounts = accounts;
        this.configs = configs;
        this.regions = regions;
        this.agents = agents;
    }

    /** Where the questions about this server are not answered at all: an Azure VM while Azure is off or has no release. */
    public static final String UNKNOWN = "UNKNOWN";

    /**
     * {@code accountId} is the AWS account id of an EC2 instance, or the subscription id of an Azure VM
     * ({@code instanceId} {@code az-<vmId>}).
     */
    public String answer(String accountId, String instanceId) {
        if (HostIds.isAzure(instanceId) && !azureAnswers()) {
            return UNKNOWN;
        }
        // The same account can be connected more than once; the server is covered if any connection covers it.
        for (CloudAccount a : connections(accountId, instanceId)) {
            if (covers(a, instanceId)) {
                return INSTALL;
            }
        }
        return SKIP;
    }

    private boolean azureAnswers() {
        return azureEnabled && releases != null && releases.azureVersion() != null;
    }

    /** The connections the server could belong to: none when the ids do not fit together. */
    private List<CloudAccount> connections(String accountId, String instanceId) {
        if (HostIds.isAzure(instanceId)) {
            if (!azureEnabled || !HostIds.isGuid(accountId)) {
                return List.of();
            }
            return accounts.findAllByAzureSubscriptionIdIgnoreCase(accountId).stream().filter(XpClouds::isAzure).toList();
        }
        if (accountId == null || !accountId.matches("^\\d{12}$") || !HostIds.isEc2(instanceId)) {
            return List.of();
        }
        return accounts.findByAwsAccountId(accountId);
    }

    /** {@code ON} or {@code OFF}: whether the installer should run the application tracer on this server. */
    public String tracing(String accountId, String instanceId) {
        for (CloudAccount a : connections(accountId, instanceId)) {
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
    public String propagation(String accountId, String instanceId) {
        if (!ON.equals(tracing(accountId, instanceId))) {
            return OFF;
        }
        for (CloudAccount a : connections(accountId, instanceId)) {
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
        if (XpClouds.isAzure(account)) {
            // Azure plans name their VMs (Setup, Add Azure VMs); there is no tag rule or inventory to ask.
            for (XpAccountRegion row : regions.findByCloudAccountId(cloudAccountId)) {
                if (InstanceCandidateService.targetIds(row).contains(instanceId)) {
                    return true;
                }
            }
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

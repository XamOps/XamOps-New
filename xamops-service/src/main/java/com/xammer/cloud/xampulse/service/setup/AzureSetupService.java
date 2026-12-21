package com.xammer.cloud.xampulse.service.setup;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.xampulse.domain.XpAccountConfig;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.dto.XpAccountState;
import com.xammer.cloud.xampulse.dto.XpAzurePlanRequest;
import com.xammer.cloud.xampulse.dto.XpAzureSetup;
import com.xammer.cloud.xampulse.dto.XpLogSourceView;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.repository.XpAccountConfigRepository;
import com.xammer.cloud.xampulse.repository.XpAccountRegionRepository;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory;
import com.xammer.cloud.xampulse.service.azure.AzureVmDirectory.AzureVm;
import com.xammer.cloud.xampulse.service.platform.AuditService;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Setup for an Azure connection (plan 1.3, "Azure Setup"). There is no CloudFormation: the plan names VMs, one
 * {@link XpAccountRegion} row per Azure location (kind {@code AZURE}, target mode {@code INSTANCES}, host ids
 * {@code az-<vmId>}), and the customer runs the install command from Azure Cloud Shell or on the VM, so XamOps keeps
 * Reader access only. The account is {@code PLANNED} until a VM enrols (see {@link XamPulseStackWatcher}).
 *
 * <p>Taking a VM out of the plan makes its desired state SKIP: its 30-minute re-check then removes the agent.
 */
@Service("xpAzureSetupService")
@ConditionalOnProperty(name = {"xampulse.enabled", "xampulse.azure.enabled"}, havingValue = "true")
public class AzureSetupService {

    private static final Logger log = LoggerFactory.getLogger(AzureSetupService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final String KIND = "AZURE";
    /** The row state of an Azure location: there is no stack to follow. */
    public static final String NO_STACK = "NONE";
    /** {@code bucket_mode} of an Azure connection: no S3 archive (Azure Blob Storage is Phase 4). */
    static final String NO_BUCKET = "NONE";
    /** The most VMs one plan names; larger fleets wait for tag targeting (plan Phase 2). */
    public static final int MAX_VMS = SetupPlanValidator.MAX_IDS_PER_REGION;
    private static final Pattern LOCATION = Pattern.compile("^[a-z0-9]{2,32}$");
    // What Azure allows in the names the Cloud Shell command quotes; anything else is left out of the command.
    private static final Pattern RESOURCE_GROUP = Pattern.compile("^[A-Za-z0-9._()-]{1,90}$");
    private static final Pattern VM_NAME = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern RESOURCE_ID = Pattern.compile(
            "^/subscriptions/[0-9a-fA-F-]{36}/resourceGroups/[A-Za-z0-9._()-]{1,90}/providers/Microsoft\\.Compute/virtualMachines/[A-Za-z0-9._-]{1,64}$",
            Pattern.CASE_INSENSITIVE);

    private final XpAccountConfigRepository configs;
    private final XpAccountRegionRepository regions;
    private final XpAgentRepository agents;
    private final AzureVmDirectory vms;
    private final XamPulseTemplateService templates;
    private final LogSourceService sources;
    private final ReleaseRolloutService releases;
    private final AuditService audit;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public AzureSetupService(XpAccountConfigRepository configs, XpAccountRegionRepository regions, XpAgentRepository agents,
                             AzureVmDirectory vms, XamPulseTemplateService templates, LogSourceService sources,
                             ReleaseRolloutService releases, AuditService audit) {
        this(configs, regions, agents, vms, templates, sources, releases, audit, Clock.systemUTC());
    }

    AzureSetupService(XpAccountConfigRepository configs, XpAccountRegionRepository regions, XpAgentRepository agents,
                      AzureVmDirectory vms, XamPulseTemplateService templates, LogSourceService sources,
                      ReleaseRolloutService releases, AuditService audit, Clock clock) {
        this.configs = configs;
        this.regions = regions;
        this.agents = agents;
        this.vms = vms;
        this.templates = templates;
        this.sources = sources;
        this.releases = releases;
        this.audit = audit;
        this.clock = clock;
    }

    /** The VMs, the plan and the commands. Never calls Azure on this thread: the VM list is read in the background. */
    @Transactional(readOnly = true)
    public XpAzureSetup setup(CloudAccount account) {
        XpAccountState state = configs.findByCloudAccountId(account.getId())
                .map(c -> SetupStateMachine.parse(c.getState())).orElse(XpAccountState.NOT_SET_UP);
        AzureVmDirectory.VmList list = vms.list(account);
        Map<String, String> plannedLocation = plannedLocations(account.getId());
        Map<String, XpAgent> agentById = new HashMap<>();
        agents.findByCloudAccountId(account.getId()).forEach(a -> agentById.put(a.getInstanceId(), a));
        Instant now = clock.instant();

        List<XpAzureSetup.Vm> out = new ArrayList<>();
        List<AzureVm> toInstall = new ArrayList<>();
        List<String> unlisted = new ArrayList<>();
        Set<String> listed = new java.util.HashSet<>();
        for (AzureVm vm : list.vms()) {
            if (!HostIds.isGuid(vm.vmId())) {
                continue;
            }
            String hostId = HostIds.forAzureVm(vm.vmId());
            listed.add(hostId);
            boolean planned = plannedLocation.containsKey(hostId);
            if (planned) {
                toInstall.add(vm);
            }
            out.add(vm(hostId, vm, planned, agentById.get(hostId), account, now));
        }
        // Planned VMs the list does not show (deleted in Azure, or not read yet): shown, so they can be taken out.
        plannedLocation.forEach((hostId, location) -> {
            if (!listed.contains(hostId)) {
                unlisted.add(hostId.substring(HostIds.AZURE_PREFIX.length()));
                XpAgent a = agentById.get(hostId);
                out.add(new XpAzureSetup.Vm(hostId, hostId.substring(HostIds.AZURE_PREFIX.length()), null, null, location,
                        null, null, null, true, level(a), InstanceCandidateService.agentInfo(a, now), null));
            }
        });

        AzureVmDirectory.ReadProblem p = list.problem();
        return new XpAzureSetup(state, account.getAzureSubscriptionId(), list.readAt(), list.complete(),
                p == null ? null : new XpAzureSetup.Problem(p.code(), p.message()), releases.azureVersion(), List.copyOf(out),
                plannedLocation.isEmpty() ? null : commands(account.getAzureSubscriptionId(), toInstall, unlisted));
    }

    /** Replaces the plan with these VMs. Every VM must be one Azure lists now, or one already in the plan. */
    @Transactional
    public XpAzureSetup plan(CloudAccount account, XpAzurePlanRequest req, ClientUserDetails user, String ip) {
        if (req == null || req.vmIds() == null || req.vmIds().isEmpty()) {
            throw XamPulseException.invalid("Select at least one VM. To stop watching every VM, disconnect instead.");
        }
        if (req.vmIds().size() > MAX_VMS) {
            throw XamPulseException.invalid("A plan can name at most " + MAX_VMS + " VMs.");
        }
        if (account.getClient() == null) {
            throw XamPulseException.conflict("This connection belongs to no client, so XamPulse cannot be set up on it.");
        }
        List<String> errors = new ArrayList<>();
        Set<String> wanted = new LinkedHashSet<>();
        for (String id : req.vmIds()) {
            if (!HostIds.isGuid(id)) {
                errors.add(id + " is not an Azure VM id.");
            } else {
                wanted.add(id.toLowerCase(Locale.ROOT));
            }
        }
        if (!errors.isEmpty()) {
            throw invalid(errors);
        }

        XpAccountConfig cfg = configs.findByCloudAccountIdForUpdate(account.getId()).orElseGet(() -> {
            XpAccountConfig c = new XpAccountConfig();
            c.setCloudAccountId(account.getId());
            c.setState(XpAccountState.NOT_SET_UP.name());
            c.setCreatedAt(clock.instant());
            c.setBucketMode(NO_BUCKET);
            c.setHotDays(14);
            c.setIaAfterDays(30);
            c.setGlacierIrAfterDays(90);
            c.setExpireAfterDays(365);
            return c;
        });
        Map<String, String> plannedBefore = plannedLocations(account.getId());
        AzureVmDirectory.VmList list = vms.list(account);
        // A VM new to the plan must be one Azure listed. A plan that only keeps or drops planned VMs needs no list, so
        // it can be trimmed while Azure cannot be read (for example after the client secret expired).
        boolean adds = wanted.stream().anyMatch(id -> !plannedBefore.containsKey(HostIds.forAzureVm(id)));
        if (adds && list.readAt() == null) {
            String why = list.problem() == null ? "" : " " + list.problem().message();
            throw XamPulseException.conflict("XamOps has not read this subscription's VMs from Azure yet. Try again in a minute." + why);
        }
        Map<String, AzureVm> byId = new HashMap<>();
        list.vms().forEach(v -> byId.put(v.vmId(), v));

        Map<String, TreeSet<String>> byLocation = new TreeMap<>();
        for (String vmId : wanted) {
            String hostId = HostIds.forAzureVm(vmId);
            AzureVm vm = byId.get(vmId);
            String location;
            if (vm == null) {
                location = plannedBefore.get(hostId);
                if (location == null) {
                    errors.add(vmId + " is not a VM of this subscription, as Azure listed it.");
                    continue;
                }
            } else {
                if (!"linux".equalsIgnoreCase(vm.osType()) && !plannedBefore.containsKey(hostId)) {
                    errors.add(name(vm) + " is not a Linux VM. XamPulse runs on Linux VMs for now.");
                    continue;
                }
                location = vm.location();
            }
            if (location == null || !LOCATION.matcher(location).matches()) {
                errors.add(name(vm) + " has no Azure location XamOps can use.");
                continue;
            }
            byLocation.computeIfAbsent(location, k -> new TreeSet<>()).add(hostId);
        }
        if (!errors.isEmpty()) {
            throw invalid(errors);
        }

        XpAccountState state = SetupStateMachine.parse(cfg.getState());
        if (state == XpAccountState.NOT_SET_UP || state == XpAccountState.DISCONNECTED || state == XpAccountState.PLANNED) {
            cfg.setState(SetupStateMachine.move(state, XpAccountState.PLANNED).name());
        }
        cfg.setClientId(account.getClient().getId());
        cfg.setHomeRegion(byLocation.keySet().iterator().next());
        cfg.setUpdatedAt(clock.instant());
        configs.save(cfg);
        if (state == XpAccountState.DISCONNECTED) {
            // Disconnect revoked every agent; planning again lets the chosen VMs enrol again.
            for (XpAgent a : agents.findByCloudAccountId(account.getId())) {
                if ("REVOKED".equals(a.getState())) {
                    a.setState("PENDING");
                    a.setPendingCommand(null);
                    agents.save(a);
                }
            }
        }

        Map<String, XpAccountRegion> rows = new HashMap<>();
        for (XpAccountRegion r : regions.findByCloudAccountId(account.getId())) {
            rows.put(r.getRegion(), r);
        }
        for (Map.Entry<String, TreeSet<String>> e : byLocation.entrySet()) {
            XpAccountRegion row = rows.remove(e.getKey());
            if (row == null) {
                row = new XpAccountRegion();
                row.setCloudAccountId(account.getId());
                row.setRegion(e.getKey());
            }
            row.setKind(KIND);
            row.setState(NO_STACK);
            row.setTargetMode("INSTANCES");
            row.setTargetInstanceIdsJson(write(List.copyOf(e.getValue())));
            row.setObserveTagKey(null);
            row.setObserveTagValue(null);
            regions.save(row);
        }
        rows.values().forEach(regions::delete); // locations with no VM left in the plan
        if (sources.list(account.getId()).isEmpty()) {
            sources.replace(account.getId(), List.of(new XpLogSourceView(null, "SYSTEM", List.of(), null, true, List.of())));
        }
        int count = byLocation.values().stream().mapToInt(Set::size).sum();
        audit.record(user, account.getId(), "setup.azure-plan", "vms=" + count + " locations=" + byLocation.keySet(), ip);
        return setup(account);
    }

    /** Host id to location, for every VM the plan names. */
    private Map<String, String> plannedLocations(Long accountId) {
        Map<String, String> out = new TreeMap<>();
        for (XpAccountRegion r : regions.findByCloudAccountId(accountId)) {
            for (String id : InstanceCandidateService.targetIds(r)) {
                if (HostIds.isAzure(id)) {
                    out.putIfAbsent(id, r.getRegion());
                }
            }
        }
        return out;
    }

    private XpAzureSetup.Vm vm(String hostId, AzureVm vm, boolean planned, XpAgent a, CloudAccount account, Instant now) {
        return new XpAzureSetup.Vm(hostId, vm.vmId(), vm.name(), vm.resourceGroup(), vm.location(), vm.size(), vm.osType(),
                vm.powerState(), planned, level(a), InstanceCandidateService.agentInfo(a, now), portalUrl(account, vm.resourceId()));
    }

    private static String level(XpAgent a) {
        return a == null || a.getCollectionLevel() == null ? "T1" : a.getCollectionLevel();
    }

    /** The VM's page in the Azure portal, in the connection's tenant; null for a resource id that is not a VM's. */
    static String portalUrl(CloudAccount account, String resourceId) {
        if (resourceId == null || !RESOURCE_ID.matcher(resourceId).matches()) {
            return null;
        }
        String tenant = account.getAzureTenantId();
        String at = tenant != null && HostIds.isGuid(tenant) ? "@" + tenant.toLowerCase(Locale.ROOT) : "";
        return "https://portal.azure.com/#" + at + "/resource" + resourceId + "/overview";
    }

    /**
     * The install commands. The Cloud Shell one runs the script on each VM through Azure's Run Command (as root, no
     * inbound port needed) and prints what the script printed. VMs whose names fall outside what Azure allows are left
     * out rather than quoted. Null when the public install address is not configured.
     */
    /**
     * The install commands for the plan's VMs as Azure listed them ({@code planned}); {@code unlisted} are the vmIds of
     * planned VMs the list does not show, which the Cloud Shell command cannot name.
     */
    XpAzureSetup.Commands commands(String subscriptionId, List<AzureVm> planned, List<String> unlisted) {
        String url;
        try {
            url = templates.azureInstallScriptUrl();
        } catch (XamPulseException e) {
            log.warn("XamPulse Azure setup: no install address ({})", e.getMessage());
            return null;
        }
        String fetch = "curl -fsSL '" + url + "' -o /tmp/xampulse-azure.sh && bash /tmp/xampulse-azure.sh";
        StringBuilder targets = new StringBuilder();
        List<String> notInCommand = new ArrayList<>();
        for (AzureVm vm : planned) {
            if (vm.resourceGroup() != null && vm.name() != null && RESOURCE_GROUP.matcher(vm.resourceGroup()).matches()
                    && VM_NAME.matcher(vm.name()).matches() && "linux".equalsIgnoreCase(vm.osType())) {
                targets.append(targets.isEmpty() ? "" : " ").append('\'').append(vm.resourceGroup()).append('/').append(vm.name()).append('\'');
            } else {
                notInCommand.add(name(vm));
            }
        }
        notInCommand.addAll(unlisted);
        String cloudShell = null;
        if (!targets.isEmpty() && HostIds.isGuid(subscriptionId)) {
            cloudShell = "az account set --subscription '" + subscriptionId.toLowerCase(Locale.ROOT) + "'\n"
                    + "for vm in " + targets + "; do\n"
                    + "  echo \"== ${vm}\"\n"
                    + "  az vm run-command invoke --resource-group \"${vm%%/*}\" --name \"${vm#*/}\" --command-id RunShellScript \\\n"
                    + "    --scripts \"" + fetch + "\" \\\n"
                    + "    --query 'value[0].message' --output tsv\n"
                    + "done";
        }
        String onVm = "curl -fsSL '" + url + "' -o xampulse-azure.sh && sudo bash xampulse-azure.sh";
        String uninstall = "for u in xampulse-recheck.timer xampulse-recheck.service xampulse-beyla.service xampulse-agent.service; do\n"
                + "  sudo systemctl disable --now \"$u\" 2>/dev/null; sudo rm -f \"/etc/systemd/system/$u\"\n"
                + "done\n"
                + "sudo rm -rf /opt/xampulse /usr/local/lib/xampulse /var/lib/xampulse /var/log/xampulse\n"
                + "sudo systemctl daemon-reload";
        return new XpAzureSetup.Commands(url, cloudShell, onVm, uninstall, List.copyOf(notInCommand));
    }

    private static String name(AzureVm vm) {
        return vm == null ? "A VM" : vm.name() == null ? vm.vmId() : vm.name();
    }

    private static XamPulseException invalid(List<String> errors) {
        return new XamPulseException("XP_INVALID_REQUEST", 400, errors.get(0), Map.of("errors", List.copyOf(errors)));
    }

    private static String write(List<String> ids) {
        try {
            return JSON.writeValueAsString(ids);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}

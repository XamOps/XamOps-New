package com.xammer.cloud.xampulse.service.azure;

import com.azure.core.management.AzureEnvironment;
import com.azure.core.management.profile.AzureProfile;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.service.azure.AzureClientProvider;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Lists a subscription's VMs through Azure Resource Manager with the account's own Reader credential, and keeps the
 * list for five minutes. Resource Manager has no lookup by vmId, so one list answers every lookup in that time. A VM
 * created after the list was read is not in it: when a lookup misses and the list is more than a minute old, it is
 * read again once.
 */
@Component("xpAzureVmDirectory")
@ConditionalOnProperty(name = {"xampulse.enabled", "xampulse.azure.enabled"}, havingValue = "true")
public class ArmAzureVmDirectory implements AzureVmDirectory {

    private static final Logger log = LoggerFactory.getLogger(ArmAzureVmDirectory.class);
    static final Duration KEEP = Duration.ofMinutes(5);
    static final Duration REREAD_AFTER = Duration.ofMinutes(1);
    /** More VMs than any subscription XamPulse watches; bounds what one list can hold in memory. */
    static final int MAX_VMS = 20_000;

    /** Reads every VM of the account's subscription; replaced in tests. */
    @FunctionalInterface
    public interface Lister {
        List<AzureVm> list(CloudAccount account);
    }

    private record Snapshot(Map<String, AzureVm> byVmId, Instant readAt) {}

    private final Lister lister;
    private final Clock clock;
    private final Cache<String, Snapshot> cache = Caffeine.newBuilder().expireAfterWrite(KEEP).maximumSize(1_000).build();

    @Autowired
    public ArmAzureVmDirectory(AzureClientProvider clients) {
        this(armLister(clients), Clock.systemUTC());
    }

    public ArmAzureVmDirectory(Lister lister, Clock clock) {
        this.lister = lister;
        this.clock = clock;
    }

    @Override
    public Optional<AzureVm> find(CloudAccount account, String vmId) {
        if (account == null || account.getId() == null || !HostIds.isGuid(vmId)
                || account.getAzureSubscriptionId() == null || account.getAzureSubscriptionId().isBlank()) {
            return Optional.empty();
        }
        String key = account.getId() + "/" + account.getAzureSubscriptionId().toLowerCase(Locale.ROOT);
        String id = vmId.toLowerCase(Locale.ROOT);
        Snapshot s = cache.get(key, k -> read(account));
        // The age is judged on this class's clock; the cache's own expiry only frees memory.
        if (olderThan(s, KEEP)) {
            cache.invalidate(key);
            s = cache.get(key, k -> read(account));
        }
        AzureVm vm = s.byVmId().get(id);
        if (vm == null && olderThan(s, REREAD_AFTER)) {
            cache.invalidate(key);
            s = cache.get(key, k -> read(account));
            vm = s.byVmId().get(id);
        }
        return Optional.ofNullable(vm);
    }

    private boolean olderThan(Snapshot s, Duration age) {
        return Duration.between(s.readAt(), clock.instant()).compareTo(age) > 0;
    }

    private Snapshot read(CloudAccount account) {
        List<AzureVm> vms;
        try {
            vms = lister.list(account);
        } catch (Unavailable e) {
            throw e;
        } catch (Exception e) {
            log.warn("XamPulse: Azure VMs of account {} could not be listed: {}", account.getId(), e.getClass().getSimpleName());
            throw new Unavailable("Azure VMs could not be listed");
        }
        Map<String, AzureVm> byId = new HashMap<>();
        for (AzureVm vm : vms) {
            if (vm != null && vm.vmId() != null) {
                byId.put(vm.vmId().toLowerCase(Locale.ROOT), vm);
            }
        }
        return new Snapshot(Map.copyOf(byId), clock.instant());
    }

    static Lister armLister(AzureClientProvider clients) {
        return account -> {
            AzureProfile profile = new AzureProfile(account.getAzureTenantId(), account.getAzureSubscriptionId(), AzureEnvironment.AZURE);
            AzureResourceManager arm = AzureResourceManager.authenticate(clients.getCredential(account), profile)
                    .withSubscription(account.getAzureSubscriptionId());
            List<AzureVm> out = new ArrayList<>();
            for (VirtualMachine vm : arm.virtualMachines().list()) {
                if (out.size() >= MAX_VMS) {
                    log.warn("XamPulse: account {} has more than {} Azure VMs; the rest are not listed", account.getId(), MAX_VMS);
                    break;
                }
                if (vm.vmId() == null) {
                    continue;
                }
                out.add(new AzureVm(
                        vm.vmId().toLowerCase(Locale.ROOT),
                        vm.name(),
                        vm.resourceGroupName(),
                        vm.regionName() == null ? null : vm.regionName().toLowerCase(Locale.ROOT),
                        vm.size() == null ? null : vm.size().toString(),
                        vm.osType() == null ? null : vm.osType().toString(),
                        vm.id(),
                        tags(vm.tags())));
            }
            return out;
        };
    }

    private static Map<String, String> tags(Map<String, String> tags) {
        if (tags == null) {
            return Map.of();
        }
        Map<String, String> out = new HashMap<>();
        tags.forEach((k, v) -> {
            if (k != null) {
                out.put(k, v == null ? "" : v);
            }
        });
        return Map.copyOf(out);
    }
}

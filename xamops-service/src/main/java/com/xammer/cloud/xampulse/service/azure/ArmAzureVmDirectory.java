package com.xammer.cloud.xampulse.service.azure;

import com.azure.core.credential.TokenCredential;
import com.azure.core.management.AzureEnvironment;
import com.azure.core.management.profile.AzureProfile;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Answers "which Azure VM is this?" from a list of the subscription's VMs. The list is read through Azure Resource
 * Manager with the account's own service principal (Reader), on a background thread, never on the enrolling agent's
 * request: Resource Manager has no lookup by vmId, and listing a large subscription takes seconds while the request
 * holds a database connection.
 *
 * <ul>
 *   <li>A list is fresh for five minutes. A VM found in an older one (up to an hour) is still answered, since a VM's
 *       location never changes, while a new list is read.</li>
 *   <li>A VM the list does not have is "not yet". A new list is read at most once a minute per account. The VM is
 *       "missing" only when a complete list, started at least a minute after the VM was first asked about, still does
 *       not have it; it then stays missing for ten minutes without further reads.</li>
 *   <li>A list cut off at {@link #MAX_VMS} never rules a VM missing.</li>
 * </ul>
 */
@Component("xpAzureVmDirectory")
@ConditionalOnProperty(name = {"xampulse.enabled", "xampulse.azure.enabled"}, havingValue = "true")
public class ArmAzureVmDirectory implements AzureVmDirectory, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ArmAzureVmDirectory.class);
    static final Duration KEEP = Duration.ofMinutes(5);
    static final Duration USABLE = Duration.ofHours(1);
    static final Duration REREAD_AFTER = Duration.ofMinutes(1);
    static final Duration MISSING_KEPT = Duration.ofMinutes(10);
    /** More VMs than any subscription XamPulse watches; bounds what one list can hold in memory. */
    static final int MAX_VMS = 20_000;

    /** Whose service principal lists which subscription. Copied from the account, so no entity leaves the request. */
    public record Target(Long accountId, String tenantId, String clientId, String clientSecret, String subscriptionId) {
        static Target of(CloudAccount a) {
            return new Target(a.getId(), a.getAzureTenantId(), a.getAzureClientId(), a.getAzureClientSecret(), a.getAzureSubscriptionId());
        }

        @Override
        public String toString() {
            return "Target[account=" + accountId + "]"; // never the secret
        }
    }

    /** The subscription's VMs; {@code complete} is false when the list stopped at {@link #MAX_VMS}. */
    public record Listing(List<AzureVm> vms, boolean complete) {}

    /** Reads every VM of a subscription; replaced in tests. */
    @FunctionalInterface
    public interface Lister {
        Listing list(Target target);
    }

    private record Snapshot(Map<String, AzureVm> byVmId, Instant readAt, boolean complete) {}

    private final Lister lister;
    private final Executor executor;
    private final ExecutorService ownExecutor;
    private final Clock clock;
    // Ages are judged on this class's clock; the caches' own expiry only frees memory.
    private final Cache<String, Snapshot> lists = Caffeine.newBuilder().expireAfterWrite(USABLE).maximumSize(1_000).build();
    private final Cache<String, Instant> lastRead = Caffeine.newBuilder().expireAfterWrite(USABLE).maximumSize(1_000).build();
    private final Cache<String, Instant> firstMiss = Caffeine.newBuilder().expireAfterWrite(USABLE).maximumSize(50_000).build();
    private final Cache<String, Instant> ruledMissing = Caffeine.newBuilder().expireAfterWrite(USABLE).maximumSize(50_000).build();
    private final Set<String> reading = ConcurrentHashMap.newKeySet();

    @Autowired
    public ArmAzureVmDirectory() {
        this(armLister(), Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "xp-azure-vm-list");
            t.setDaemon(true);
            return t;
        }), Clock.systemUTC(), true);
    }

    /** For tests: {@code executor} runs the background reads ({@code Runnable::run} runs them at once). */
    public ArmAzureVmDirectory(Lister lister, Executor executor, Clock clock) {
        this(lister, executor, clock, false);
    }

    private ArmAzureVmDirectory(Lister lister, Executor executor, Clock clock, boolean owned) {
        this.lister = lister;
        this.executor = executor;
        this.ownExecutor = owned ? (ExecutorService) executor : null;
        this.clock = clock;
    }

    @Override
    public Lookup lookup(CloudAccount account, String vmId) {
        if (account == null || account.getId() == null || !HostIds.isGuid(vmId)
                || account.getAzureSubscriptionId() == null || account.getAzureSubscriptionId().isBlank()) {
            return new Missing();
        }
        String key = account.getId() + "/" + account.getAzureSubscriptionId().toLowerCase(Locale.ROOT);
        String id = vmId.toLowerCase(Locale.ROOT);
        String vmKey = key + "/" + id;
        Instant now = clock.instant();

        Snapshot s = lists.getIfPresent(key);
        if (s != null && olderThan(s.readAt(), USABLE, now)) {
            s = null;
        }
        boolean fresh = s != null && !olderThan(s.readAt(), KEEP, now);
        AzureVm vm = s == null ? null : s.byVmId().get(id);
        if (vm != null) {
            if (!fresh) {
                read(Target.of(account), key, now);
            }
            firstMiss.invalidate(vmKey);
            ruledMissing.invalidate(vmKey);
            return new Found(vm);
        }
        Instant ruled = ruledMissing.getIfPresent(vmKey);
        if (ruled != null && !olderThan(ruled, MISSING_KEPT, now)) {
            return new Missing();
        }
        if (s == null) {
            read(Target.of(account), key, now);
            return new NotYet();
        }
        Instant first = firstMiss.get(vmKey, k -> now);
        if (s.complete() && !s.readAt().isBefore(first.plus(REREAD_AFTER))) {
            ruledMissing.put(vmKey, now);
            firstMiss.invalidate(vmKey);
            log.info("XamPulse: Azure does not list VM {} in the subscription of account {}", id, account.getId());
            return new Missing();
        }
        if (s.complete() || !fresh) {
            read(Target.of(account), key, now); // a newer list may have it
        }
        return new NotYet();
    }

    private static boolean olderThan(Instant at, Duration age, Instant now) {
        return Duration.between(at, now).compareTo(age) > 0;
    }

    /** Starts one background read for the account, unless one is running or one started less than a minute ago. */
    private void read(Target target, String key, Instant now) {
        Instant last = lastRead.getIfPresent(key);
        if (last != null && Duration.between(last, now).compareTo(REREAD_AFTER) < 0) {
            return;
        }
        if (!reading.add(key)) {
            return;
        }
        lastRead.put(key, now);
        try {
            executor.execute(() -> {
                try {
                    Instant started = clock.instant();
                    Listing listing = lister.list(target);
                    lists.put(key, snapshot(listing, started));
                } catch (RuntimeException e) {
                    log.warn("XamPulse: Azure VMs of account {} could not be listed: {}", target.accountId(), e.getClass().getSimpleName());
                } finally {
                    reading.remove(key);
                }
            });
        } catch (RejectedExecutionException e) {
            reading.remove(key);
        }
    }

    private static Snapshot snapshot(Listing listing, Instant readAt) {
        Map<String, AzureVm> byId = new HashMap<>();
        for (AzureVm vm : listing.vms()) {
            if (vm != null && vm.vmId() != null) {
                byId.put(vm.vmId().toLowerCase(Locale.ROOT), vm);
            }
        }
        return new Snapshot(Map.copyOf(byId), readAt, listing.complete());
    }

    @Override
    public void destroy() {
        if (ownExecutor != null) {
            ownExecutor.shutdownNow();
        }
    }

    /**
     * Lists with the account's own service principal. The platform's shared Azure client is keyed by subscription
     * alone, so two XamOps accounts on one subscription would share whichever credential came first; this one is keyed
     * by account and principal, and a rotated secret gets a new credential.
     */
    static Lister armLister() {
        Cache<String, TokenCredential> credentials = Caffeine.newBuilder().expireAfterAccess(Duration.ofHours(24)).maximumSize(1_000).build();
        return t -> {
            String credentialKey = t.accountId() + "|" + t.tenantId() + "|" + t.clientId() + "|" + sha256(t.clientSecret());
            TokenCredential credential = credentials.get(credentialKey, k -> new ClientSecretCredentialBuilder()
                    .tenantId(t.tenantId())
                    .clientId(t.clientId())
                    .clientSecret(t.clientSecret())
                    .build());
            AzureProfile profile = new AzureProfile(t.tenantId(), t.subscriptionId(), AzureEnvironment.AZURE);
            AzureResourceManager arm = AzureResourceManager.authenticate(credential, profile).withSubscription(t.subscriptionId());
            List<AzureVm> out = new ArrayList<>();
            boolean complete = true;
            for (VirtualMachine vm : arm.virtualMachines().list()) {
                if (out.size() >= MAX_VMS) {
                    log.warn("XamPulse: account {} has more than {} Azure VMs; the rest are not listed", t.accountId(), MAX_VMS);
                    complete = false;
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
            return new Listing(List.copyOf(out), complete);
        };
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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

package com.xammer.cloud.xampulse.service.query;

import com.xammer.cloud.domain.AwsCloudResource;
import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.repository.AwsCloudResourceRepository;
import com.xammer.cloud.repository.CloudAccountRepository;
import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.aws.Ec2FactsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a private address of an account is: an EC2 server (its Name tag, else its id, and its state), or a load
 * balancer, NAT gateway, VPC endpoint... An eBPF tracer sees an HTTPS or TCP call to another server only by its
 * number, so a stopped server whose calls all fail reads "10.1.11.163" on the APM map. Named here, it reads
 * "XamOps-Prod-OpenObserve (stopped)".
 *
 * <p>From XamOps' AWS inventory first (a database read, no AWS call), then, for addresses the inventory does not name,
 * the cached network interface lookup in the regions the account's agents run in (an EC2 API call, never billed).
 * Anything still unnamed (a container's bridge address, another account) stays a number: never a guess. The APM page
 * and the outside-service alerts read addresses through this one class, so they cannot name them differently.
 */
@Service("xpPrivateAddressNames")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class PrivateAddressNames {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PrivateAddressNames.class);

    /** Lookups are kept this long per account (the inventory syncs far less often). */
    static final Duration TTL = Duration.ofMinutes(5);
    /** A server whose agent was heard from this recently answers for itself: its services' spans carry its failures. */
    static final Duration REPORTING = Duration.ofMinutes(10);
    static final int MAX_ADDRESSES = 500;
    static final String EC2_TYPE = "EC2 Instance";

    /**
     * What owns an address. {@code instanceId} is null for an owner that is not a server (a load balancer...).
     * {@code reporting}: the server runs a XamPulse agent that reported lately, so calls its traced services answer are
     * already on the map as calls to those services, and their failures are those services' errors.
     * {@code loadBalancer}: a load balancer's network interface (Application, Network or Gateway Load Balancer).
     */
    public record Owner(String name, String state, String instanceId, boolean reporting, boolean loadBalancer) {
        public Owner(String name, String state, String instanceId, boolean reporting) {
            this(name, state, instanceId, reporting, false);
        }

        /** The name, with the server's state when it is not running: "XamOps-Prod-OpenObserve (stopped)". */
        public String label() {
            return state == null || state.isBlank() || "running".equalsIgnoreCase(state) ? name : name + " (" + state.toLowerCase(java.util.Locale.ROOT) + ")";
        }
    }

    private record Cached(Map<String, Owner> owners, Set<String> asked, Instant at) {}

    private final AwsCloudResourceRepository inventory;
    private final XpAgentRepository agents;
    private final CloudAccountRepository accounts;
    private final Clock clock;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();
    private Ec2FactsService ec2;

    @Autowired
    public PrivateAddressNames(AwsCloudResourceRepository inventory, XpAgentRepository agents, CloudAccountRepository accounts) {
        this(inventory, agents, accounts, Clock.systemUTC());
    }

    PrivateAddressNames(AwsCloudResourceRepository inventory, XpAgentRepository agents, CloudAccountRepository accounts, Clock clock) {
        this.inventory = inventory;
        this.agents = agents;
        this.accounts = accounts;
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setEc2(Ec2FactsService ec2) {
        this.ec2 = ec2;
    }

    /** The owners of those of {@code addresses} that are private and named, by address. Never throws. */
    public Map<String, Owner> owners(long accountId, Collection<String> addresses) {
        Set<String> wanted = new TreeSet<>();
        for (String a : addresses) {
            if (a != null && ApmPeers.isIp(a) && ApmPeers.isPrivate(a) && !ApmPeers.isLoopback(a) && ApmPeers.awsApi(a) == null) {
                wanted.add(a);
                if (wanted.size() >= MAX_ADDRESSES) {
                    break;
                }
            }
        }
        if (wanted.isEmpty()) {
            return Map.of();
        }
        Instant now = clock.instant();
        Cached c = cache.get(accountId);
        if (c != null && c.at().plus(TTL).isAfter(now) && c.asked().containsAll(wanted)) {
            return only(c.owners(), wanted);
        }
        Set<String> asked = new TreeSet<>(wanted);
        if (c != null && c.at().plus(TTL).isAfter(now)) {
            asked.addAll(c.asked()); // one entry per account keeps every address asked for lately
        }
        Map<String, Owner> found = lookUp(accountId, asked, now);
        cache.put(accountId, new Cached(Map.copyOf(found), Set.copyOf(asked), now));
        if (cache.size() > 2000) {
            cache.entrySet().removeIf(e -> e.getValue().at().plus(TTL).isBefore(now));
        }
        return only(found, wanted);
    }

    /**
     * The name an address goes by as an outside service: only owners that do not answer for themselves (a stopped
     * server, one without a reporting agent, a load balancer...). A reporting server's address stays a number there,
     * as before, because the calls its services answer are already counted as those services.
     */
    public Map<String, String> outsideNames(long accountId, Collection<String> addresses) {
        Map<String, String> out = new HashMap<>();
        owners(accountId, addresses).forEach((ip, o) -> {
            if (!o.reporting()) {
                out.put(ip, o.name());
            }
        });
        return out;
    }

    private Map<String, Owner> lookUp(long accountId, Set<String> ips, Instant now) {
        Map<String, Instant> seen = new HashMap<>();
        Set<String> regions = new LinkedHashSet<>();
        try {
            for (XpAgent a : agents.findByCloudAccountId(accountId)) {
                if ("ACTIVE".equals(a.getState()) && a.getLastSeenAt() != null) {
                    seen.put(a.getInstanceId(), a.getLastSeenAt());
                }
                if (a.getRegion() != null) {
                    regions.add(a.getRegion());
                }
            }
        } catch (RuntimeException e) {
            log.debug("XamPulse address names: agents unavailable: {}", e.getMessage());
        }
        Map<String, AwsCloudResource> byInstance = new HashMap<>();
        Map<String, Owner> out = new HashMap<>();
        try {
            for (AwsCloudResource r : inventory.findActiveByCloudAccountIdAndDisplayType(accountId, EC2_TYPE)) {
                if (r.getResourceId() == null) {
                    continue;
                }
                byInstance.put(r.getResourceId(), r);
                String ip = InfrastructureService.parseMap(r.getDetails()).get("Private IP");
                if (ip != null && ips.contains(ip.trim()) && !"terminated".equalsIgnoreCase(r.getState())) {
                    out.put(ip.trim(), server(r.getResourceId(), r.getName(), r.getState(), seen, now));
                }
            }
        } catch (RuntimeException e) {
            log.debug("XamPulse address names: inventory unavailable: {}", e.getMessage());
        }
        List<String> rest = ips.stream().filter(ip -> !out.containsKey(ip)).toList();
        if (rest.isEmpty() || ec2 == null || regions.isEmpty()) {
            return out;
        }
        CloudAccount account;
        try {
            account = accounts.findById(accountId).orElse(null);
        } catch (RuntimeException e) {
            account = null;
        }
        if (account == null) {
            return out;
        }
        for (String region : regions) {
            List<String> left = rest.stream().filter(ip -> !out.containsKey(ip)).toList();
            if (left.isEmpty()) {
                break;
            }
            Map<String, Ec2FactsService.EniOwner> enis = ec2.eniOwners(account, region, left);
            List<String> unknownServers = enis.values().stream().map(Ec2FactsService.EniOwner::instanceId)
                    .filter(id -> id != null && !byInstance.containsKey(id)).distinct().toList();
            Map<String, Ec2FactsService.PeerKey> keys = unknownServers.isEmpty() ? Map.of() : ec2.peerKeys(account, region, unknownServers);
            for (Ec2FactsService.EniOwner e : enis.values()) {
                if (e.instanceId() != null) {
                    AwsCloudResource r = byInstance.get(e.instanceId());
                    Ec2FactsService.PeerKey k = keys.get(e.instanceId());
                    String name = r != null ? r.getName() : k == null ? null : k.name();
                    String state = r != null ? r.getState() : k == null ? null : k.state();
                    out.put(e.ip(), server(e.instanceId(), name, state, seen, now));
                } else {
                    ObservedConnections.Peer p = ObservedConnections.fromInterface(accountId, e, Map.of());
                    if (p != null && p.label() != null && !p.label().isBlank()) {
                        out.put(e.ip(), new Owner(p.label(), null, null, false, e.description() != null && e.description().trim().startsWith("ELB ")));
                    }
                }
            }
        }
        return out;
    }

    private static Owner server(String instanceId, String name, String state, Map<String, Instant> seen, Instant now) {
        Instant last = seen.get(instanceId);
        boolean reporting = last != null && last.plus(REPORTING).isAfter(now) && (state == null || "running".equalsIgnoreCase(state));
        return new Owner(name == null || name.isBlank() ? instanceId : name.trim(), state, instanceId, reporting);
    }

    private static Map<String, Owner> only(Map<String, Owner> all, Set<String> wanted) {
        Map<String, Owner> out = new HashMap<>();
        wanted.forEach(ip -> {
            Owner o = all.get(ip);
            if (o != null) {
                out.put(ip, o);
            }
        });
        return out;
    }
}

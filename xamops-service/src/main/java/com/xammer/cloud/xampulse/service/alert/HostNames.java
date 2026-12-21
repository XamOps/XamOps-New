package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
import com.xammer.cloud.xampulse.service.azure.AzureHostFacts;
import com.xammer.cloud.xampulse.service.platform.HostIds;
import com.xammer.cloud.xampulse.service.insight.TopologyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The name of an alert's host, so alert text, incidents and every channel show "Name (host-id)" like the Hosts page:
 * an EC2 server's Name tag, from the same cached EC2 lookup as the Hosts page ({@link TopologyService#keys}), asked
 * for all of the account's hosts at once so that lookup's cache is shared rather than replaced one host at a time;
 * an Azure VM's name, from the subscription's cached VM list ({@link AzureHostFacts}). Any failure gives no name, and
 * the host id is shown as before.
 */
@Component("xpHostNames")
@ConditionalOnProperty(name = "xampulse.enabled", havingValue = "true")
public class HostNames {

    private static final Logger log = LoggerFactory.getLogger(HostNames.class);

    /** Names are read once per account in this window, not once per alert. */
    static final Duration TTL = Duration.ofMinutes(5);

    private final TopologyService topology;
    private final XpAgentRepository agents;
    private final Clock clock;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(Map<String, String> names, Instant at) {}

    @Autowired
    public HostNames(TopologyService topology, XpAgentRepository agents) {
        this(topology, agents, Clock.systemUTC());
    }

    HostNames(TopologyService topology, XpAgentRepository agents, Clock clock) {
        this.topology = topology;
        this.agents = agents;
        this.clock = clock;
    }

    /** Azure VM names; absent while XamPulse is off, and empty while Azure is off. */
    private AzureHostFacts azure;

    @Autowired(required = false)
    public void setAzure(AzureHostFacts azure) {
        this.azure = azure;
    }

    /**
     * The host's name, or null: not a host id, no Name tag (EC2), the VM list not read yet (Azure), or the lookup
     * failed.
     */
    public String nameOf(Long accountId, String instanceId) {
        if (accountId == null || !HostIds.isHost(instanceId)) {
            return null;
        }
        try {
            Instant now = clock.instant();
            Cached c = cache.get(accountId);
            if (c == null || !c.at().plus(TTL).isAfter(now)) {
                c = new Cached(load(accountId), now);
                cache.put(accountId, c);
            }
            return c.names().get(instanceId);
        } catch (RuntimeException e) {
            log.warn("XamPulse host name lookup failed for account {}: {}", accountId, e.getClass().getSimpleName());
            return null;
        }
    }

    private Map<String, String> load(Long accountId) {
        List<String> ids = agents.findByCloudAccountId(accountId).stream()
                .map(XpAgent::getInstanceId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new HashMap<>();
        // Every id, as the Hosts page asks, so the EC2 lookup's cache is shared (an Azure account has no EC2 names).
        topology.keys(accountId, ids).forEach((id, key) -> put(out, id, key == null ? null : key.name()));
        if (azure != null && ids.stream().anyMatch(HostIds::isAzure)) {
            azure.byHostId(accountId).forEach((id, vm) -> {
                if (ids.contains(id)) {
                    put(out, id, vm.name());
                }
            });
        }
        return Map.copyOf(out);
    }

    private static void put(Map<String, String> out, String id, String rawName) {
        String name = rawName == null ? "" : rawName.replaceAll("\\p{Cntrl}", " ").strip();
        if (!name.isEmpty() && !name.equals(id)) {
            out.put(id, name);
        }
    }

    /**
     * The text with the instance id, wherever it stands on its own, shown as "Name (instance-id)". Unchanged without
     * a name, and when the text already names the host.
     */
    public static String named(String text, String instanceId, String hostName) {
        if (text == null || instanceId == null || hostName == null || hostName.isBlank()) {
            return text;
        }
        String label = Notification.hostLabel(instanceId, hostName);
        if (text.contains(label)) {
            return text;
        }
        return text.replaceAll("(?<![\\w-])" + Pattern.quote(instanceId) + "(?![\\w-])", Matcher.quoteReplacement(label));
    }
}

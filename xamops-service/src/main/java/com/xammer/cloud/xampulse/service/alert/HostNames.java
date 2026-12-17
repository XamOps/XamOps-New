package com.xammer.cloud.xampulse.service.alert;

import com.xammer.cloud.xampulse.domain.XpAgent;
import com.xammer.cloud.xampulse.repository.XpAgentRepository;
import com.xammer.cloud.xampulse.service.alert.channel.Notification;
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
 * The EC2 Name tag of an alert's host, so alert text, incidents and every channel show "Name (instance-id)" like the
 * Hosts page. Read from the same cached EC2 lookup as the Hosts page ({@link TopologyService#keys}), asked for all of
 * the account's hosts at once so that lookup's cache is shared rather than replaced one host at a time. Any failure
 * gives no name, and the instance id is shown as before.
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

    /**
     * The host's Name tag, or null: not an EC2 instance id, no Name tag, or EC2 could not be read. EC2 only: the names
     * come from the AWS topology, which knows nothing of Azure VMs.
     */
    public String nameOf(Long accountId, String instanceId) {
        if (accountId == null || !com.xammer.cloud.xampulse.service.platform.HostIds.isEc2(instanceId)) {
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
        topology.keys(accountId, ids).forEach((id, key) -> {
            String name = key == null || key.name() == null ? "" : key.name().replaceAll("\\p{Cntrl}", " ").strip();
            if (!name.isEmpty() && !name.equals(id)) {
                out.put(id, name);
            }
        });
        return Map.copyOf(out);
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

package com.xammer.cloud.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Validates customer-supplied Jenkins base URLs before an outbound request is made.
 *
 * <p>Jenkins servers are public HTTPS endpoints by default. An exact hostname can be approved for
 * a private address or legacy HTTP through configuration. Loopback, link-local/metadata,
 * multicast, unspecified, CGNAT, and reserved destinations remain blocked even when a hostname is
 * listed. Queries, fragments, and URL credentials are forbidden because a Jenkins base URL only
 * needs an origin and an optional context path.
 */
@Component
public class JenkinsUrlPolicy {

    private static final int MAX_URL_LENGTH = 2048;

    private final Set<String> allowedPrivateHosts;
    private final Set<String> allowedHttpHosts;
    private final Function<String, List<InetAddress>> resolver;

    @Autowired
    public JenkinsUrlPolicy(
            @Value("${xamops.cicd.jenkins.allowed-private-hosts:}") String allowedPrivateHosts,
            @Value("${xamops.cicd.jenkins.allowed-http-hosts:}") String allowedHttpHosts) {
        this(allowedPrivateHosts, allowedHttpHosts, JenkinsUrlPolicy::resolveHost);
    }

    /** Package-private for deterministic DNS tests. */
    JenkinsUrlPolicy(String allowedPrivateHosts, String allowedHttpHosts,
            Function<String, List<InetAddress>> resolver) {
        this.allowedPrivateHosts = parseHosts(allowedPrivateHosts);
        this.allowedHttpHosts = parseHosts(allowedHttpHosts);
        this.resolver = resolver;
    }

    /** Validates syntax and DNS, then returns a canonical base URL without a trailing slash. */
    public URI validateAndNormalize(String rawUrl) {
        URI normalized = validateSyntaxAndNormalize(rawUrl);
        resolveAllowed(normalized.getHost());
        return normalized;
    }

    /**
     * Validates URL structure without resolving DNS. The guarded HTTP client's DNS resolver calls
     * {@link #resolveAllowed(String)}, so the address checked is the address actually connected to.
     */
    public URI validateSyntaxAndNormalize(String rawUrl) {
        String value = rawUrl == null ? "" : rawUrl.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Jenkins URL is required.");
        }
        if (value.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException("Jenkins URL is too long.");
        }

        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Jenkins URL is not valid.");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new IllegalArgumentException("Jenkins URL must use HTTPS.");
        }
        if (uri.getUserInfo() != null || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("Jenkins URL must contain a valid hostname and no embedded credentials.");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Jenkins URL cannot contain a query string or fragment.");
        }
        if (uri.getPort() == 0 || uri.getPort() < -1 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Jenkins URL contains an invalid port.");
        }

        String host = normalizeHost(uri.getHost());
        if ("http".equals(scheme) && !allowedHttpHosts.contains(host)) {
            throw new IllegalArgumentException(
                    "Jenkins URL must use HTTPS. An administrator can explicitly approve a legacy HTTP host.");
        }

        String path = uri.normalize().getPath();
        if (path == null || "/".equals(path)) {
            path = "";
        } else {
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
        }

        try {
            return new URI(scheme, null, host, uri.getPort(), path, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Jenkins URL is not valid.");
        }
    }

    /**
     * Resolves a host once and returns only addresses permitted for the connection. Apache's DNS
     * resolver uses this result directly, preventing a second lookup from rebinding to an internal
     * address.
     */
    public List<InetAddress> resolveAllowed(String rawHost) {
        String host = normalizeHost(rawHost);
        List<InetAddress> addresses = resolver.apply(host);
        if (addresses == null || addresses.isEmpty()) {
            throw new IllegalArgumentException("Jenkins hostname could not be resolved.");
        }

        boolean privateHostApproved = allowedPrivateHosts.contains(host);
        for (InetAddress address : addresses) {
            if (isAlwaysBlocked(address)) {
                throw new IllegalArgumentException("Jenkins URL points to a blocked internal or metadata address.");
            }
            if (isPrivate(address) && !privateHostApproved) {
                throw new IllegalArgumentException(
                        "Jenkins URL resolves to a private address that has not been approved by an administrator.");
            }
        }
        return List.copyOf(addresses);
    }

    private static List<InetAddress> resolveHost(String host) {
        try {
            return List.of(InetAddress.getAllByName(host));
        } catch (UnknownHostException e) {
            return Collections.emptyList();
        }
    }

    private static Set<String> parseHosts(String csv) {
        if (csv == null || csv.isBlank()) {
            return Collections.emptySet();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(JenkinsUrlPolicy::normalizeHost)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String normalizeHost(String host) {
        String value = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static boolean isPrivate(InetAddress address) {
        if (address.isSiteLocalAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (!(address instanceof Inet4Address) && bytes.length == 16) {
            int first = bytes[0] & 0xff;
            return (first & 0xfe) == 0xfc; // fc00::/7 unique-local addresses
        }
        return false;
    }

    private static boolean isAlwaysBlocked(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 16 && isAwsIpv6Metadata(bytes)) {
            return true;
        }
        if (address instanceof Inet4Address) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            int third = bytes[2] & 0xff;
            return first == 0
                    || (first == 100 && second >= 64 && second <= 127) // CGNAT; includes metadata on some clouds
                    || (first == 192 && second == 0 && third == 0)    // IETF protocol assignments
                    || (first == 198 && (second == 18 || second == 19)) // benchmark network
                    || first >= 240;                                  // reserved and broadcast
        }
        return false;
    }

    private static boolean isAwsIpv6Metadata(byte[] bytes) {
        byte[] metadata = new byte[] {
                (byte) 0xfd, 0x00, 0x0e, (byte) 0xc2,
                0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x02, 0x54
        };
        return Arrays.equals(bytes, metadata); // fd00:ec2::254
    }
}

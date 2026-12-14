package com.xammer.cloud.service;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JenkinsUrlPolicyTest {

    private static InetAddress ip(String value) {
        try {
            return InetAddress.getByName(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void canonicalizesAPublicHttpsBaseUrl() {
        JenkinsUrlPolicy policy = new JenkinsUrlPolicy("", "",
                host -> List.of(ip("93.184.216.34")));

        URI result = policy.validateAndNormalize("  https://JENKINS.example.com:8443/team/  ");

        assertEquals("https://jenkins.example.com:8443/team", result.toASCIIString());
    }

    @Test
    void rejectsTheProbeShapesSeenInTheSchedulerLogsBeforeDns() {
        AtomicInteger lookups = new AtomicInteger();
        JenkinsUrlPolicy policy = new JenkinsUrlPolicy("", "", host -> {
            lookups.incrementAndGet();
            return List.of(ip("93.184.216.34"));
        });

        List<String> probes = List.of(
                "http://xamops-service:8081/actuator/env?x=",
                "https://172.17.0.1:2375/?x=",
                "https://user:password@jenkins.example.com",
                "file:///etc/passwd");

        for (String probe : probes) {
            assertThrows(IllegalArgumentException.class, () -> policy.validateAndNormalize(probe), probe);
        }
        assertEquals(0, lookups.get(), "syntax failures must not perform DNS lookups");
    }

    @Test
    void blocksMetadataAndLoopbackEvenWhenExplicitlyListed() {
        JenkinsUrlPolicy metadata = new JenkinsUrlPolicy(
                "169.254.170.23", "169.254.170.23",
                host -> List.of(ip("169.254.170.23")));
        JenkinsUrlPolicy loopback = new JenkinsUrlPolicy(
                "jenkins.local", "", host -> List.of(ip("127.0.0.1")));
        JenkinsUrlPolicy ipv6Metadata = new JenkinsUrlPolicy(
                "fd00:ec2::254", "", host -> List.of(ip("fd00:ec2::254")));

        IllegalArgumentException metadataFailure = assertThrows(IllegalArgumentException.class,
                () -> metadata.validateAndNormalize("http://169.254.170.23/v1/credentials"));
        assertTrue(metadataFailure.getMessage().contains("blocked"));
        assertThrows(IllegalArgumentException.class,
                () -> loopback.validateAndNormalize("https://jenkins.local"));
        assertThrows(IllegalArgumentException.class,
                () -> ipv6Metadata.resolveAllowed("fd00:ec2::254"));
    }

    @Test
    void privateJenkinsRequiresAnExactApprovedHostname() {
        JenkinsUrlPolicy denied = new JenkinsUrlPolicy("", "",
                host -> List.of(ip("10.1.2.3")));
        JenkinsUrlPolicy allowed = new JenkinsUrlPolicy("jenkins.corp.example", "",
                host -> List.of(ip("10.1.2.3")));

        assertThrows(IllegalArgumentException.class,
                () -> denied.validateAndNormalize("https://jenkins.corp.example"));
        assertEquals("https://jenkins.corp.example",
                allowed.validateAndNormalize("https://jenkins.corp.example").toASCIIString());
    }

    @Test
    void legacyHttpRequiresAnExactHttpApprovalAsWellAsPrivateApproval() {
        JenkinsUrlPolicy onlyPrivateApproved = new JenkinsUrlPolicy("jenkins.corp.example", "",
                host -> List.of(ip("10.1.2.3")));
        JenkinsUrlPolicy fullyApproved = new JenkinsUrlPolicy(
                "jenkins.corp.example", "jenkins.corp.example",
                host -> List.of(ip("10.1.2.3")));

        assertThrows(IllegalArgumentException.class,
                () -> onlyPrivateApproved.validateAndNormalize("http://jenkins.corp.example:8080"));
        assertEquals("http://jenkins.corp.example:8080",
                fullyApproved.validateAndNormalize("http://jenkins.corp.example:8080").toASCIIString());
    }

    @Test
    void everyDnsAnswerIsCheckedOnEveryResolution() {
        AtomicInteger calls = new AtomicInteger();
        JenkinsUrlPolicy policy = new JenkinsUrlPolicy("", "", host ->
                calls.incrementAndGet() == 1
                        ? List.of(ip("93.184.216.34"))
                        : List.of(ip("10.0.0.8")));

        assertEquals(1, policy.resolveAllowed("jenkins.example.com").size());
        assertThrows(IllegalArgumentException.class,
                () -> policy.resolveAllowed("jenkins.example.com"));
        assertEquals(2, calls.get());
    }
}

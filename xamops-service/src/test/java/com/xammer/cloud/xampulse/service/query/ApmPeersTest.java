package com.xammer.cloud.xampulse.service.query;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApmPeersTest {

    @Test
    void hostDaemonsAndAgentsAreSystemProcessesAndAppsAreNot() {
        // What Beyla reported on UAT besides the apps.
        for (String s : new String[] {"dockerd", "containerd", "chronyd", "ssm-agent-worker", "upwind-agent", "upwind-agent-hostconfig",
                "xampulse-otelcol", "xampulse-agent", "Runner.Listener", "containerd-shim-runc-v2"}) {
            assertTrue(ApmPeers.isSystem(s), s);
        }
        for (String s : new String[] {"xamops-service", "billops-service", "postgres", "redis-uat", "api-gateway", "frontend-app",
                "service-registry", "media-ops-service", "xamops-forecast-uat", "aws-cost-service", "dd-orders"}) {
            assertFalse(ApmPeers.isSystem(s), s);
        }
        assertFalse(ApmPeers.isSystem(null));
    }

    @Test
    void callsToItselfAreLoopback() {
        assertTrue(ApmPeers.isLoopback("127.0.0.1"));
        assertTrue(ApmPeers.isLoopback("127.0.0.53"));
        assertTrue(ApmPeers.isLoopback("localhost"));
        assertTrue(ApmPeers.isLoopback("::1"));
        assertFalse(ApmPeers.isLoopback("127.example.com"));
        assertFalse(ApmPeers.isLoopback("10.30.21.26"));
        assertFalse(ApmPeers.isLoopback(""));
    }

    @Test
    void whereAnAddressIsSameHostTheAccountsNetworkOrTheInternet() {
        // Loopback, with or without a port, as the map's loopback ports carry it.
        assertEquals(ApmPeers.SAME_HOST, ApmPeers.placeOf("127.0.0.1:3000"));
        assertEquals(ApmPeers.SAME_HOST, ApmPeers.placeOf("localhost"));
        assertEquals(ApmPeers.SAME_HOST, ApmPeers.placeOf("[::1]:8080"));
        // Private addresses and names that only resolve inside a network.
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("10.1.10.136"));
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("10.1.10.136:8080"));
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("172.17.0.1"));
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("fd00::1"));
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("managed-json"), "a container or compose name");
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("ip-10-1-10-136.ap-south-1.compute.internal"));
        assertEquals(ApmPeers.NETWORK, ApmPeers.placeOf("redis.default.svc"));
        // Everything else is on the internet.
        assertEquals(ApmPeers.INTERNET, ApmPeers.placeOf("api.stripe.com"));
        assertEquals(ApmPeers.INTERNET, ApmPeers.placeOf("3.213.224.246"));
        assertEquals(ApmPeers.INTERNET, ApmPeers.placeOf("172.32.0.1"), "just past 172.16.0.0/12");
        assertEquals(ApmPeers.INTERNET, ApmPeers.placeOf("2603:1030:7::1"));
        assertEquals("10.1.2.3", ApmPeers.hostOf("10.1.2.3:443"));
        assertEquals("fd00::1", ApmPeers.hostOf("[fd00::1]:443"));
        assertEquals("2603:1030:7::1", ApmPeers.hostOf("2603:1030:7::1"), "an IPv6 address is not an address with a port");
    }

    @Test
    void anAzureApiBehindABareIpIsRecognisedByItsPaths() {
        // What xamops-service called on 4.150.240.10 on UAT.
        assertEquals("Azure Resource Manager", ApmPeers.recognizeApi(java.util.List.of(
                "/subscriptions/904f8213-cabb-4591-b6e4-2cb80ac93158/providers/Microsoft.Security/assessments",
                "/subscriptions/904f8213-cabb-4591-b6e4-2cb80ac93158/providers/Microsoft.CostManagement/query")));
        assertEquals("Azure Resource Manager", ApmPeers.recognizeApi(java.util.List.of("GET /subscriptions/{id}/providers/Microsoft.Web/sites")));
        assertNull(ApmPeers.recognizeApi(java.util.List.of("/v1/organizations/org_Zwq0e1xF9Au4AF0Q/threat-detections")));
        assertNull(ApmPeers.recognizeApi(java.util.List.of("/subscriptions/mine", "/other", "/more")));
        assertTrue(ApmPeers.isIp("4.150.240.10"));
        assertFalse(ApmPeers.isIp("management.azure.com"));
    }

    @Test
    void awsEndpointsAreTheirServiceAndRegion() {
        // Endpoints xamops-service called on UAT.
        assertEquals(new ApmPeers.AwsApi("ec2", "ap-south-1"), ApmPeers.awsApi("ec2.ap-south-1.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("pricing", "us-east-1"), ApmPeers.awsApi("api.pricing.us-east-1.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("elasticloadbalancing", "ap-northeast-3"), ApmPeers.awsApi("elasticloadbalancing.ap-northeast-3.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("s3", "global"), ApmPeers.awsApi("xamops-openobserve-logs-uat.s3.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("s3", "eu-west-1"), ApmPeers.awsApi("my-bucket.s3.eu-west-1.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("sts", "global"), ApmPeers.awsApi("sts.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("ec2", "us-gov-west-1"), ApmPeers.awsApi("ec2.us-gov-west-1.amazonaws.com"));
        assertEquals(new ApmPeers.AwsApi("ec2", "cn-north-1"), ApmPeers.awsApi("ec2.cn-north-1.amazonaws.com.cn"));
        assertEquals(new ApmPeers.AwsApi("ec2", "us-east-1"), ApmPeers.awsApi("ec2.us-east-1.api.aws"));
        assertEquals(new ApmPeers.AwsApi("instance metadata", "this instance"), ApmPeers.awsApi("169.254.169.254")); // billops' credentials
        assertEquals(new ApmPeers.AwsApi("time sync", "this instance"), ApmPeers.awsApi("169.254.169.123"));
        assertNull(ApmPeers.awsApi("169.254.1.1"));
        assertNull(ApmPeers.awsApi("api.stripe.com"));
        assertNull(ApmPeers.awsApi("amazonaws.com.evil.example"));
        assertNull(ApmPeers.awsApi(null));
    }

    @Test
    void ipv6IsAnAddressAndEc2HostNamesNameNothing() {
        assertTrue(ApmPeers.isIp("2603:1030:7::1"));
        assertTrue(ApmPeers.isIp("::ffff:4.150.240.10"));
        assertFalse(ApmPeers.isIp("localhost:8888"));
        assertFalse(ApmPeers.isIp("api.upwind.io"));
        assertTrue(ApmPeers.restatesAddress("ip-10-30-21-26.ap-south-1.compute.internal", "10.30.21.26"));
        assertTrue(ApmPeers.restatesAddress("ec2-3-1-2-3.ap-south-1.compute.amazonaws.com", "3.1.2.3"));
        assertFalse(ApmPeers.restatesAddress("api.upwind.io", "3.213.224.246"));
        assertFalse(ApmPeers.restatesAddress("ip-10-30-21-26.ap-south-1.compute.internal", "10.30.21.229"));
    }
}

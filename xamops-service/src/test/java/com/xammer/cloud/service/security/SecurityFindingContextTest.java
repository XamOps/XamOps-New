package com.xammer.cloud.service.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class SecurityFindingContextTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String s) {
        try {
            return mapper.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void guardDutyGivesInstancePrincipalAndRemoteIp() {
        SecurityFindingContext.Context c = SecurityFindingContext.fromGuardDuty(json("{"
                + "\"resource\":{\"instanceDetails\":{\"instanceId\":\"i-0abc1234def567890\"},"
                + "\"accessKeyDetails\":{\"userName\":\"deploy-bot\",\"principalId\":\"AIDAEXAMPLE\",\"accessKeyId\":\"AKIAEXAMPLE\"}},"
                + "\"service\":{\"action\":{\"networkConnectionAction\":{\"remoteIpDetails\":{\"ipAddressV4\":\"198.51.100.7\"}}}}}"));
        assertEquals("i-0abc1234def567890", c.instanceId());
        assertEquals("deploy-bot", c.principal());
        assertEquals("198.51.100.7", c.sourceIp());
    }

    @Test
    void guardDutyFallsBackToPrincipalIdAndReadsEveryActionKind() {
        assertEquals("AIDAEXAMPLE", SecurityFindingContext.fromGuardDuty(json(
                "{\"resource\":{\"accessKeyDetails\":{\"userName\":\"\",\"principalId\":\"AIDAEXAMPLE\"}}}")).principal());
        assertEquals("203.0.113.1", SecurityFindingContext.fromGuardDuty(json(
                "{\"service\":{\"action\":{\"awsApiCallAction\":{\"remoteIpDetails\":{\"ipAddressV4\":\"203.0.113.1\"}}}}}")).sourceIp());
        assertEquals("203.0.113.2", SecurityFindingContext.fromGuardDuty(json(
                "{\"service\":{\"action\":{\"portProbeAction\":{\"portProbeDetails\":[{\"remoteIpDetails\":{\"ipAddressV4\":\"203.0.113.2\"}}]}}}}")).sourceIp());
        assertEquals("203.0.113.3", SecurityFindingContext.fromGuardDuty(json(
                "{\"service\":{\"action\":{\"dnsRequestAction\":{\"remoteIpDetails\":{\"ipAddressV4\":\"203.0.113.3\"}}}}}")).sourceIp());
    }

    @Test
    void securityHubReadsInstanceArnIamResourceAndNetworkSource() {
        SecurityFindingContext.Context c = SecurityFindingContext.fromSecurityHub(json("{\"Resources\":["
                + "{\"Type\":\"AwsS3Bucket\",\"Id\":\"arn:aws:s3:::b\"},"
                + "{\"Type\":\"AwsEc2Instance\",\"Id\":\"arn:aws:ec2:us-east-1:123456789012:instance/i-0123456789abcdef0\"},"
                + "{\"Type\":\"AwsIamRole\",\"Id\":\"arn:aws:iam::123456789012:role/app\"}],"
                + "\"Network\":{\"SourceIpV4\":\"192.0.2.10\"}}"));
        assertEquals("i-0123456789abcdef0", c.instanceId());
        assertEquals("arn:aws:iam::123456789012:role/app", c.principal());
        assertEquals("192.0.2.10", c.sourceIp());
    }

    @Test
    void detectorPrefersTheActorArnAndReadsTheSourceAddress() {
        SecurityFindingContext.Context c = SecurityFindingContext.fromDetector(json(
                "{\"actor\":{\"arn\":\"arn:aws:iam::123456789012:user/arjun\",\"userName\":\"arjun\"},\"sourceIPAddress\":\"192.0.2.44\"}"));
        assertNull(c.instanceId());
        assertEquals("arn:aws:iam::123456789012:user/arjun", c.principal());
        assertEquals("192.0.2.44", c.sourceIp());
        assertEquals("arjun", SecurityFindingContext.fromDetector(json("{\"actor\":{\"userName\":\"arjun\"}}")).principal());
    }

    @Test
    void instanceFromResourceAcceptsBareIdsAndInstanceArnsOnly() {
        assertEquals("i-0123abcd", SecurityFindingContext.instanceFromResource("i-0123abcd"));
        assertEquals("i-0123456789abcdef0", SecurityFindingContext.instanceFromResource(
                "arn:aws:ec2:eu-west-1:123456789012:instance/i-0123456789abcdef0"));
        assertNull(SecurityFindingContext.instanceFromResource("i-abc"));
        assertNull(SecurityFindingContext.instanceFromResource("arn:aws:s3:::bucket"));
        assertNull(SecurityFindingContext.instanceFromResource(null));
    }

    @Test
    void missingOrMalformedInputIsEmptyAndLongValuesAreClipped() {
        assertSame(SecurityFindingContext.Context.EMPTY, SecurityFindingContext.fromGuardDuty(null));
        assertSame(SecurityFindingContext.Context.EMPTY, SecurityFindingContext.fromSecurityHub(json("[]")));
        assertSame(SecurityFindingContext.Context.EMPTY, SecurityFindingContext.fromDetector(json("{\"actor\":{\"arn\":null}}")));
        SecurityFindingContext.Context c = SecurityFindingContext.fromDetector(json(
                "{\"actor\":{\"arn\":\"" + "a".repeat(2000) + "\"},\"sourceIPAddress\":\"" + "1".repeat(100) + "\"}"));
        assertEquals(SecurityFindingContext.PRINCIPAL_MAX, c.principal().length());
        assertEquals(SecurityFindingContext.SOURCE_IP_MAX, c.sourceIp().length());
    }
}

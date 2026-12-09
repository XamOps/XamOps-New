package com.xammer.cloud.onboarding;

import com.xammer.cloud.controller.AgentConnectController;
import com.xammer.cloud.domain.KubernetesClusterConfig;
import com.xammer.cloud.dto.agent.AgentPrincipal;
import com.xammer.cloud.repository.KubernetesClusterConfigRepository;
import com.xammer.cloud.security.ConnectRateLimiter;
import com.xammer.cloud.service.AgentIngestService;
import com.xammer.cloud.service.onboarding.ConnectExchangeService;
import com.xammer.cloud.service.onboarding.OnboardingAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code POST /api/v1/agent/connect/report} (design §4.3). The installer reports the AWS account
 * number from {@code aws sts}; {@code config.cloudAccountId} is the cloud_accounts primary key. The
 * row is found by the key that authenticated, so the two are never confused.
 */
class AgentConnectReportTest {

    private static final String DATA_KEY = "xamops_DATA_KEY_VALUE_1234567890";
    private static final String AWS_NUMBER = "123456789012";
    private static final String READ_ROLE =
            "arn:aws:iam::123456789012:role/xamops/xamops-cluster-nk8-prod-ReadRolePodId-AbC123";

    private KubernetesClusterConfigRepository configRepo;
    private AgentIngestService ingest;
    private AgentConnectController controller;
    private KubernetesClusterConfig config;

    @BeforeEach
    void setUp() {
        configRepo = mock(KubernetesClusterConfigRepository.class);
        ingest = mock(AgentIngestService.class);
        ConnectRateLimiter limiter = mock(ConnectRateLimiter.class);
        when(limiter.allow(anyString())).thenReturn(true);
        controller = new AgentConnectController(limiter, mock(ConnectExchangeService.class), ingest,
                configRepo, mock(OnboardingAuditService.class));

        config = new KubernetesClusterConfig();
        config.setId(100L);
        config.setCloudAccountId(7L); // the PK, unlike the AWS number the installer sends
        config.setClusterName("nk8-prod");
        when(ingest.authenticate(any(), any()))
                .thenReturn(AgentPrincipal.cluster(AWS_NUMBER, "nk8-prod", AgentPrincipal.AgentRole.DATA));
        when(ingest.checkOwnership(any(), any(), any())).thenReturn(null);
    }

    private Map<String, Object> body(String cluster, Map<String, Object> iam) {
        Map<String, Object> b = new HashMap<>();
        b.put("clusterName", cluster);
        b.put("cloudAccountId", AWS_NUMBER);
        b.put("phase", "READ_ONLY");
        b.put("result", "SUCCEEDED");
        if (iam != null) {
            b.put("iam", iam);
        }
        return b;
    }

    private ResponseEntity<?> report(Map<String, Object> body) {
        return controller.report("Bearer " + DATA_KEY, body, new MockHttpServletRequest());
    }

    @Test
    void dataKeyReport_findsTheClusterByItsKey_andStoresTheReadRole() {
        when(configRepo.findByAgentApiKey(DATA_KEY)).thenReturn(Optional.of(config));

        ResponseEntity<?> resp = report(body("nk8-prod", Map.of(
                "stackName", "xamops-cluster-nk8-prod", "identityMode", "PodIdentity", "readRoleArn", READ_ROLE)));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(config.getReadRoleArn()).isEqualTo(READ_ROLE);
        assertThat(config.getIamStackName()).isEqualTo("xamops-cluster-nk8-prod");
        assertThat(config.getIdentityMode()).isEqualTo("PodIdentity");
        verify(configRepo).save(config);
        // The old lookup treated the AWS number as the PK; it must not be what finds the row.
        verify(configRepo, never()).findByCloudAccountIdAndClusterName(any(), any());
    }

    @Test
    void reportForAnotherClusterThanTheKeys_is404_andStoresNothing() {
        when(configRepo.findByAgentApiKey(DATA_KEY)).thenReturn(Optional.of(config));

        ResponseEntity<?> resp = report(body("other-cluster", Map.of("readRoleArn", READ_ROLE)));

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
        assertThat(config.getReadRoleArn()).isNull();
    }

    @Test
    void writeRoleOnADataKey_is400() {
        when(configRepo.findByAgentApiKey(DATA_KEY)).thenReturn(Optional.of(config));

        ResponseEntity<?> resp = report(body("nk8-prod", Map.of(
                "writeRoleArn", "arn:aws:iam::123456789012:role/xamops/xamops-cluster-nk8-prod-WriteRole-X")));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(config.getWriteRoleArn()).isNull();
    }

    @Test
    void automationKeyReport_looksUpTheAutomationKey() {
        when(ingest.authenticate(any(), any()))
                .thenReturn(AgentPrincipal.cluster(AWS_NUMBER, "nk8-prod", AgentPrincipal.AgentRole.AUTOMATION));
        when(configRepo.findByAutomationAgentApiKey(DATA_KEY)).thenReturn(Optional.of(config));

        ResponseEntity<?> resp = report(body("nk8-prod", null));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        verify(configRepo, never()).findByAgentApiKey(anyString());
    }
}

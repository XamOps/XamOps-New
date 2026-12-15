package com.xammer.cloud.controller;

import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.dto.cicd.JenkinsJobDto;
import com.xammer.cloud.exception.JenkinsClientException;
import com.xammer.cloud.repository.JenkinsIntegrationConfigRepository;
import com.xammer.cloud.service.CicdConfigurationService;
import com.xammer.cloud.service.EncryptionService;
import com.xammer.cloud.service.JenkinsService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CicdJenkinsControllerTest {

    @Test
    void returnsHealthyJobsAndReportsBlockedLegacyConnectionsAsAPartialResult() {
        CicdConfigurationService configurationService = mock(CicdConfigurationService.class);
        JenkinsIntegrationConfigRepository repository = mock(JenkinsIntegrationConfigRepository.class);
        EncryptionService encryptionService = mock(EncryptionService.class);
        JenkinsService jenkinsService = mock(JenkinsService.class);

        User user = new User();
        user.setId(9L);
        user.setUsername("svc");
        when(configurationService.getCurrentUser()).thenReturn(Optional.of(user));

        JenkinsIntegrationConfig blocked = config(1L,
                "http://169.254.170.23/v1/credentials", user);
        JenkinsIntegrationConfig healthy = config(2L,
                "https://jenkins.example.com", user);
        when(repository.findByUserId(9L)).thenReturn(List.of(blocked, healthy));
        when(encryptionService.decrypt("encrypted")).thenReturn("token");
        when(jenkinsService.getJobs(blocked, "token")).thenThrow(new JenkinsClientException(
                JenkinsClientException.Reason.INVALID_CONFIGURATION,
                "Jenkins URL points to a blocked internal or metadata address."));

        JenkinsJobDto job = new JenkinsJobDto();
        job.setName("deploy");
        when(jenkinsService.getJobs(healthy, "token")).thenReturn(List.of(job));

        CicdController controller = new CicdController();
        ReflectionTestUtils.setField(controller, "configService", configurationService);
        ReflectionTestUtils.setField(controller, "jenkinsConfigRepository", repository);
        ReflectionTestUtils.setField(controller, "encryptionService", encryptionService);
        ReflectionTestUtils.setField(controller, "jenkinsService", jenkinsService);

        ResponseEntity<List<JenkinsJobDto>> response = controller.getJenkinsJobs();

        assertEquals(200, response.getStatusCode().value());
        assertEquals("true", response.getHeaders().getFirst("X-Jenkins-Error"));
        assertEquals("1", response.getHeaders().getFirst("X-Jenkins-Error-Count"));
        assertEquals("1", response.getHeaders().getFirst("X-Jenkins-Blocked-Count"));
        assertEquals("2", response.getHeaders().getFirst("X-Jenkins-Server-Count"));
        assertEquals(1, response.getBody().size());
        assertEquals(2L, response.getBody().getFirst().getConfigId());
    }

    private JenkinsIntegrationConfig config(Long id, String url, User user) {
        JenkinsIntegrationConfig config = new JenkinsIntegrationConfig(user, url, "svc", "encrypted");
        config.setId(id);
        return config;
    }
}

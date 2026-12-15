package com.xammer.cloud.service;

import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.dto.cicd.JenkinsConfigRequestDto;
import com.xammer.cloud.exception.JenkinsClientException;
import com.xammer.cloud.repository.JenkinsIntegrationConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CicdConfigurationServiceJenkinsTest {

    private final JenkinsIntegrationConfigRepository repository = mock(JenkinsIntegrationConfigRepository.class);
    private final EncryptionService encryptionService = mock(EncryptionService.class);
    private final JenkinsService jenkinsService = mock(JenkinsService.class);
    private CicdConfigurationService service;

    @BeforeEach
    void setUp() {
        service = spy(new CicdConfigurationService());
        ReflectionTestUtils.setField(service, "jenkinsConfigRepository", repository);
        ReflectionTestUtils.setField(service, "encryptionService", encryptionService);
        ReflectionTestUtils.setField(service, "jenkinsService", jenkinsService);

        User user = new User();
        user.setId(9L);
        user.setUsername("svc");
        doReturn(Optional.of(user)).when(service).getCurrentUser();
    }

    @Test
    void verifiesAndNormalizesAConnectionBeforeSavingIt() {
        JenkinsConfigRequestDto request = request(" https://JENKINS.example.com/ ", " svc ", "token");
        when(jenkinsService.verifyConnection(request.getJenkinsUrl(), "svc", "token"))
                .thenReturn("https://jenkins.example.com");
        when(encryptionService.encrypt("token")).thenReturn("encrypted");
        when(repository.save(any(JenkinsIntegrationConfig.class))).thenAnswer(invocation -> {
            JenkinsIntegrationConfig saved = invocation.getArgument(0);
            saved.setId(12L);
            return saved;
        });

        JenkinsIntegrationConfig saved = service.saveJenkinsConfig(request);

        assertEquals(12L, saved.getId());
        assertEquals("https://jenkins.example.com", saved.getJenkinsUrl());
        assertEquals("svc", saved.getUsername());
        assertEquals("encrypted", saved.getEncryptedApiToken());
        verify(jenkinsService).verifyConnection(request.getJenkinsUrl(), "svc", "token");
        verify(repository).save(any(JenkinsIntegrationConfig.class));
    }

    @Test
    void neverPersistsAConnectionThatFailsVerification() {
        JenkinsConfigRequestDto request = request("https://169.254.170.23", "svc", "token");
        when(jenkinsService.verifyConnection(request.getJenkinsUrl(), "svc", "token"))
                .thenThrow(new JenkinsClientException(
                        JenkinsClientException.Reason.INVALID_CONFIGURATION,
                        "Jenkins URL points to a blocked internal or metadata address."));

        assertThrows(JenkinsClientException.class, () -> service.saveJenkinsConfig(request));

        verify(encryptionService, never()).encrypt(any());
        verify(repository, never()).save(any());
    }

    private JenkinsConfigRequestDto request(String url, String username, String token) {
        JenkinsConfigRequestDto request = new JenkinsConfigRequestDto();
        request.setJenkinsUrl(url);
        request.setUsername(username);
        request.setApiToken(token);
        return request;
    }
}

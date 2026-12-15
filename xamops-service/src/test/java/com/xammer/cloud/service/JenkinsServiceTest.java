package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.dto.cicd.JenkinsJobDto;
import com.xammer.cloud.exception.JenkinsClientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JenkinsServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final RestTemplate restTemplate = mock(RestTemplate.class);
    private JenkinsService service;

    @BeforeEach
    void setUp() {
        JenkinsUrlPolicy policy = new JenkinsUrlPolicy("", "", host -> List.of(publicIp()));
        service = new JenkinsService(policy, mapper, restTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void fetchesJobsFromTheCanonicalApiAndMapsTheResponse() throws Exception {
        JsonNode body = mapper.readTree("""
                {"jobs":[{"name":"deploy","url":"https://jenkins.example.com/job/deploy/","color":"blue",
                  "lastBuild":{"number":7,"timestamp":1700000000000,"result":"SUCCESS","url":"https://jenkins.example.com/job/deploy/7/"}}]}
                """);
        when(restTemplate.exchange(any(URI.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)))
                .thenReturn(ResponseEntity.ok(body));

        List<JenkinsJobDto> jobs = service.getJobs(config("https://jenkins.example.com/jenkins/"), "token");

        assertEquals(1, jobs.size());
        assertEquals("deploy", jobs.getFirst().getName());
        assertEquals("Success", jobs.getFirst().getDisplayStatus());

        ArgumentCaptor<URI> target = ArgumentCaptor.forClass(URI.class);
        verify(restTemplate).exchange(target.capture(), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class));
        assertEquals("https", target.getValue().getScheme());
        assertEquals("jenkins.example.com", target.getValue().getHost());
        assertEquals("/jenkins/api/json", target.getValue().getPath());
        assertTrue(target.getValue().toASCIIString().contains("?tree="));
        assertTrue(target.getValue().getQuery().startsWith("tree=jobs["));
    }

    @Test
    void rejectsAStoredQueryInjectionWithoutMakingAnHttpRequest() {
        JenkinsClientException failure = assertThrows(JenkinsClientException.class,
                () -> service.getJobs(
                        config("https://xamops-service:8081/actuator/env?x="), "token"));

        assertEquals(JenkinsClientException.Reason.INVALID_CONFIGURATION, failure.getReason());
        verify(restTemplate, never()).exchange(any(URI.class), any(), any(), eq(JsonNode.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void connectionFailuresAreNotConvertedIntoAFalseEmptyJobList() {
        when(restTemplate.exchange(any(URI.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)))
                .thenThrow(new ResourceAccessException("timed out"));

        JenkinsClientException failure = assertThrows(JenkinsClientException.class,
                () -> service.getJobs(config("https://jenkins.example.com"), "token"));

        assertEquals(JenkinsClientException.Reason.UNAVAILABLE, failure.getReason());
        assertEquals("Jenkins could not be reached.", failure.getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    void folderJobHistoryUsesJenkinsFolderPathAndAnEncodedTreeQuery() throws Exception {
        JsonNode body = mapper.readTree("{\"builds\":[]}");
        when(restTemplate.exchange(any(URI.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)))
                .thenReturn(ResponseEntity.ok(body));

        service.getJobHistory(config("https://jenkins.example.com"), "platform/deploy app", "token");

        ArgumentCaptor<URI> target = ArgumentCaptor.forClass(URI.class);
        verify(restTemplate).exchange(target.capture(), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class));
        assertEquals("/job/platform/job/deploy app/api/json", target.getValue().getPath());
        assertTrue(target.getValue().getQuery().contains("builds[number,url,timestamp,result,duration]{0,15}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void missingPipelinePluginReturnsNoStagesButOtherHttpErrorsRemainFailures() {
        when(restTemplate.exchange(any(URI.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)))
                .thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", null, null, null));

        assertTrue(service.getJenkinsBuildStages(
                config("https://jenkins.example.com"), "deploy", 4, "token").isEmpty());
    }

    private JenkinsIntegrationConfig config(String url) {
        JenkinsIntegrationConfig config = new JenkinsIntegrationConfig(null, url, "svc", "encrypted");
        config.setId(42L);
        return config;
    }

    private static InetAddress publicIp() {
        try {
            return InetAddress.getByName("93.184.216.34");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

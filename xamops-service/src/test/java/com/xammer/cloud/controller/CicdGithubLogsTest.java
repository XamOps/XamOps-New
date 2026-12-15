package com.xammer.cloud.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.repository.GitHubIntegrationConfigRepository;
import com.xammer.cloud.repository.JenkinsIntegrationConfigRepository;
import com.xammer.cloud.service.CicdConfigurationService;
import com.xammer.cloud.service.CicdMetricsService;
import com.xammer.cloud.service.CicdSyncScheduler;
import com.xammer.cloud.service.EncryptionService;
import com.xammer.cloud.service.FailureAnalysisService;
import com.xammer.cloud.service.JenkinsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The page sends a workflow run id; GitHub serves logs per job. The logs and failure-analysis
 * endpoints resolve the run's jobs first.
 */
@DisplayName("GitHub logs for a run id")
class CicdGithubLogsTest {

    private final RestTemplate rest = mock(RestTemplate.class);
    private final CicdMetricsController controller;

    CicdGithubLogsTest() {
        RestTemplateBuilder builder = mock(RestTemplateBuilder.class);
        when(builder.build()).thenReturn(rest);
        controller = new CicdMetricsController(mock(CicdMetricsService.class), mock(CicdSyncScheduler.class),
                mock(CicdConfigurationService.class), mock(EncryptionService.class),
                mock(GitHubIntegrationConfigRepository.class), mock(JenkinsIntegrationConfigRepository.class),
                builder, mock(FailureAnalysisService.class), mock(JenkinsService.class));
    }

    @SuppressWarnings("unchecked")
    private void jobs(String json) throws Exception {
        JsonNode body = new ObjectMapper().readTree(json);
        when(rest.exchange(eq("https://api.github.com/repos/o/r/actions/runs/42/jobs?per_page=100"),
                eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)))
                .thenReturn(ResponseEntity.ok(body));
    }

    @SuppressWarnings("unchecked")
    private void jobLog(long jobId, String text) {
        when(rest.exchange(eq("https://api.github.com/repos/o/r/actions/jobs/" + jobId + "/logs"),
                eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok(text));
    }

    @Test
    @DisplayName("the run's jobs are listed and their logs joined under each job's name")
    void runIdResolvesJobs() throws Exception {
        jobs("{\"jobs\":[{\"id\":1,\"name\":\"build\",\"conclusion\":\"success\"},{\"id\":2,\"name\":\"test\",\"conclusion\":\"failure\"}]}");
        jobLog(1, "compiled");
        jobLog(2, "Error: 3 tests failed");

        String all = controller.githubLogs("o", "r", 42L, "pat", false);
        String failed = controller.githubLogs("o", "r", 42L, "pat", true);

        assertThat(all).contains("===== build =====").contains("compiled").contains("===== test =====");
        assertThat(failed).contains("Error: 3 tests failed").doesNotContain("compiled");
    }

    @Test
    @DisplayName("an id GitHub has no run for is treated as a job id, as before")
    @SuppressWarnings("unchecked")
    void fallsBackToJobId() {
        when(rest.exchange(eq("https://api.github.com/repos/o/r/actions/runs/42/jobs?per_page=100"),
                eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class)))
                .thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", null, null, null));
        jobLog(42, "job log");

        assertThat(controller.githubLogs("o", "r", 42L, "pat", false)).isEqualTo("job log");
    }
}

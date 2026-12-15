package com.xammer.cloud.controller;

import com.xammer.cloud.domain.GitHubIntegrationConfig;
import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.dto.cicd.CicdMetricsDto;
import com.xammer.cloud.dto.cicd.DiffSummaryDto;
import com.xammer.cloud.dto.cicd.FailureAnalysisDto;
import com.xammer.cloud.repository.GitHubIntegrationConfigRepository;
import com.xammer.cloud.repository.JenkinsIntegrationConfigRepository;
import com.xammer.cloud.service.CicdConfigurationService;
import com.xammer.cloud.service.CicdMetricsService;
import com.xammer.cloud.service.CicdSyncScheduler;
import com.xammer.cloud.service.EncryptionService;
import com.xammer.cloud.service.FailureAnalysisService;
import com.xammer.cloud.service.JenkinsService;
import com.xammer.cloud.exception.JenkinsClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.boot.restclient.RestTemplateBuilder;

import java.util.List;
import java.util.Optional;

@RestController
@RequestMapping({"/api/cicd", "/cicd"})
@CrossOrigin(origins = "*")
public class CicdMetricsController {

    private static final Logger logger = LoggerFactory.getLogger(CicdMetricsController.class);

    private final CicdMetricsService metricsService;
    private final CicdSyncScheduler syncScheduler;
    private final CicdConfigurationService configService;
    private final EncryptionService encryptionService;
    private final GitHubIntegrationConfigRepository githubConfigRepo;
    private final JenkinsIntegrationConfigRepository jenkinsConfigRepo;
    private final RestTemplate restTemplate;
    private final FailureAnalysisService failureAnalysisService;
    private final JenkinsService jenkinsService;

    public CicdMetricsController(CicdMetricsService metricsService,
                                  CicdSyncScheduler syncScheduler,
                                  CicdConfigurationService configService,
                                  EncryptionService encryptionService,
                                  GitHubIntegrationConfigRepository githubConfigRepo,
                                  JenkinsIntegrationConfigRepository jenkinsConfigRepo,
                                  RestTemplateBuilder restTemplateBuilder,
                                  FailureAnalysisService failureAnalysisService,
                                  JenkinsService jenkinsService) {
        this.metricsService = metricsService;
        this.syncScheduler = syncScheduler;
        this.configService = configService;
        this.encryptionService = encryptionService;
        this.githubConfigRepo = githubConfigRepo;
        this.jenkinsConfigRepo = jenkinsConfigRepo;
        this.restTemplate = restTemplateBuilder.build();
        this.failureAnalysisService = failureAnalysisService;
        this.jenkinsService = jenkinsService;
    }

    /** GET /api/cicd/github/metrics?days=7 */
    @GetMapping("/github/metrics")
    public ResponseEntity<CicdMetricsDto> getGithubMetrics(
            @RequestParam(defaultValue = "7") int days) {
        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        int clampedDays = Math.max(1, Math.min(days, 90));
        CicdMetricsDto metrics = metricsService.computeMetrics(userOpt.get().getId(), "GITHUB", clampedDays);
        return ResponseEntity.ok(metrics);
    }

    /** GET /api/cicd/jenkins/metrics?days=7 */
    @GetMapping("/jenkins/metrics")
    public ResponseEntity<CicdMetricsDto> getJenkinsMetrics(
            @RequestParam(defaultValue = "7") int days) {
        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        int clampedDays = Math.max(1, Math.min(days, 90));
        CicdMetricsDto metrics = metricsService.computeMetrics(userOpt.get().getId(), "JENKINS", clampedDays);
        return ResponseEntity.ok(metrics);
    }

    /** GET /api/cicd/github/runs/{owner}/{repo}/{jobId}/logs */
    @GetMapping("/github/runs/{owner}/{repo}/{jobId}/logs")
    public ResponseEntity<String> getGithubJobLogs(
            @PathVariable String owner,
            @PathVariable String repo,
            @PathVariable Long jobId) {

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        Optional<GitHubIntegrationConfig> configOpt = configService.findConfigByRepo(userOpt.get().getId(), owner, repo);
        if (configOpt.isEmpty()) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        String pat = encryptionService.decrypt(configOpt.get().getEncryptedPat());
        if (pat == null) return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        try {
            return ResponseEntity.ok(githubLogs(owner, repo, jobId, pat, false));
        } catch (Exception e) {
            logger.error("Failed to fetch GitHub job logs for {}/{}/{}: {}", owner, repo, jobId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Failed to fetch logs: " + e.getMessage());
        }
    }

    private HttpEntity<Void> githubEntity(String pat) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + pat);
        headers.set("Accept", "application/vnd.github.v3+json");
        return new HttpEntity<>(headers);
    }

    /**
     * Logs for the id the page sends, which is a workflow <em>run</em> id. GitHub serves logs per
     * <em>job</em> ({@code /actions/jobs/{jobId}/logs}), so passing the run id there returned a 404
     * and the log viewer and failure analysis never had anything to show. The run's jobs are listed
     * and their logs joined, each under its job name; {@code failedOnly} keeps only failed jobs when
     * there are any. When GitHub has no run with this id it is treated as a job id, as before.
     */
    String githubLogs(String owner, String repo, Long id, String pat, boolean failedOnly) {
        HttpEntity<Void> entity = githubEntity(pat);
        String base = "https://api.github.com/repos/" + owner + "/" + repo + "/actions";
        com.fasterxml.jackson.databind.JsonNode jobs;
        try {
            ResponseEntity<com.fasterxml.jackson.databind.JsonNode> resp = restTemplate.exchange(
                    base + "/runs/" + id + "/jobs?per_page=100", HttpMethod.GET, entity,
                    com.fasterxml.jackson.databind.JsonNode.class);
            jobs = resp.getBody() != null ? resp.getBody().path("jobs") : null;
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
            jobs = null;
        }
        if (jobs == null || !jobs.isArray() || jobs.isEmpty()) {
            ResponseEntity<String> resp = restTemplate.exchange(base + "/jobs/" + id + "/logs", HttpMethod.GET, entity, String.class);
            return resp.getBody() != null ? resp.getBody() : "";
        }

        List<com.fasterxml.jackson.databind.JsonNode> selected = new java.util.ArrayList<>();
        jobs.forEach(selected::add);
        if (failedOnly) {
            List<com.fasterxml.jackson.databind.JsonNode> failed = selected.stream()
                    .filter(j -> "failure".equalsIgnoreCase(j.path("conclusion").asText()))
                    .toList();
            if (!failed.isEmpty()) {
                selected = failed;
            }
        }
        StringBuilder out = new StringBuilder();
        for (com.fasterxml.jackson.databind.JsonNode job : selected) {
            long jobId = job.path("id").asLong();
            out.append("===== ").append(job.path("name").asText("job " + jobId)).append(" =====\n");
            try {
                ResponseEntity<String> resp = restTemplate.exchange(base + "/jobs/" + jobId + "/logs", HttpMethod.GET, entity, String.class);
                out.append(resp.getBody() != null ? resp.getBody() : "");
            } catch (Exception e) {
                // A job that never started has no logs; say so rather than dropping the job.
                out.append("(no logs available: ").append(e.getMessage()).append(")");
            }
            out.append("\n\n");
        }
        return out.toString();
    }

    /** GET /api/cicd/jenkins/jobs/{jobName}/{buildNumber}/logs */
    @GetMapping("/jenkins/jobs/{jobName}/{buildNumber}/logs")
    public ResponseEntity<String> getJenkinsBuildLogs(
            @PathVariable String jobName,
            @PathVariable int buildNumber,
            @RequestParam(required = false) Long configId) {

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        List<JenkinsIntegrationConfig> configs = jenkinsConfigRepo.findByUserId(userOpt.get().getId());
        // The server the job belongs to; the first one only when the caller does not say.
        Optional<JenkinsIntegrationConfig> configOpt = configId == null
                ? configs.stream().findFirst()
                : configs.stream().filter(c -> configId.equals(c.getId())).findFirst();
        if (configOpt.isEmpty()) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        JenkinsIntegrationConfig config = configOpt.get();
        String token = encryptionService.decrypt(config.getEncryptedApiToken());
        if (token == null) return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        try {
            return ResponseEntity.ok(jenkinsService.getBuildLog(config, jobName, buildNumber, token));
        } catch (JenkinsClientException e) {
            HttpStatus status = e.isBlockedConfiguration()
                    ? HttpStatus.UNPROCESSABLE_ENTITY
                    : HttpStatus.BAD_GATEWAY;
            return ResponseEntity.status(status).body(e.getMessage());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    @GetMapping("/github/runs/{owner}/{repo}/{jobId}/failure-analysis")
    public ResponseEntity<FailureAnalysisDto> getGithubFailureAnalysis(
            @PathVariable String owner,
            @PathVariable String repo,
            @PathVariable Long jobId) {

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        Optional<GitHubIntegrationConfig> configOpt = configService.findConfigByRepo(userOpt.get().getId(), owner, repo);
        if (configOpt.isEmpty()) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        String pat = encryptionService.decrypt(configOpt.get().getEncryptedPat());
        if (pat == null) return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        try {
            // The failed jobs' logs, which is where the error lines are.
            String rawLog = githubLogs(owner, repo, jobId, pat, true);
            return ResponseEntity.ok(failureAnalysisService.parseLog(rawLog));
        } catch (Exception e) {
            logger.error("Failed to fetch/parse logs for job {}: {}", jobId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    @GetMapping("/github/runs/{owner}/{repo}/{runId}/diff-summary")
    public ResponseEntity<DiffSummaryDto> getGithubDiffSummary(
            @PathVariable String owner,
            @PathVariable String repo,
            @PathVariable Long runId) {

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        Optional<GitHubIntegrationConfig> configOpt = configService.findConfigByRepo(userOpt.get().getId(), owner, repo);
        if (configOpt.isEmpty()) return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        String pat = encryptionService.decrypt(configOpt.get().getEncryptedPat());
        if (pat == null) return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("Authorization", "Bearer " + pat);
            headers.set("Accept", "application/vnd.github.v3+json");
            HttpEntity<Void> entity = new HttpEntity<>(headers);

            String runUrl = "https://api.github.com/repos/" + owner + "/" + repo + "/actions/runs/" + runId;
            ResponseEntity<com.fasterxml.jackson.databind.JsonNode> runResp =
                    restTemplate.exchange(runUrl, HttpMethod.GET, entity, com.fasterxml.jackson.databind.JsonNode.class);
            String headSha = runResp.getBody() != null ? runResp.getBody().path("head_sha").asText() : null;
            String workflowName = runResp.getBody() != null ? runResp.getBody().path("name").asText() : null;

            if (headSha == null || headSha.isBlank()) {
                DiffSummaryDto empty = new DiffSummaryDto();
                empty.setNoPreviousSuccess(true);
                empty.setCommits(List.of());
                empty.setChangedFiles(List.of());
                return ResponseEntity.ok(empty);
            }

            return ResponseEntity.ok(failureAnalysisService.getDiffSummaryForGitHub(
                    userOpt.get().getId(), workflowName, owner, repo, headSha, pat));
        } catch (Exception e) {
            logger.error("Diff summary failed for run {}: {}", runId, e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /** POST /api/cicd/sync */
    @PostMapping("/sync")
    public ResponseEntity<Void> triggerSync() {
        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        try {
            syncScheduler.syncForUser(userOpt.get().getId());
            return ResponseEntity.ok().build();
        } catch (Exception e) {
            logger.error("On-demand sync failed for user {}: {}", userOpt.get().getId(), e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }
}

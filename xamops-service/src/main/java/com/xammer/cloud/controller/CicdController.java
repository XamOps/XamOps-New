package com.xammer.cloud.controller;

import com.xammer.cloud.domain.GitHubIntegrationConfig;
import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.domain.User;
import com.xammer.cloud.dto.cicd.GitHubWorkflowRunDto;
import com.xammer.cloud.dto.cicd.JenkinsJobDto;
import com.xammer.cloud.dto.cicd.PipelineStageDto;
import com.xammer.cloud.exception.JenkinsClientException;
import com.xammer.cloud.repository.GitHubIntegrationConfigRepository;
import com.xammer.cloud.repository.JenkinsIntegrationConfigRepository;
import com.xammer.cloud.repository.UserRepository;
import com.xammer.cloud.service.CicdConfigurationService;
import com.xammer.cloud.service.CicdStatusService;
import com.xammer.cloud.service.CicdStatusService.GitHubWorkflowRunsApiResponse;
import com.xammer.cloud.service.EncryptionService;
import com.xammer.cloud.service.JenkinsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@RestController
@RequestMapping({"/api/cicd", "/cicd"})
@CrossOrigin(origins = "*")
public class CicdController {

    private static final Logger logger = LoggerFactory.getLogger(CicdController.class);

    @Autowired
    private CicdStatusService cicdStatusService;

    @Autowired
    private CicdConfigurationService configService;

    @Autowired
    private EncryptionService encryptionService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private GitHubIntegrationConfigRepository gitHubIntegrationConfigRepository;

    @Autowired
    private JenkinsService jenkinsService;

    @Autowired
    private JenkinsIntegrationConfigRepository jenkinsConfigRepository;

    @Autowired
    private com.xammer.cloud.repository.CicdRunRecordRepository cicdRunRecordRepository;

    /**
     * Fetches the latest run for each GitHub workflow.
     */
    @GetMapping("/github/runs")
    public ResponseEntity<List<GitHubWorkflowRunDto>> getGithubActionsRunsForUser() {

        logger.info("Fetching latest run per workflow for current user's configurations.");

        List<GitHubIntegrationConfig> configs = configService.getGitHubConfigsForCurrentUser();
        if (configs.isEmpty()) {
            logger.info("No GitHub configurations found for the current user.");
            return ResponseEntity.ok(new ArrayList<>());
        }

        List<GitHubWorkflowRunDto> allRuns = new ArrayList<>();
        int authFailures = 0;
        int repoNotFound = 0;
        int fetchFailures = 0;   // throttles, outages, timeouts: neither auth nor a missing repo

        for (GitHubIntegrationConfig config : configs) {
            String decryptedPat = encryptionService.decrypt(config.getEncryptedPat());
            if (decryptedPat == null) {
                logger.error("Failed to decrypt PAT for config ID {}. Skipping repo {}/{}",
                        config.getId(), config.getGithubOwner(), config.getGithubRepo());
                authFailures++;
                continue;
            }

            try {
                List<GitHubWorkflowRunDto> runsForRepo = cicdStatusService.getLatestRunPerWorkflow(
                        config.getGithubOwner(),
                        config.getGithubRepo(),
                        decryptedPat);

                if (runsForRepo != null) {
                    allRuns.addAll(runsForRepo);
                }
            } catch (com.xammer.cloud.exception.GithubAuthException e) {
                logger.warn("GitHub token invalid for repo {}/{}: {}",
                        config.getGithubOwner(), config.getGithubRepo(), e.getMessage());
                authFailures++;
            } catch (com.xammer.cloud.exception.GithubRepoNotFoundException e) {
                logger.warn("GitHub repository not accessible {}/{}: {}",
                        config.getGithubOwner(), config.getGithubRepo(), e.getMessage());
                repoNotFound++;
            } catch (Exception e) {
                logger.error("Unexpected error fetching runs for repo {}/{}: {}",
                        config.getGithubOwner(), config.getGithubRepo(), e.getMessage(), e);
                fetchFailures++;
            }
        }

        allRuns.sort((r1, r2) -> {
            if (r1.getUpdatedAt() == null && r2.getUpdatedAt() == null)
                return 0;
            if (r1.getUpdatedAt() == null)
                return 1;
            if (r2.getUpdatedAt() == null)
                return -1;
            return r2.getUpdatedAt().compareTo(r1.getUpdatedAt()); // Descending
        });

        // Enrich with failure category and failed stage from DB
        for (GitHubWorkflowRunDto run : allRuns) {
            configs.stream()
                .filter(c -> run.getRepository() != null
                    && run.getRepository().getFullName() != null
                    && run.getRepository().getFullName().equals(c.getGithubOwner() + "/" + c.getGithubRepo()))
                .findFirst()
                .ifPresent(config -> {
                    cicdRunRecordRepository
                        .findByConfigIdAndProviderAndRunId(config.getId(), "GITHUB", String.valueOf(run.getId()))
                        .ifPresent(record -> {
                            run.setFailureCategory(record.getFailureCategory());
                            run.setFailedStage(record.getFailedStage());
                        });
                });
        }

        logger.info("Returning {} total GitHub workflow runs for the user ({} auth failure(s), {} repo(s) not found).",
                allRuns.size(), authFailures, repoNotFound);

        // Surface connection problems to the UI via response headers so the page can show a
        // helpful banner instead of a misleading empty state. Kept as HTTP 200 (not 401/404)
        // to avoid tripping the global session-expiry handler in the frontend api client.
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (authFailures > 0) {
            builder.header("X-Github-Auth-Error", "true");
            builder.header("X-Github-Auth-Failed-Count", String.valueOf(authFailures));
        }
        if (repoNotFound > 0) {
            builder.header("X-Github-Repo-Error", "true");
            builder.header("X-Github-Repo-Error-Count", String.valueOf(repoNotFound));
        }
        if (fetchFailures > 0) {
            builder.header("X-Github-Fetch-Error", "true");
            builder.header("X-Github-Fetch-Error-Count", String.valueOf(fetchFailures));
        }
        return builder.body(allRuns);
    }

    /**
     * Fetches run history for a specific GitHub workflow.
     */
    @GetMapping("/github/runs/{owner}/{repo}/{workflowId}")
    public ResponseEntity<List<GitHubWorkflowRunDto>> getWorkflowRunHistory(
            @PathVariable String owner,
            @PathVariable String repo,
            @PathVariable Long workflowId,
            @RequestParam(defaultValue = "15") int count) {

        logger.info("Fetching run history for {}/{}, workflow ID: {}", owner, repo, workflowId);
        int fetchCount = Math.max(1, Math.min(count, 50));

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        User user = userOpt.get();

        Optional<GitHubIntegrationConfig> configOpt = configService.findConfigByRepo(user.getId(), owner, repo);
        if (configOpt.isEmpty()) {
            logger.warn("No GitHub config found for user {} and repo {}/{}", user.getUsername(), owner, repo);
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        String decryptedPat = encryptionService.decrypt(configOpt.get().getEncryptedPat());
        if (decryptedPat == null) {
            logger.error("Failed to decrypt PAT for config ID {}.", configOpt.get().getId());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }

        List<GitHubWorkflowRunDto> runs = cicdStatusService.getRunsForWorkflow(
                owner, repo, workflowId, decryptedPat, fetchCount);

        return ResponseEntity.ok(runs);
    }

    /**
     * Specific workflow runs endpoint (Used internally or for specific detailed
     * views).
     */
    @GetMapping("/workflows/{owner}/{repo}/{workflowId}/runs")
    public ResponseEntity<GitHubWorkflowRunsApiResponse> getWorkflowRuns(
            @PathVariable String owner,
            @PathVariable String repo,
            @PathVariable String workflowId,
            Principal principal) {

        try {
            String username = principal.getName();
            User user = userRepository.findByUsername(username)
                    .orElseThrow(() -> new RuntimeException("User not found: " + username));

            GitHubIntegrationConfig config = configService.findConfigByRepo(user.getId(), owner, repo)
                    .orElseThrow(() -> new RuntimeException("GitHub config not found for " + owner + "/" + repo));

            String decryptedToken = encryptionService.decrypt(config.getEncryptedPat());
            if (decryptedToken == null) {
                logger.error("Failed to decrypt PAT for config ID {}", config.getId());
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(null);
            }

            GitHubWorkflowRunsApiResponse runs = cicdStatusService.getWorkflowRunsForWorkflow(
                    owner,
                    repo,
                    workflowId,
                    decryptedToken);

            return ResponseEntity.ok(runs);

        } catch (Exception e) {
            logger.error("Error fetching workflow runs for {}/{}/{}: {}", owner, repo, workflowId, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(null);
        }
    }

    /**
     * Fetches all configured Jenkins jobs (Dashboard view).
     */
    @GetMapping("/jenkins/jobs")
    @Transactional
    public ResponseEntity<List<JenkinsJobDto>> getJenkinsJobs() {
        Optional<User> currentUserOpt = configService.getCurrentUser();
        if (currentUserOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        User currentUser = currentUserOpt.get();

        List<JenkinsIntegrationConfig> configs = jenkinsConfigRepository.findByUserId(currentUser.getId());
        List<JenkinsJobDto> allJobs = new ArrayList<>();
        int failures = 0;
        int blocked = 0;

        for (JenkinsIntegrationConfig config : configs) {
            String decryptedToken = encryptionService.decrypt(config.getEncryptedApiToken());
            if (decryptedToken == null) {
                failures++;
                continue;
            }
            try {
                List<JenkinsJobDto> jobs = jenkinsService.getJobs(config, decryptedToken);
                jobs.forEach(job -> job.setConfigId(config.getId()));
                allJobs.addAll(jobs);
            } catch (JenkinsClientException e) {
                failures++;
                if (e.isBlockedConfiguration()) {
                    blocked++;
                }
                logger.debug("Jenkins config {} could not supply jobs: {}", config.getId(), e.getMessage());
            } catch (Exception e) {
                failures++;
                logger.error("Unexpected Jenkins jobs failure for config {}: {}", config.getId(), e.getMessage(), e);
            }
        }
        // Keep HTTP 200 so jobs from healthy servers remain usable. The headers let the page
        // distinguish a partial result from a real empty Jenkins account.
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (failures > 0) {
            builder.header("X-Jenkins-Error", "true");
            builder.header("X-Jenkins-Error-Count", String.valueOf(failures));
            builder.header("X-Jenkins-Server-Count", String.valueOf(configs.size()));
            builder.header("X-Jenkins-Blocked-Count", String.valueOf(blocked));
        }
        return builder.body(allJobs);
    }

    /**
     * The user's Jenkins connection to use: the one named by {@code configId}, or the first when
     * none is given (the behaviour before multi-server support). Empty when the id is not theirs.
     */
    private Optional<JenkinsIntegrationConfig> resolveJenkinsConfig(Long userId, Long configId) {
        List<JenkinsIntegrationConfig> configs = jenkinsConfigRepository.findByUserId(userId);
        if (configId == null) {
            return configs.stream().findFirst();
        }
        return configs.stream().filter(c -> configId.equals(c.getId())).findFirst();
    }

    // --- PIPELINE VISUALIZATION & HISTORY ENDPOINTS ---

    /**
     * Fetches stages/jobs for a specific GitHub Action run.
     */
    @GetMapping("/github/runs/{owner}/{repo}/{runId}/stages")
    public ResponseEntity<List<PipelineStageDto>> getGitHubRunStages(
            @PathVariable String owner,
            @PathVariable String repo,
            @PathVariable Long runId) {

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty())
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        Optional<GitHubIntegrationConfig> configOpt = configService.findConfigByRepo(userOpt.get().getId(), owner,
                repo);
        if (configOpt.isEmpty())
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        String decryptedPat = encryptionService.decrypt(configOpt.get().getEncryptedPat());
        if (decryptedPat == null)
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        return ResponseEntity.ok(cicdStatusService.getGitHubRunJobs(owner, repo, runId, decryptedPat));
    }

    /**
     * Fetches stages for a specific Jenkins build.
     */
    @GetMapping("/jenkins/jobs/{jobName}/{buildNumber}/stages")
    @Transactional
    public ResponseEntity<List<PipelineStageDto>> getJenkinsBuildStages(
            @PathVariable String jobName,
            @PathVariable int buildNumber,
            @RequestParam(required = false) Long configId) {

        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty())
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        Optional<JenkinsIntegrationConfig> configOpt = resolveJenkinsConfig(userOpt.get().getId(), configId);
        if (configOpt.isEmpty())
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        JenkinsIntegrationConfig config = configOpt.get();
        String decryptedToken = encryptionService.decrypt(config.getEncryptedApiToken());

        if (decryptedToken == null)
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        try {
            return ResponseEntity.ok(
                    jenkinsService.getJenkinsBuildStages(config, jobName, buildNumber, decryptedToken));
        } catch (JenkinsClientException e) {
            return ResponseEntity.status(jenkinsFailureStatus(e))
                    .header("X-Jenkins-Error", e.getMessage())
                    .build();
        }
    }

    /**
     * Fetches build history for a specific Jenkins job.
     */
    @GetMapping("/jenkins/jobs/{jobName}/builds")
    @Transactional
    public ResponseEntity<List<GitHubWorkflowRunDto>> getJenkinsJobHistory(
            @PathVariable String jobName,
            @RequestParam(required = false) Long configId) {
        Optional<User> userOpt = configService.getCurrentUser();
        if (userOpt.isEmpty())
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        Optional<JenkinsIntegrationConfig> configOpt = resolveJenkinsConfig(userOpt.get().getId(), configId);
        if (configOpt.isEmpty())
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();

        JenkinsIntegrationConfig config = configOpt.get();
        String decryptedToken = encryptionService.decrypt(config.getEncryptedApiToken());

        if (decryptedToken == null)
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();

        try {
            List<GitHubWorkflowRunDto> history = jenkinsService.getJobHistory(config, jobName, decryptedToken);
            return ResponseEntity.ok(history);
        } catch (JenkinsClientException e) {
            return ResponseEntity.status(jenkinsFailureStatus(e))
                    .header("X-Jenkins-Error", e.getMessage())
                    .build();
        }
    }

    private HttpStatus jenkinsFailureStatus(JenkinsClientException failure) {
        return failure.isBlockedConfiguration() ? HttpStatus.UNPROCESSABLE_ENTITY : HttpStatus.BAD_GATEWAY;
    }
}

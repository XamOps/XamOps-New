package com.xammer.cloud.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.domain.JenkinsIntegrationConfig;
import com.xammer.cloud.dto.cicd.GitHubWorkflowRunDto;
import com.xammer.cloud.dto.cicd.JenkinsJobDto;
import com.xammer.cloud.dto.cicd.PipelineStageDto;
import com.xammer.cloud.exception.JenkinsClientException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class JenkinsService {

    private static final Timeout CONNECT_TIMEOUT = Timeout.ofSeconds(5);
    private static final Timeout RESPONSE_TIMEOUT = Timeout.ofSeconds(15);

    private final JenkinsUrlPolicy urlPolicy;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public JenkinsService(JenkinsUrlPolicy urlPolicy, ObjectMapper objectMapper) {
        this(urlPolicy, objectMapper, guardedRestTemplate(urlPolicy));
    }

    /** Package-private for unit tests. */
    JenkinsService(JenkinsUrlPolicy urlPolicy, ObjectMapper objectMapper, RestTemplate restTemplate) {
        this.urlPolicy = urlPolicy;
        this.objectMapper = objectMapper;
        this.restTemplate = restTemplate;
    }

    /**
     * Verifies a new connection before it is persisted and returns its canonical base URL.
     */
    public String verifyConnection(String rawUrl, String username, String apiToken) {
        URI normalized = validateBaseUrl(rawUrl);
        JenkinsIntegrationConfig probe = new JenkinsIntegrationConfig(null, normalized.toASCIIString(),
                requireUsername(username), "not-persisted");
        getJobs(probe, requireToken(apiToken));
        return normalized.toASCIIString();
    }

    /** Used by Account Management to identify legacy records that are now safely quarantined. */
    public ConfigurationStatus configurationStatus(JenkinsIntegrationConfig config) {
        try {
            urlPolicy.validateAndNormalize(config.getJenkinsUrl());
            return new ConfigurationStatus(false, null);
        } catch (IllegalArgumentException e) {
            return new ConfigurationStatus(true, e.getMessage());
        }
    }

    public List<JenkinsJobDto> getJobs(JenkinsIntegrationConfig config, String decryptedToken) {
        URI apiUri = uri(config.getJenkinsUrl())
                .pathSegment("api", "json")
                .queryParam("tree", "jobs[name,url,color,lastBuild[number,timestamp,result,url]]")
                .build().encode().toUri();

        JsonNode body = exchange(config, decryptedToken, apiUri, JsonNode.class).getBody();
        if (body == null) {
            return Collections.emptyList();
        }

        JsonNode jobsNode = body.get("jobs");
        if (jobsNode == null || !jobsNode.isArray()) {
            throw new JenkinsClientException(JenkinsClientException.Reason.RESPONSE,
                    "Jenkins returned an unexpected jobs response.");
        }

        List<JenkinsJobDto> jobs = new ArrayList<>();
        try {
            for (JsonNode node : jobsNode) {
                jobs.add(objectMapper.treeToValue(node, JenkinsJobDto.class));
            }
            return jobs;
        } catch (Exception e) {
            throw new JenkinsClientException(JenkinsClientException.Reason.RESPONSE,
                    "Jenkins returned job data that could not be read.", e);
        }
    }

    public List<GitHubWorkflowRunDto> getJobHistory(JenkinsIntegrationConfig config, String jobName,
            String decryptedToken) {
        UriComponentsBuilder builder = jobUri(config.getJenkinsUrl(), jobName)
                .pathSegment("api", "json")
                .queryParam("tree", "builds[number,url,timestamp,result,duration]{0,15}");

        JsonNode body = exchange(config, decryptedToken, builder.build().encode().toUri(), JsonNode.class).getBody();
        if (body == null) {
            return Collections.emptyList();
        }

        JsonNode buildsNode = body.get("builds");
        if (buildsNode == null || !buildsNode.isArray()) {
            throw new JenkinsClientException(JenkinsClientException.Reason.RESPONSE,
                    "Jenkins returned an unexpected build-history response.");
        }

        List<GitHubWorkflowRunDto> runs = new ArrayList<>();
        for (JsonNode build : buildsNode) {
            GitHubWorkflowRunDto run = new GitHubWorkflowRunDto();
            run.setId(build.path("number").asLong());
            run.setRunNumber(build.path("number").asLong());
            run.setName(jobName);
            run.setHtmlUrl(build.path("url").asText());

            String result = build.path("result").asText("IN_PROGRESS");
            if ("null".equals(result)) {
                result = "IN_PROGRESS";
            }
            run.setDisplayStatus(result);

            long timestamp = build.path("timestamp").asLong();
            if (timestamp > 0) {
                run.setUpdatedAt(Instant.ofEpochMilli(timestamp).toString());
            }
            runs.add(run);
        }
        return runs;
    }

    public List<PipelineStageDto> getJenkinsBuildStages(JenkinsIntegrationConfig config, String jobName,
            int buildNumber, String decryptedToken) {
        if (buildNumber < 1) {
            throw new IllegalArgumentException("Jenkins build number must be positive.");
        }
        URI apiUri = jobUri(config.getJenkinsUrl(), jobName)
                .pathSegment(String.valueOf(buildNumber), "wfapi", "describe")
                .build().encode().toUri();

        final JsonNode body;
        try {
            body = exchange(config, decryptedToken, apiUri, JsonNode.class).getBody();
        } catch (JenkinsClientException e) {
            // Freestyle jobs and Jenkins instances without Pipeline REST API return 404 here.
            if (e.getStatusCode() != null && e.getStatusCode().value() == 404) {
                return Collections.emptyList();
            }
            throw e;
        }
        if (body == null) {
            return Collections.emptyList();
        }

        JsonNode stagesNode = body.get("stages");
        if (stagesNode == null || !stagesNode.isArray()) {
            return Collections.emptyList();
        }

        List<PipelineStageDto> stages = new ArrayList<>();
        for (JsonNode stageNode : stagesNode) {
            PipelineStageDto stage = new PipelineStageDto();
            stage.setName(stageNode.path("name").asText());

            String status = stageNode.path("status").asText();
            if ("SUCCESS".equalsIgnoreCase(status)) {
                stage.setStatus("success");
            } else if ("FAILED".equalsIgnoreCase(status)) {
                stage.setStatus("failure");
            } else if ("IN_PROGRESS".equalsIgnoreCase(status)) {
                stage.setStatus("running");
            } else if ("ABORTED".equalsIgnoreCase(status)) {
                stage.setStatus("skipped");
            } else {
                stage.setStatus("pending");
            }

            long durationMillis = stageNode.path("durationMillis").asLong(0);
            stage.setDuration((durationMillis / 1000) + "s");
            stages.add(stage);
        }
        return stages;
    }

    public String getBuildLog(JenkinsIntegrationConfig config, String jobName, int buildNumber,
            String decryptedToken) {
        if (buildNumber < 1) {
            throw new IllegalArgumentException("Jenkins build number must be positive.");
        }
        URI logUri = jobUri(config.getJenkinsUrl(), jobName)
                .pathSegment(String.valueOf(buildNumber), "consoleText")
                .build().encode().toUri();
        String body = exchange(config, decryptedToken, logUri, String.class).getBody();
        return body != null ? body : "";
    }

    private URI validateBaseUrl(String rawUrl) {
        try {
            return urlPolicy.validateAndNormalize(rawUrl);
        } catch (IllegalArgumentException e) {
            throw new JenkinsClientException(JenkinsClientException.Reason.INVALID_CONFIGURATION,
                    e.getMessage(), e);
        }
    }

    private UriComponentsBuilder uri(String rawBaseUrl) {
        return UriComponentsBuilder.fromUri(validateBaseUrl(rawBaseUrl));
    }

    private UriComponentsBuilder jobUri(String rawBaseUrl, String jobName) {
        String value = jobName == null ? "" : jobName.trim();
        if (value.isEmpty() || value.length() > 512) {
            throw new IllegalArgumentException("Jenkins job name is not valid.");
        }

        UriComponentsBuilder builder = uri(rawBaseUrl);
        for (String segment : value.split("/", -1)) {
            if (segment.isBlank()) {
                throw new IllegalArgumentException("Jenkins job name is not valid.");
            }
            // Jenkins folders use /job/folder/job/child rather than one unescaped path value.
            builder.pathSegment("job", segment);
        }
        return builder;
    }

    private <T> ResponseEntity<T> exchange(JenkinsIntegrationConfig config, String token, URI target,
            Class<T> responseType) {
        HttpHeaders headers = new HttpHeaders();
        try {
            headers.setBasicAuth(requireUsername(config.getUsername()), requireToken(token), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new JenkinsClientException(JenkinsClientException.Reason.INVALID_CONFIGURATION,
                    "Stored Jenkins credentials are incomplete or invalid.", e);
        }
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        try {
            ResponseEntity<T> response = restTemplate.exchange(target, HttpMethod.GET, entity, responseType);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new JenkinsClientException(JenkinsClientException.Reason.RESPONSE,
                        "Jenkins returned HTTP " + response.getStatusCode().value() + ".",
                        response.getStatusCode(), null);
            }
            return response;
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            if (status == 401 || status == 403) {
                throw new JenkinsClientException(JenkinsClientException.Reason.AUTHENTICATION,
                        "Jenkins rejected the username or API token.", e.getStatusCode(), e);
            }
            throw new JenkinsClientException(JenkinsClientException.Reason.RESPONSE,
                    "Jenkins returned HTTP " + status + ".", e.getStatusCode(), e);
        } catch (ResourceAccessException e) {
            throw new JenkinsClientException(JenkinsClientException.Reason.UNAVAILABLE,
                    "Jenkins could not be reached.", e);
        } catch (RestClientException e) {
            throw new JenkinsClientException(JenkinsClientException.Reason.UNAVAILABLE,
                    "Jenkins request failed.", e);
        }
    }

    private String requireUsername(String username) {
        String value = username == null ? "" : username.trim();
        if (value.isEmpty() || value.length() > 512 || containsControlCharacter(value)) {
            throw new IllegalArgumentException("Jenkins username is required and must be valid.");
        }
        return value;
    }

    private String requireToken(String token) {
        if (token == null || token.isBlank() || token.length() > 4096 || containsControlCharacter(token)) {
            throw new IllegalArgumentException("Jenkins API token is required and must be valid.");
        }
        return token;
    }

    private boolean containsControlCharacter(String value) {
        return value.chars().anyMatch(c -> c < 0x20 || c == 0x7f);
    }

    private static RestTemplate guardedRestTemplate(JenkinsUrlPolicy policy) {
        DnsResolver dnsResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                try {
                    return policy.resolveAllowed(host).toArray(new InetAddress[0]);
                } catch (IllegalArgumentException e) {
                    UnknownHostException blocked = new UnknownHostException("Jenkins destination is not allowed");
                    blocked.initCause(e);
                    throw blocked;
                }
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };

        PoolingHttpClientConnectionManager connectionManager =
                PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(dnsResolver)
                        .setMaxConnTotal(25)
                        .setMaxConnPerRoute(5)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(CONNECT_TIMEOUT)
                                .build())
                        .setDefaultSocketConfig(SocketConfig.custom()
                                .setSoTimeout(RESPONSE_TIMEOUT)
                                .build())
                        .build();

        CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectTimeout(CONNECT_TIMEOUT)
                        .setConnectionRequestTimeout(CONNECT_TIMEOUT)
                        .setResponseTimeout(RESPONSE_TIMEOUT)
                        .build())
                .build();

        return new RestTemplate(new HttpComponentsClientHttpRequestFactory(client));
    }

    public record ConfigurationStatus(boolean blocked, String message) {
    }
}

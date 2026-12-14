package com.xammer.cloud.dto.cicd;

import com.xammer.cloud.domain.JenkinsIntegrationConfig;

import java.time.Instant;

public class JenkinsConfigResponseDto {
    private Long id;
    private String jenkinsUrl;
    private String username;
    private String connectionStatus;
    private String statusMessage;
    private Instant lastSyncedAt;

    public static JenkinsConfigResponseDto fromEntity(JenkinsIntegrationConfig config) {
        return fromEntity(config, false, null);
    }

    public static JenkinsConfigResponseDto fromEntity(JenkinsIntegrationConfig config, boolean blocked,
            String statusMessage) {
        JenkinsConfigResponseDto dto = new JenkinsConfigResponseDto();
        dto.setId(config.getId());
        dto.setJenkinsUrl(config.getJenkinsUrl());
        dto.setUsername(config.getUsername());
        dto.setLastSyncedAt(config.getLastSyncedAt());
        dto.setConnectionStatus(blocked ? "BLOCKED" : config.getLastSyncedAt() != null ? "SYNCED" : "CONFIGURED");
        dto.setStatusMessage(statusMessage);
        return dto;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getJenkinsUrl() {
        return jenkinsUrl;
    }

    public void setJenkinsUrl(String jenkinsUrl) {
        this.jenkinsUrl = jenkinsUrl;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getConnectionStatus() {
        return connectionStatus;
    }

    public void setConnectionStatus(String connectionStatus) {
        this.connectionStatus = connectionStatus;
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    public void setStatusMessage(String statusMessage) {
        this.statusMessage = statusMessage;
    }

    public Instant getLastSyncedAt() {
        return lastSyncedAt;
    }

    public void setLastSyncedAt(Instant lastSyncedAt) {
        this.lastSyncedAt = lastSyncedAt;
    }
}

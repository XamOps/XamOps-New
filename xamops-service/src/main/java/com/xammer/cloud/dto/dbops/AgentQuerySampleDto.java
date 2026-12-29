package com.xammer.cloud.dto.dbops;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One execution of a statement seen by the agent's active-session sampler. The agent replaces
 * literals with ? before it sends the statement, so a sample carries no application values.
 * Mirrors DbQuerySample in xamops-agent/internal/collector/db_active_sessions.go.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentQuerySampleDto {
    private String dsnAlias;
    private String dbEngine;
    private String dbHost;
    private String queryId;
    private String statement;
    private String database;
    private String user;
    private String application;
    private String waitCategory;
    private String waitEvent;
    private double durationMs;
    private String startedAt;
    private String seenAt;

    public String getDsnAlias() { return dsnAlias; }
    public void setDsnAlias(String dsnAlias) { this.dsnAlias = dsnAlias; }
    public String getDbEngine() { return dbEngine; }
    public void setDbEngine(String dbEngine) { this.dbEngine = dbEngine; }
    public String getDbHost() { return dbHost; }
    public void setDbHost(String dbHost) { this.dbHost = dbHost; }
    public String getQueryId() { return queryId; }
    public void setQueryId(String queryId) { this.queryId = queryId; }
    public String getStatement() { return statement; }
    public void setStatement(String statement) { this.statement = statement; }
    public String getDatabase() { return database; }
    public void setDatabase(String database) { this.database = database; }
    public String getUser() { return user; }
    public void setUser(String user) { this.user = user; }
    public String getApplication() { return application; }
    public void setApplication(String application) { this.application = application; }
    public String getWaitCategory() { return waitCategory; }
    public void setWaitCategory(String waitCategory) { this.waitCategory = waitCategory; }
    public String getWaitEvent() { return waitEvent; }
    public void setWaitEvent(String waitEvent) { this.waitEvent = waitEvent; }
    public double getDurationMs() { return durationMs; }
    public void setDurationMs(double durationMs) { this.durationMs = durationMs; }
    public String getStartedAt() { return startedAt; }
    public void setStartedAt(String startedAt) { this.startedAt = startedAt; }
    public String getSeenAt() { return seenAt; }
    public void setSeenAt(String seenAt) { this.seenAt = seenAt; }
}

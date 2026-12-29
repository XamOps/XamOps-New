package com.xammer.cloud.dto.dbops;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One minute (or, once downsampled, one bucket) of average active sessions for one database,
 * from the agent's db-active-sessions batch. Each map value is an average number of sessions.
 * Mirrors DbActiveSessionMinute in xamops-agent/internal/collector/db_active_sessions.go.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentActiveSessionMinuteDto {
    private String dsnAlias;
    private String dbEngine;
    private String dbHost;
    /** Start of the minute or bucket, ISO-8601 UTC with a Z. */
    private String minute;
    private int samples;
    private double total;
    private Map<String, Double> byWait = new LinkedHashMap<>();
    private Map<String, Double> byEvent = new LinkedHashMap<>();
    private Map<String, Double> byQuery = new LinkedHashMap<>();
    private Map<String, Double> byUser = new LinkedHashMap<>();

    public String getDsnAlias() { return dsnAlias; }
    public void setDsnAlias(String dsnAlias) { this.dsnAlias = dsnAlias; }
    public String getDbEngine() { return dbEngine; }
    public void setDbEngine(String dbEngine) { this.dbEngine = dbEngine; }
    public String getDbHost() { return dbHost; }
    public void setDbHost(String dbHost) { this.dbHost = dbHost; }
    public String getMinute() { return minute; }
    public void setMinute(String minute) { this.minute = minute; }
    public int getSamples() { return samples; }
    public void setSamples(int samples) { this.samples = samples; }
    public double getTotal() { return total; }
    public void setTotal(double total) { this.total = total; }
    public Map<String, Double> getByWait() { return byWait; }
    public void setByWait(Map<String, Double> byWait) { this.byWait = byWait == null ? new LinkedHashMap<>() : byWait; }
    public Map<String, Double> getByEvent() { return byEvent; }
    public void setByEvent(Map<String, Double> byEvent) { this.byEvent = byEvent == null ? new LinkedHashMap<>() : byEvent; }
    public Map<String, Double> getByQuery() { return byQuery; }
    public void setByQuery(Map<String, Double> byQuery) { this.byQuery = byQuery == null ? new LinkedHashMap<>() : byQuery; }
    public Map<String, Double> getByUser() { return byUser; }
    public void setByUser(Map<String, Double> byUser) { this.byUser = byUser == null ? new LinkedHashMap<>() : byUser; }
}

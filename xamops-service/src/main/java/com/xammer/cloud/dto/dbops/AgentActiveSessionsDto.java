package com.xammer.cloud.dto.dbops;

import java.util.ArrayList;
import java.util.List;

/** Load over time for one database: average active sessions per bucket, oldest first. */
public class AgentActiveSessionsDto {
    private String agentName;
    private String dsnAlias;
    private String dbEngine;
    private String dbHost;
    /** Width of each point in minutes (1 for short ranges, wider for 7 days). */
    private int bucketMinutes;
    private List<AgentActiveSessionMinuteDto> points = new ArrayList<>();

    public String getAgentName() { return agentName; }
    public void setAgentName(String agentName) { this.agentName = agentName; }
    public String getDsnAlias() { return dsnAlias; }
    public void setDsnAlias(String dsnAlias) { this.dsnAlias = dsnAlias; }
    public String getDbEngine() { return dbEngine; }
    public void setDbEngine(String dbEngine) { this.dbEngine = dbEngine; }
    public String getDbHost() { return dbHost; }
    public void setDbHost(String dbHost) { this.dbHost = dbHost; }
    public int getBucketMinutes() { return bucketMinutes; }
    public void setBucketMinutes(int bucketMinutes) { this.bucketMinutes = bucketMinutes; }
    public List<AgentActiveSessionMinuteDto> getPoints() { return points; }
    public void setPoints(List<AgentActiveSessionMinuteDto> points) { this.points = points; }
}

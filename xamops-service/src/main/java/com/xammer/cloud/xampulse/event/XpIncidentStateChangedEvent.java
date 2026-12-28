package com.xammer.cloud.xampulse.event;

/**
 * Published when a person acknowledges ({@code change = "ACKED"}) or resolves ({@code change = "INCIDENT_RESOLVED"})
 * an incident. Automatic resolution publishes nothing. The account id is the incident's stored cloud_account id;
 * actor is the user name of who acted.
 */
public record XpIncidentStateChangedEvent(Long cloudAccountId, Long incidentId, String change, String actor) {}

package com.xammer.cloud.xampulse.event;

/**
 * Published when XamPulse opens a new incident (not when a firing joins an existing one). Listeners receive
 * it after the opening transaction commits. The account id is the incident's stored cloud_account id.
 */
public record XpIncidentOpenedEvent(Long cloudAccountId, Long incidentId) {}

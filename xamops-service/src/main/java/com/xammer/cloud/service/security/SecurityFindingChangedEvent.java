package com.xammer.cloud.service.security;

/**
 * A live security finding was created (new or reopened) or resolved at the source.
 *
 * <p>
 * Published by {@link SecurityFindingIngestService} inside its transaction, only when
 * {@code xampulse.security.incidents.enabled=true}; listeners act after commit. Carries ids only:
 * a listener re-reads the row scoped by {@code cloudAccountId}.
 *
 * @param cloudAccountId the {@code cloud_account} row the finding belongs to
 * @param findingRowId   {@code cloud_security_finding.id}
 * @param outcome        {@link #CREATED} or {@link #RESOLVED}
 */
public record SecurityFindingChangedEvent(Long cloudAccountId, Long findingRowId, String outcome) {
    public static final String CREATED = "CREATED";
    public static final String RESOLVED = "RESOLVED";
}

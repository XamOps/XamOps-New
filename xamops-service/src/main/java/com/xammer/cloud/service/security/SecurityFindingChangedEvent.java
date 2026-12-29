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
 * @param outcome        {@link #CREATED}, {@link #RESOLVED}, or for an ACTIVE host-rule finding with newer evidence
 *                       {@link #EVIDENCE} or {@link #REPEATED}
 */
public record SecurityFindingChangedEvent(Long cloudAccountId, Long findingRowId, String outcome) {
    public static final String CREATED = "CREATED";
    public static final String RESOLVED = "RESOLVED";
    /** Newer evidence on an ACTIVE host-rule finding, within {@code HOST_REPEAT_GAP} of the previous hit. */
    public static final String EVIDENCE = "EVIDENCE";
    /** Newer evidence on an ACTIVE host-rule finding more than {@code HOST_REPEAT_GAP} after the previous hit: a new attack. */
    public static final String REPEATED = "REPEATED";
}

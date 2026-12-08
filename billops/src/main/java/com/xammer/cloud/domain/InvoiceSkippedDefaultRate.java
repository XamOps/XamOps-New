package com.xammer.cloud.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A saved account rate that was not applied when this draft was created, and why.
 *
 * <p>Recorded so the draft page can say so: a saved rate that quietly stops applying
 * would bill the customer at provider cost without anyone noticing. A copy of the rate is
 * kept rather than a reference, because the saved rate may later be changed or removed and
 * the notice should still describe what this draft missed. Deleted with the draft.
 */
@Entity
@Table(name = "invoice_skipped_default_rate")
public class InvoiceSkippedDefaultRate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "invoice_id", nullable = false)
    private Invoice invoice;

    /** The saved rate's id at the time, for reference only; no foreign key. */
    @Column(name = "rule_id")
    private Long ruleId;

    /** Long enough for a single charge's label, which includes the line's description. */
    @Column(name = "scope_label", length = 1000)
    private String scopeLabel;

    @Column(name = "line_scope", columnDefinition = "boolean default false")
    private Boolean lineScope = Boolean.FALSE;

    @Column(name = "unit_rate", precision = 19, scale = 10)
    private BigDecimal unitRate;

    @Column(name = "rate_unit")
    private String rateUnit;

    /** Written to be shown as-is. */
    @Column(name = "reason", length = 1000)
    private String reason;

    @Column(name = "recorded_at")
    private Instant recordedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Invoice getInvoice() { return invoice; }
    public void setInvoice(Invoice invoice) { this.invoice = invoice; }
    public Long getRuleId() { return ruleId; }
    public void setRuleId(Long ruleId) { this.ruleId = ruleId; }
    public String getScopeLabel() { return scopeLabel; }
    public void setScopeLabel(String scopeLabel) { this.scopeLabel = scopeLabel; }
    public boolean isLineScope() { return Boolean.TRUE.equals(lineScope); }
    public void setLineScope(boolean lineScope) { this.lineScope = lineScope; }
    public BigDecimal getUnitRate() { return unitRate; }
    public void setUnitRate(BigDecimal unitRate) { this.unitRate = unitRate; }
    public String getRateUnit() { return rateUnit; }
    public void setRateUnit(String rateUnit) { this.rateUnit = rateUnit; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Instant getRecordedAt() { return recordedAt; }
    public void setRecordedAt(Instant recordedAt) { this.recordedAt = recordedAt; }
}

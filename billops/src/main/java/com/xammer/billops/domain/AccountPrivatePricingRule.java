package com.xammer.billops.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A manual private rate saved for one cloud account, applied to every new draft for it.
 *
 * <p>The saved form of {@code InvoicePrivatePricing}. An admin prices a draft by hand, then
 * clicks "Save as account default", which replaces this account's saved rates with the
 * ones on that draft. Each new draft for the account then gets these applied through the
 * same code the manual "apply rate" uses, so a saved rate prices a draft exactly as the
 * admin pricing it by hand would, shield checkbox included.
 *
 * <h2>Two kinds of scope</h2>
 * <ul>
 *   <li><b>Level</b>: a service, a service in one region, or one usage type. Null region or
 *       usage type means "every one of them", exactly as on {@code InvoicePrivatePricing}.</li>
 *   <li><b>Single charge</b> ({@link #lineScope}): one charge line. On the invoice that is a
 *       line id, which no other draft has, so the line is saved by what identifies it on the
 *       bill instead: service, region and usage type exactly as the line carried them, plus
 *       its description ("$0.025 per GB - first 50 TB / month of storage used"). A new draft
 *       applies the rate to the one line that matches all four. When none or several match,
 *       the rate is skipped and the draft says so, rather than guessing.</li>
 * </ul>
 */
@Entity
@Table(name = "account_private_pricing_rule")
public class AccountPrivatePricingRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Deleting an account deletes its saved rates; see {@link AccountDefaultDiscount#getCloudAccount}. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cloud_account_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private CloudAccount cloudAccount;

    /** The service the rate prices, exactly as the line items name it. */
    @Column(name = "service_name", nullable = false)
    private String serviceName;

    /**
     * Level scope: one region, or null for every region. Single charge: the line's own
     * region, where null means the line had none.
     */
    @Column(name = "region_name")
    private String regionName;

    /** As {@link #regionName}, for the usage type. */
    @Column(name = "usage_type")
    private String usageType;

    /**
     * Whether this prices one charge line rather than a level of the bill. A wrapper with
     * a column default so {@code ddl-auto=update} can add it to a populated table.
     */
    @Column(name = "line_scope", columnDefinition = "boolean default false")
    private Boolean lineScope = Boolean.FALSE;

    /** Single charge only: the line's description, which picks it out within its usage type. */
    @Column(name = "line_description")
    private String lineDescription;

    /** Same precision as {@code InvoicePrivatePricing.unitRate}. */
    @Column(name = "unit_rate", nullable = false, precision = 19, scale = 10)
    private BigDecimal unitRate;

    /** As the applied rate recorded it, block size included ("Per 10000 Requests"). */
    @Column(name = "rate_unit")
    private String rateUnit;

    @Column(name = "exclude_from_overall_discount", columnDefinition = "boolean default true")
    private Boolean excludeFromOverallDiscount = Boolean.TRUE;

    /** The invoice the rate was saved from, for reference only; no foreign key. */
    @Column(name = "source_invoice_id")
    private Long sourceInvoiceId;

    @Column(name = "saved_at")
    private Instant savedAt;

    @Column(name = "saved_by_user_id")
    private Long savedByUserId;

    /**
     * "Amazon CloudFront · us-east-1 · DataTransfer-Out-Bytes", like the applied rate's label.
     * A single charge adds its description, since that is what picks out the line.
     */
    public String scopeLabel() {
        StringBuilder sb = new StringBuilder(serviceName == null ? "" : serviceName);
        if (regionName != null && !regionName.isBlank()) {
            sb.append(" · ").append(regionName);
        }
        if (usageType != null && !usageType.isBlank()) {
            sb.append(" · ").append(usageType);
        }
        if (isLineScope() && lineDescription != null && !lineDescription.isBlank()) {
            sb.append(" · ").append(lineDescription);
        }
        return sb.toString();
    }

    /**
     * Single charge: whether a line is the one this rate was saved from. Every part must
     * match, ignoring case and surrounding spaces, with blank and null treated alike: lines
     * reach invoices from several ingestion paths, and CloudFront's region is stored blank.
     */
    public boolean matchesLine(String lineService, String lineRegion, String lineUsageType, String lineDesc) {
        return isLineScope()
                && same(serviceName, lineService)
                && same(regionName, lineRegion)
                && same(usageType, lineUsageType)
                && same(lineDescription, lineDesc);
    }

    /** Case- and space-insensitive equality, with blank and null treated as the same. */
    public static boolean same(String a, String b) {
        String x = normalise(a);
        String y = normalise(b);
        return x == null ? y == null : x.equalsIgnoreCase(y);
    }

    private static String normalise(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public CloudAccount getCloudAccount() { return cloudAccount; }
    public void setCloudAccount(CloudAccount cloudAccount) { this.cloudAccount = cloudAccount; }
    public String getServiceName() { return serviceName; }
    public void setServiceName(String serviceName) { this.serviceName = serviceName; }
    public String getRegionName() { return regionName; }
    public void setRegionName(String regionName) { this.regionName = regionName; }
    public String getUsageType() { return usageType; }
    public void setUsageType(String usageType) { this.usageType = usageType; }
    public boolean isLineScope() { return Boolean.TRUE.equals(lineScope); }
    public void setLineScope(boolean lineScope) { this.lineScope = lineScope; }
    public String getLineDescription() { return lineDescription; }
    public void setLineDescription(String lineDescription) { this.lineDescription = lineDescription; }
    public BigDecimal getUnitRate() { return unitRate; }
    public void setUnitRate(BigDecimal unitRate) { this.unitRate = unitRate; }
    public String getRateUnit() { return rateUnit; }
    public void setRateUnit(String rateUnit) { this.rateUnit = rateUnit; }
    public boolean isExcludeFromOverallDiscount() { return !Boolean.FALSE.equals(excludeFromOverallDiscount); }
    public void setExcludeFromOverallDiscount(boolean excludeFromOverallDiscount) {
        this.excludeFromOverallDiscount = excludeFromOverallDiscount;
    }
    public Long getSourceInvoiceId() { return sourceInvoiceId; }
    public void setSourceInvoiceId(Long sourceInvoiceId) { this.sourceInvoiceId = sourceInvoiceId; }
    public Instant getSavedAt() { return savedAt; }
    public void setSavedAt(Instant savedAt) { this.savedAt = savedAt; }
    public Long getSavedByUserId() { return savedByUserId; }
    public void setSavedByUserId(Long savedByUserId) { this.savedByUserId = savedByUserId; }
}

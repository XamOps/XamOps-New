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
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The "Entire invoice" discount every new draft for one cloud account starts with.
 *
 * <p>Set from the invoices page's "Manage accounts" dialog. When a draft is created --
 * generated or uploaded -- this is copied onto it as an ordinary invoice discount with
 * service name {@code ALL}, exactly as if the admin had applied it on the draft's Discounts
 * tab. So the discount math, the private-pricing shield and the PDFs need no knowledge of
 * where it came from, and the admin can still remove it from one draft without touching
 * this record. Drafts that already exist are never changed by editing it.
 */
@Entity
@Table(name = "account_default_discount", uniqueConstraints = {
        @UniqueConstraint(name = "uk_account_default_discount_account", columnNames = {"cloud_account_id"})
})
public class AccountDefaultDiscount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Deleting an account deletes its default with it. The account is removed through JPA
     * with its invoices cascaded, and a foreign key without the cascade would block that.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cloud_account_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private CloudAccount cloudAccount;

    /** Percent off, same precision as {@code Discount.percentage}. Always above 0 and at most 100. */
    @Column(name = "percentage", nullable = false, precision = 5, scale = 2)
    private BigDecimal percentage;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by_user_id")
    private Long updatedByUserId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public CloudAccount getCloudAccount() { return cloudAccount; }
    public void setCloudAccount(CloudAccount cloudAccount) { this.cloudAccount = cloudAccount; }
    public BigDecimal getPercentage() { return percentage; }
    public void setPercentage(BigDecimal percentage) { this.percentage = percentage; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public Long getUpdatedByUserId() { return updatedByUserId; }
    public void setUpdatedByUserId(Long updatedByUserId) { this.updatedByUserId = updatedByUserId; }
}

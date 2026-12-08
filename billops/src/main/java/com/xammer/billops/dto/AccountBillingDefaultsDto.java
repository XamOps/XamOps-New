package com.xammer.billops.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * One cloud account as the "Manage accounts" dialog shows it: who it is, the default
 * discount new drafts get, and the private rates saved for it.
 *
 * @param cloudAccountId   BillOps' own id for the account
 * @param accountId        the provider's id: AWS account, GCP project or Azure subscription
 * @param discountPercent  the "Entire invoice" discount new drafts start with; null for none
 * @param discountUpdatedAt ISO-8601, when the discount was last set; null for none
 */
public record AccountBillingDefaultsDto(
        Long cloudAccountId,
        String accountName,
        String accountId,
        String provider,
        String clientName,
        boolean invoiceOnly,
        BigDecimal discountPercent,
        String discountUpdatedAt,
        List<SavedRate> rates) {

    /**
     * A saved private rate, applied to each new draft for the account.
     *
     * @param lineScope       prices one charge line, found on each draft by service, region,
     *                        usage type and {@code lineDescription}
     */
    public record SavedRate(
            Long id,
            String serviceName,
            String regionName,
            String usageType,
            boolean lineScope,
            String lineDescription,
            String scopeLabel,
            BigDecimal unitRate,
            String rateUnit,
            boolean excludeFromOverallDiscount,
            Long sourceInvoiceId,
            String savedAt) {
    }

    /**
     * What "Save as account default" would do with one invoice: its rates, which can be
     * saved, and the account's saved rates the invoice doesn't have.
     *
     * @param draftRates      every rate on the invoice, in the order applied
     * @param otherSavedRates saved rates whose scope no rate on the invoice has; removed on
     *                        save unless kept
     */
    public record SavePreview(
            Long invoiceId,
            Long cloudAccountId,
            String accountName,
            int savedRateCount,
            List<DraftRate> draftRates,
            List<SavedRate> otherSavedRates) {
    }

    /**
     * One rate on the invoice, as the save dialog lists it.
     *
     * @param saveable          false when it can't be saved, with {@code reason} saying why
     * @param replacesSaved     a saved rate has the same scope; saving this replaces it
     * @param fromAccountDefault applied from the saved rates when the draft was created
     */
    public record DraftRate(
            Long pricingId,
            String scopeLabel,
            boolean lineScope,
            BigDecimal unitRate,
            String rateUnit,
            boolean excludeFromOverallDiscount,
            boolean fromAccountDefault,
            boolean saveable,
            String reason,
            boolean replacesSaved) {
    }

    /**
     * What "Save as account default" did.
     *
     * @param saved   rates saved from the invoice
     * @param kept    saved rates kept although the invoice doesn't have them
     * @param removed saved rates that are no longer saved
     */
    public record SavedFromInvoice(AccountBillingDefaultsDto account, int saved, int kept, int removed) {
    }
}

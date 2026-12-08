package com.xammer.billops.controller;

import com.xammer.billops.service.AccountBillingDefaultsException;
import com.xammer.billops.service.AccountBillingDefaultsService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * "Manage accounts" on the invoices page: the default discount and saved private rates
 * each new draft for an account starts with.
 *
 * <p>Under {@code /api/admin/invoices} so it is routed with the rest of the invoice API.
 * Restricted like the private-pricing endpoints: these set what customers are billed.
 * Every message in an error body is written to be shown as-is.
 */
@RestController
@RequestMapping("/api/admin/invoices")
@PreAuthorize("hasAnyAuthority('ROLE_BILLOPS_ADMIN', 'ROLE_SUPER_ADMIN')")
public class AccountBillingDefaultsController {

    private final AccountBillingDefaultsService service;

    public AccountBillingDefaultsController(AccountBillingDefaultsService service) {
        this.service = service;
    }

    /** Body of {@code PUT .../discount}. Null or 0 clears the discount. */
    public record DefaultDiscountRequest(BigDecimal percentage) {}

    /** Every cloud account the caller may bill, with its defaults. */
    @GetMapping("/account-defaults")
    public ResponseEntity<?> listAccounts() {
        return respond(service::listAccounts);
    }

    @GetMapping("/account-defaults/{cloudAccountId}")
    public ResponseEntity<?> getAccount(@PathVariable Long cloudAccountId) {
        return respond(() -> service.getAccount(cloudAccountId));
    }

    @PutMapping("/account-defaults/{cloudAccountId}/discount")
    public ResponseEntity<?> setDiscount(@PathVariable Long cloudAccountId,
                                         @RequestBody DefaultDiscountRequest request) {
        return respond(() -> service.setDiscount(cloudAccountId, request != null ? request.percentage() : null));
    }

    @DeleteMapping("/account-defaults/{cloudAccountId}/discount")
    public ResponseEntity<?> clearDiscount(@PathVariable Long cloudAccountId) {
        return respond(() -> service.setDiscount(cloudAccountId, null));
    }

    @DeleteMapping("/account-defaults/{cloudAccountId}/private-pricing/{ruleId}")
    public ResponseEntity<?> removeRate(@PathVariable Long cloudAccountId, @PathVariable Long ruleId) {
        return respond(() -> service.removeRate(cloudAccountId, ruleId));
    }

    /**
     * Body of the save: the invoice's rates to save, and the saved rates to keep although
     * the invoice doesn't have them. Omitting {@code pricingIds} saves every rate that can
     * be; omitting {@code keepRuleIds} keeps none.
     */
    public record SaveFromInvoiceRequest(List<Long> pricingIds, List<Long> keepRuleIds) {}

    /** What saving this invoice's rates would do, for the dialog's list. Changes nothing. */
    @GetMapping("/{invoiceId}/private-pricing/save-as-account-default")
    public ResponseEntity<?> previewSaveFromInvoice(@PathVariable Long invoiceId) {
        return respond(() -> service.previewSaveFromInvoice(invoiceId));
    }

    /** The invoice account's saved rates become the ticked rates, plus any kept ones. */
    @PostMapping("/{invoiceId}/private-pricing/save-as-account-default")
    public ResponseEntity<?> saveRatesFromInvoice(@PathVariable Long invoiceId,
                                                  @RequestBody(required = false) SaveFromInvoiceRequest request) {
        return respond(() -> service.saveRatesFromInvoice(invoiceId,
                request != null ? request.pricingIds() : null,
                request != null ? request.keepRuleIds() : null));
    }

    private static ResponseEntity<?> respond(Supplier<?> call) {
        try {
            return ResponseEntity.ok(call.get());
        } catch (AccountBillingDefaultsException e) {
            return ResponseEntity.status(e.getStatus()).body(Map.of("message", e.getMessage()));
        }
    }
}

package com.xammer.billops.service;

import com.xammer.billops.domain.AccountDefaultDiscount;
import com.xammer.billops.domain.AccountPrivatePricingRule;
import com.xammer.billops.domain.CloudAccount;
import com.xammer.billops.dto.AccountBillingDefaultsDto;
import com.xammer.billops.repository.AccountDefaultDiscountRepository;
import com.xammer.billops.repository.AccountPrivatePricingRuleRepository;
import com.xammer.billops.repository.CloudAccountRepository;
import com.xammer.billops.repository.InvoiceRepository;
import com.xammer.cloud.domain.Invoice;
import com.xammer.cloud.domain.InvoiceLineItem;
import com.xammer.cloud.domain.InvoicePrivatePricing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Per-account billing defaults: the "Entire invoice" discount and the private rates every
 * new draft for an account starts with.
 *
 * <p>This class only stores them. Applying them happens in
 * {@code InvoiceManagementService} while a draft is built, so they reach a draft through
 * the same code as a discount or rate an admin applies by hand. Nothing here changes an
 * invoice that already exists.
 */
@Service
public class AccountBillingDefaultsService {

    private static final Logger logger = LoggerFactory.getLogger(AccountBillingDefaultsService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final CloudAccountRepository cloudAccountRepository;
    private final InvoiceRepository invoiceRepository;
    private final AccountDefaultDiscountRepository defaultDiscountRepository;
    private final AccountPrivatePricingRuleRepository ruleRepository;
    private final AccountAccessHelper accountAccessHelper;

    public AccountBillingDefaultsService(CloudAccountRepository cloudAccountRepository,
                                         InvoiceRepository invoiceRepository,
                                         AccountDefaultDiscountRepository defaultDiscountRepository,
                                         AccountPrivatePricingRuleRepository ruleRepository,
                                         AccountAccessHelper accountAccessHelper) {
        this.cloudAccountRepository = cloudAccountRepository;
        this.invoiceRepository = invoiceRepository;
        this.defaultDiscountRepository = defaultDiscountRepository;
        this.ruleRepository = ruleRepository;
        this.accountAccessHelper = accountAccessHelper;
    }

    /**
     * Every cloud account the caller may bill, invoice-only accounts included, with its
     * defaults. Sorted by name.
     */
    @Transactional(readOnly = true)
    public List<AccountBillingDefaultsDto> listAccounts() {
        Set<Long> allowed = accountAccessHelper.getAllowedDbIds();
        List<CloudAccount> accounts = cloudAccountRepository.findAllIncludingInvoiceOnly().stream()
                .filter(a -> canAccess(a, allowed))
                .toList();

        Map<Long, AccountDefaultDiscount> discounts = defaultDiscountRepository.findAll().stream()
                .collect(Collectors.toMap(d -> d.getCloudAccount().getId(), d -> d, (a, b) -> a));
        Map<Long, List<AccountPrivatePricingRule>> rules = ruleRepository.findAll(Sort.by("id")).stream()
                .collect(Collectors.groupingBy(r -> r.getCloudAccount().getId(), LinkedHashMap::new, Collectors.toList()));

        return accounts.stream()
                .map(a -> toDto(a, discounts.get(a.getId()), rules.getOrDefault(a.getId(), List.of())))
                .sorted(Comparator.comparing(d -> Optional.ofNullable(d.accountName()).orElse(""),
                        String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Transactional(readOnly = true)
    public AccountBillingDefaultsDto getAccount(Long cloudAccountId) {
        return toDto(accessibleAccount(cloudAccountId));
    }

    /**
     * Sets the default discount, or clears it when {@code percentage} is null or zero.
     * Only drafts created afterwards get it.
     */
    @Transactional
    public AccountBillingDefaultsDto setDiscount(Long cloudAccountId, BigDecimal percentage) {
        CloudAccount account = accessibleAccount(cloudAccountId);
        Optional<AccountDefaultDiscount> existing = defaultDiscountRepository.findByCloudAccountId(account.getId());

        if (percentage == null || percentage.signum() == 0) {
            existing.ifPresent(defaultDiscountRepository::delete);
            logger.info("[AccountDefaults] Default discount cleared for account {}", account.getId());
            return toDto(account);
        }
        if (percentage.signum() < 0 || percentage.compareTo(HUNDRED) > 0) {
            throw new AccountBillingDefaultsException(HttpStatus.BAD_REQUEST,
                    "Discount must be between 0 and 100 percent.");
        }

        AccountDefaultDiscount discount = existing.orElseGet(() -> {
            AccountDefaultDiscount d = new AccountDefaultDiscount();
            d.setCloudAccount(account);
            return d;
        });
        discount.setPercentage(percentage.setScale(2, RoundingMode.HALF_UP));
        discount.setUpdatedAt(Instant.now());
        discount.setUpdatedByUserId(accountAccessHelper.currentAppUserId());
        defaultDiscountRepository.save(discount);
        logger.info("[AccountDefaults] Default discount for account {} set to {}%",
                account.getId(), discount.getPercentage());
        return toDto(account);
    }

    /** Removes one saved rate. Drafts that already have it keep it. */
    @Transactional
    public AccountBillingDefaultsDto removeRate(Long cloudAccountId, Long ruleId) {
        CloudAccount account = accessibleAccount(cloudAccountId);
        AccountPrivatePricingRule rule = ruleRepository.findById(ruleId)
                .filter(r -> Objects.equals(r.getCloudAccount().getId(), account.getId()))
                .orElseThrow(() -> new AccountBillingDefaultsException(HttpStatus.NOT_FOUND,
                        "That saved rate no longer exists. Reload and try again."));
        ruleRepository.delete(rule);
        logger.info("[AccountDefaults] Saved rate {} ('{}') removed from account {}",
                ruleId, rule.scopeLabel(), account.getId());
        return toDto(account);
    }

    /**
     * What "Save as account default" would do with this invoice, for the dialog's list:
     * each rate on it, whether it can be saved and whether it replaces a saved one, and the
     * account's saved rates the invoice doesn't have. Changes nothing.
     */
    @Transactional(readOnly = true)
    public AccountBillingDefaultsDto.SavePreview previewSaveFromInvoice(Long invoiceId) {
        Invoice invoice = accessibleInvoice(invoiceId);
        CloudAccount account = invoice.getCloudAccount();
        List<AccountPrivatePricingRule> saved = ruleRepository.findByCloudAccountIdOrderByIdAsc(account.getId());
        List<Candidate> candidates = candidatesOf(invoice);

        List<AccountBillingDefaultsDto.DraftRate> draftRates = candidates.stream()
                .map(c -> new AccountBillingDefaultsDto.DraftRate(
                        c.pricing().getId(),
                        c.rule() != null ? c.rule().scopeLabel() : c.pricing().scopeLabel(),
                        c.pricing().isLineScope(),
                        c.pricing().getUnitRate(),
                        c.pricing().getRateUnit(),
                        c.pricing().isExcludeFromOverallDiscount(),
                        c.pricing().isFromAccountDefault(),
                        c.rule() != null,
                        c.reason(),
                        c.rule() != null && saved.stream().anyMatch(s -> sameScope(s, c.rule()))))
                .toList();
        List<AccountBillingDefaultsDto.SavedRate> otherSaved = saved.stream()
                .filter(s -> candidates.stream().noneMatch(c -> c.rule() != null && sameScope(s, c.rule())))
                .map(AccountBillingDefaultsService::toSavedRate)
                .toList();

        return new AccountBillingDefaultsDto.SavePreview(invoice.getId(), account.getId(), account.getAccountName(),
                saved.size(), draftRates, otherSaved);
    }

    /**
     * "Save as account default": the account's saved rates become the rates the admin ticked
     * on this invoice, plus the saved rates they chose to keep. Every other saved rate is
     * removed, including one whose scope a ticked rate replaces.
     *
     * @param pricingIds  rates on this invoice to save; null saves every one that can be
     * @param keepRuleIds saved rates to keep although this invoice doesn't have them; null keeps none
     */
    @Transactional
    public AccountBillingDefaultsDto.SavedFromInvoice saveRatesFromInvoice(Long invoiceId, List<Long> pricingIds,
                                                                          List<Long> keepRuleIds) {
        Invoice invoice = accessibleInvoice(invoiceId);
        CloudAccount account = invoice.getCloudAccount();
        List<AccountPrivatePricingRule> saved = ruleRepository.findByCloudAccountIdOrderByIdAsc(account.getId());
        List<Candidate> candidates = candidatesOf(invoice);

        Set<Long> selected = pricingIds == null
                ? candidates.stream().filter(c -> c.rule() != null).map(c -> c.pricing().getId())
                        .collect(Collectors.toCollection(LinkedHashSet::new))
                : new LinkedHashSet<>(pricingIds);
        Set<Long> keep = keepRuleIds == null ? Set.of() : new LinkedHashSet<>(keepRuleIds);

        Set<Long> onInvoice = candidates.stream().map(c -> c.pricing().getId()).collect(Collectors.toSet());
        if (!onInvoice.containsAll(selected)) {
            throw new AccountBillingDefaultsException(HttpStatus.BAD_REQUEST,
                    "One of those rates is no longer on this draft. Reload and try again.");
        }
        Set<Long> savedIds = saved.stream().map(AccountPrivatePricingRule::getId).collect(Collectors.toSet());
        if (!savedIds.containsAll(keep)) {
            throw new AccountBillingDefaultsException(HttpStatus.BAD_REQUEST,
                    "One of the saved rates no longer exists. Reload and try again.");
        }

        List<AccountPrivatePricingRule> newRules = new ArrayList<>();
        for (Candidate c : candidates) {
            if (!selected.contains(c.pricing().getId())) {
                continue;
            }
            if (c.rule() == null) {
                throw new AccountBillingDefaultsException(HttpStatus.CONFLICT,
                        "\"" + c.pricing().scopeLabel() + "\" can't be saved: " + c.reason());
            }
            newRules.add(c.rule());
        }
        List<AccountPrivatePricingRule> keptRules = saved.stream().filter(s -> keep.contains(s.getId())).toList();

        // Refused here rather than discovered as a skipped rate on next month's draft.
        List<AccountPrivatePricingRule> result = new ArrayList<>(keptRules);
        result.addAll(newRules);
        for (int i = 0; i < result.size(); i++) {
            for (int j = i + 1; j < result.size(); j++) {
                if (overlaps(result.get(i), result.get(j))) {
                    throw new AccountBillingDefaultsException(HttpStatus.CONFLICT,
                            "\"" + result.get(i).scopeLabel() + "\" and \"" + result.get(j).scopeLabel()
                                    + "\" cover the same charges, so only one of them can be saved. Untick one.");
                }
            }
        }

        List<AccountPrivatePricingRule> dropped = saved.stream().filter(s -> !keep.contains(s.getId())).toList();
        int removed = (int) dropped.stream().filter(s -> newRules.stream().noneMatch(n -> sameScope(s, n))).count();
        ruleRepository.deleteAll(dropped);

        Long userId = accountAccessHelper.currentAppUserId();
        Instant now = Instant.now();
        for (AccountPrivatePricingRule rule : newRules) {
            rule.setCloudAccount(account);
            rule.setSourceInvoiceId(invoice.getId());
            rule.setSavedAt(now);
            rule.setSavedByUserId(userId);
        }
        ruleRepository.saveAll(newRules);

        logger.info("[AccountDefaults] Account {} saved rates from invoice {}: {} saved, {} kept, {} removed",
                account.getId(), invoice.getId(), newRules.size(), keptRules.size(), removed);
        return new AccountBillingDefaultsDto.SavedFromInvoice(toDto(account), newRules.size(), keptRules.size(), removed);
    }

    // ─── Turning an invoice's rates into saved ones ───────────────────────────────

    /**
     * A rate on an invoice and what saving it would store, or why it can't be saved.
     * Exactly one of {@code rule} and {@code reason} is set.
     */
    record Candidate(InvoicePrivatePricing pricing, AccountPrivatePricingRule rule, String reason) {
    }

    /** The invoice's rates, in the order they were applied, each with what it would save as. */
    static List<Candidate> candidatesOf(Invoice invoice) {
        List<InvoiceLineItem> visible = Optional.ofNullable(invoice.getLineItems()).orElse(Collections.emptyList())
                .stream().filter(item -> !item.isHidden()).toList();
        return Optional.ofNullable(invoice.getPrivatePricings()).orElse(Collections.emptyList()).stream()
                .sorted(Comparator.comparing(InvoicePrivatePricing::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(p -> candidateFor(p, visible))
                .toList();
    }

    /**
     * A single-charge rate saves the line's own service, region, usage type and description,
     * since that is how a new draft finds the line. It can't be saved when its line is gone,
     * has no description, or shares all four with another line on this draft -- a new draft
     * couldn't tell the two apart either.
     */
    private static Candidate candidateFor(InvoicePrivatePricing pricing, List<InvoiceLineItem> visible) {
        AccountPrivatePricingRule rule = new AccountPrivatePricingRule();
        rule.setServiceName(pricing.getServiceName());
        rule.setUnitRate(pricing.getUnitRate());
        rule.setRateUnit(pricing.getRateUnit());
        rule.setExcludeFromOverallDiscount(pricing.isExcludeFromOverallDiscount());

        if (!pricing.isLineScope()) {
            rule.setRegionName(pricing.getRegionName());
            rule.setUsageType(pricing.getUsageType());
            return new Candidate(pricing, rule, null);
        }

        InvoiceLineItem line = visible.stream()
                .filter(item -> Objects.equals(item.getId(), pricing.getLineItemId()))
                .findFirst().orElse(null);
        if (line == null) {
            return new Candidate(pricing, null, "its charge is no longer on this draft.");
        }
        if (line.getResourceName() == null || line.getResourceName().isBlank()) {
            return new Candidate(pricing, null, "its charge has no description to find it by on other drafts.");
        }
        rule.setLineScope(true);
        rule.setRegionName(line.getRegionName());
        rule.setUsageType(line.getUsageType());
        rule.setLineDescription(line.getResourceName());

        long alike = visible.stream()
                .filter(item -> rule.matchesLine(item.getServiceName(), item.getRegionName(),
                        item.getUsageType(), item.getResourceName()))
                .count();
        if (alike > 1) {
            return new Candidate(pricing, null,
                    "another charge on this draft has the same description, so other drafts couldn't tell them apart.");
        }
        return new Candidate(pricing, rule, null);
    }

    /** The same scope: saving one in place of the other replaces it. */
    static boolean sameScope(AccountPrivatePricingRule a, AccountPrivatePricingRule b) {
        return a.isLineScope() == b.isLineScope()
                && AccountPrivatePricingRule.same(a.getServiceName(), b.getServiceName())
                && AccountPrivatePricingRule.same(a.getRegionName(), b.getRegionName())
                && AccountPrivatePricingRule.same(a.getUsageType(), b.getUsageType())
                && (!a.isLineScope() || AccountPrivatePricingRule.same(a.getLineDescription(), b.getLineDescription()));
    }

    /**
     * Whether two saved rates could claim the same charge on a draft, which the draft would
     * refuse for the second one. Mirrors {@code InvoicePrivatePricing.overlaps}: a blank
     * region or usage type on a level rate means every one of them.
     */
    static boolean overlaps(AccountPrivatePricingRule a, AccountPrivatePricingRule b) {
        if (!AccountPrivatePricingRule.same(a.getServiceName(), b.getServiceName())) {
            return false;
        }
        if (a.isLineScope() && b.isLineScope()) {
            return sameScope(a, b);
        }
        if (a.isLineScope() || b.isLineScope()) {
            AccountPrivatePricingRule level = a.isLineScope() ? b : a;
            AccountPrivatePricingRule line = a.isLineScope() ? a : b;
            return covers(level.getRegionName(), line.getRegionName())
                    && covers(level.getUsageType(), line.getUsageType());
        }
        return (isBlank(a.getRegionName()) || isBlank(b.getRegionName())
                        || AccountPrivatePricingRule.same(a.getRegionName(), b.getRegionName()))
                && (isBlank(a.getUsageType()) || isBlank(b.getUsageType())
                        || AccountPrivatePricingRule.same(a.getUsageType(), b.getUsageType()));
    }

    /** A level rate's region or usage type covers a line's: blank covers every value. */
    private static boolean covers(String levelValue, String lineValue) {
        return isBlank(levelValue) || AccountPrivatePricingRule.same(levelValue, lineValue);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    // ─────────────────────────────────────────────────────────────────────────────

    private Invoice accessibleInvoice(Long invoiceId) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new AccountBillingDefaultsException(HttpStatus.NOT_FOUND,
                        "That invoice no longer exists."));
        CloudAccount account = invoice.getCloudAccount();
        if (account == null) {
            throw new AccountBillingDefaultsException(HttpStatus.CONFLICT, "This invoice has no account to save rates for.");
        }
        if (!canAccess(account, accountAccessHelper.getAllowedDbIds())) {
            throw new AccountBillingDefaultsException(HttpStatus.FORBIDDEN, "You don't have access to this account.");
        }
        return invoice;
    }

    private CloudAccount accessibleAccount(Long cloudAccountId) {
        CloudAccount account = cloudAccountRepository.findById(cloudAccountId)
                .orElseThrow(() -> new AccountBillingDefaultsException(HttpStatus.NOT_FOUND,
                        "That account no longer exists."));
        if (!canAccess(account, accountAccessHelper.getAllowedDbIds())) {
            throw new AccountBillingDefaultsException(HttpStatus.FORBIDDEN, "You don't have access to this account.");
        }
        return account;
    }

    /**
     * The rule the upload flow uses: admins limited to assigned accounts see only those,
     * and invoice-only accounts are open to every admin, since they hold no data.
     */
    private static boolean canAccess(CloudAccount account, Set<Long> allowed) {
        return account.isInvoiceOnly() || allowed == null || allowed.contains(account.getId());
    }

    private AccountBillingDefaultsDto toDto(CloudAccount account) {
        return toDto(account,
                defaultDiscountRepository.findByCloudAccountId(account.getId()).orElse(null),
                ruleRepository.findByCloudAccountIdOrderByIdAsc(account.getId()));
    }

    private static AccountBillingDefaultsDto.SavedRate toSavedRate(AccountPrivatePricingRule r) {
        return new AccountBillingDefaultsDto.SavedRate(
                r.getId(), r.getServiceName(), r.getRegionName(), r.getUsageType(),
                r.isLineScope(), r.getLineDescription(), r.scopeLabel(),
                r.getUnitRate(), r.getRateUnit(), r.isExcludeFromOverallDiscount(),
                r.getSourceInvoiceId(), r.getSavedAt() != null ? r.getSavedAt().toString() : null);
    }

    private static AccountBillingDefaultsDto toDto(CloudAccount account, AccountDefaultDiscount discount,
                                                   List<AccountPrivatePricingRule> rules) {
        List<AccountBillingDefaultsDto.SavedRate> rates = rules.stream()
                .map(AccountBillingDefaultsService::toSavedRate)
                .toList();
        return new AccountBillingDefaultsDto(
                account.getId(),
                account.getAccountName(),
                providerAccountId(account),
                account.getProvider(),
                account.getClient() != null ? account.getClient().getName() : null,
                account.isInvoiceOnly(),
                discount != null ? discount.getPercentage() : null,
                discount != null && discount.getUpdatedAt() != null ? discount.getUpdatedAt().toString() : null,
                rates);
    }

    private static String providerAccountId(CloudAccount account) {
        String provider = account.getProvider();
        if ("GCP".equalsIgnoreCase(provider)) return account.getGcpProjectId();
        if ("Azure".equalsIgnoreCase(provider)) return account.getAzureSubscriptionId();
        if (account.getAwsAccountId() != null) return account.getAwsAccountId();
        return account.getGcpProjectId() != null ? account.getGcpProjectId() : account.getAzureSubscriptionId();
    }
}

package com.xammer.billops.service;

import com.xammer.billops.domain.AccountDefaultDiscount;
import com.xammer.billops.domain.AccountPrivatePricingRule;
import com.xammer.billops.domain.Client;
import com.xammer.billops.domain.CloudAccount;
import com.xammer.billops.dto.InvoiceDto;
import com.xammer.billops.dto.PrivatePricingRequestDto;
import com.xammer.billops.dto.cur.CurAggregates;
import com.xammer.billops.repository.AccountDefaultDiscountRepository;
import com.xammer.billops.repository.AccountPrivatePricingRuleRepository;
import com.xammer.billops.repository.AppUserRepository;
import com.xammer.billops.repository.ClientRepository;
import com.xammer.billops.repository.CloudAccountRepository;
import com.xammer.billops.repository.CloudFrontPrivateRateRepository;
import com.xammer.billops.repository.DiscountRepository;
import com.xammer.billops.repository.InvoicePrivatePricingRepository;
import com.xammer.billops.repository.InvoiceRepository;
import com.xammer.billops.service.cdn.CloudFrontPricingService;
import com.xammer.billops.service.cur.CurInvoiceDataService;
import com.xammer.billops.service.upload.ParsedAwsBill;
import com.xammer.cloud.domain.Discount;
import com.xammer.cloud.domain.Invoice;
import com.xammer.cloud.domain.InvoiceLineItem;
import com.xammer.cloud.domain.InvoicePrivatePricing;
import com.xammer.cloud.domain.InvoiceSkippedDefaultRate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An account's saved private rates and default discount reach every new draft, and price
 * it exactly as applying the same rate and discount by hand would.
 *
 * <p>The equivalence is the promise: the saved defaults add no pricing logic of their own,
 * so the private-pricing shield and the Marketplace exclusion work on them unchanged.
 */
class InvoiceAccountDefaultsTest {

    private static final long ACCOUNT_DB_ID = 42L;
    private static final String ACCOUNT_ID = "605134457560";
    private static final String EC2 = "Amazon Elastic Compute Cloud";
    private static final String S3 = "Amazon Simple Storage Service";
    private static final String EC2_USAGE = "APS3-BoxUsage:m7i.xlarge";
    private static final String EC2_LINE = "$0.2121 per On Demand Linux m7i.xlarge Instance Hour";

    private InvoiceRepository invoiceRepository;
    private CurInvoiceDataService curInvoiceDataService;
    private AccountDefaultDiscountRepository defaultDiscountRepository;
    private AccountPrivatePricingRuleRepository ruleRepository;
    private InvoiceManagementService service;
    private CloudAccount account;
    private YearMonth month;

    @BeforeEach
    void setUp() {
        invoiceRepository = mock(InvoiceRepository.class);
        CloudAccountRepository cloudAccountRepository = mock(CloudAccountRepository.class);
        curInvoiceDataService = mock(CurInvoiceDataService.class);
        defaultDiscountRepository = mock(AccountDefaultDiscountRepository.class);
        ruleRepository = mock(AccountPrivatePricingRuleRepository.class);

        service = new InvoiceManagementService(
                invoiceRepository,
                cloudAccountRepository,
                mock(DiscountRepository.class),
                mock(BillingService.class),
                mock(GcpCostService.class),
                mock(AzureCostService.class),
                mock(AppUserRepository.class),
                mock(EmailService.class),
                mock(CloudFrontUsageService.class),
                mock(CloudFrontPrivateRateRepository.class),
                mock(InvoicePrivatePricingRepository.class),
                mock(CloudFrontPricingService.class),
                mock(ClientRepository.class),
                mock(RedisCacheService.class),
                mock(AccountAccessHelper.class),
                curInvoiceDataService,
                defaultDiscountRepository,
                ruleRepository);

        Client client = new Client();
        client.setId(7L);
        account = new CloudAccount();
        account.setId(ACCOUNT_DB_ID);
        account.setAwsAccountId(ACCOUNT_ID);
        account.setProvider("AWS");
        account.setAccountName("Omni TTL");
        account.setClient(client);

        when(cloudAccountRepository.findByAwsAccountIdOrGcpProjectIdOrAzureSubscriptionId(
                ACCOUNT_ID, ACCOUNT_ID, ACCOUNT_ID)).thenReturn(Optional.of(account));
        // Saving gives lines their ids, as the database does: a single-charge rate needs one.
        AtomicLong ids = new AtomicLong(1000);
        when(invoiceRepository.save(any(Invoice.class))).thenAnswer(inv -> {
            Invoice saved = inv.getArgument(0);
            saved.getLineItems().forEach(li -> { if (li.getId() == null) li.setId(ids.incrementAndGet()); });
            return saved;
        });

        // $212.10 of EC2 (1,000 hours) and $25 of S3, plus $5 of Marketplace, which is
        // billed and never discounted.
        month = YearMonth.now().minusMonths(2);
        reportHolds(
                new CurAggregates.ChargeEntry(EC2, "ap-south-1", EC2_USAGE, EC2_LINE, "Hrs", 1000, 212.10),
                new CurAggregates.ChargeEntry(S3, "ap-south-1", "APS3-TimedStorage-ByteHrs",
                        "$0.025 per GB-Mo", "GB-Mo", 1000, 25.00),
                new CurAggregates.ChargeEntry("AWS Marketplace", "global", "Marketplace-Subscription",
                        "Marketplace subscription", "Count", 1, 5.00));
    }

    private void reportHolds(CurAggregates.ChargeEntry... charges) {
        CurAggregates report = new CurAggregates();
        report.setCharges(List.of(charges));
        report.setMarketplace(5.0);
        when(curInvoiceDataService.ensureMonthLoaded(account, month, false)).thenReturn(report);
    }

    private Invoice generate() {
        return service.generateDraftInvoice(ACCOUNT_ID, month.getYear(), month.getMonthValue(), false,
                Invoice.DataSource.CUR);
    }

    private void accountHasDiscount(String pct) {
        AccountDefaultDiscount discount = new AccountDefaultDiscount();
        discount.setCloudAccount(account);
        discount.setPercentage(new BigDecimal(pct));
        when(defaultDiscountRepository.findByCloudAccountId(ACCOUNT_DB_ID)).thenReturn(Optional.of(discount));
    }

    private void accountHasRates(AccountPrivatePricingRule... rules) {
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(rules));
    }

    private AccountPrivatePricingRule rule(String service, String region, String usageType,
                                           String rate, String unit, boolean shield) {
        AccountPrivatePricingRule rule = new AccountPrivatePricingRule();
        rule.setCloudAccount(account);
        rule.setServiceName(service);
        rule.setRegionName(region);
        rule.setUsageType(usageType);
        rule.setUnitRate(new BigDecimal(rate));
        rule.setRateUnit(unit);
        rule.setExcludeFromOverallDiscount(shield);
        return rule;
    }

    private AccountPrivatePricingRule lineRule(String service, String region, String usageType, String description,
                                               String rate, String unit) {
        AccountPrivatePricingRule rule = rule(service, region, usageType, rate, unit, true);
        rule.setLineScope(true);
        rule.setLineDescription(description);
        return rule;
    }

    private static InvoiceLineItem lineFor(Invoice invoice, String service) {
        return invoice.getLineItems().stream().filter(l -> service.equals(l.getServiceName())).findFirst().orElseThrow();
    }

    // ── No defaults ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("an account with nothing saved gets the same draft as before")
    void nothingSavedChangesNothing() {
        Invoice draft = generate();

        assertThat(draft.getDiscounts()).isEmpty();
        assertThat(draft.getPrivatePricings()).isEmpty();
        assertThat(draft.getPreDiscountTotal()).isEqualByComparingTo("242.10");
        assertThat(draft.getDiscountAmount()).isEqualByComparingTo("0");
    }

    // ── Default discount ────────────────────────────────────────────────────

    @Test
    @DisplayName("the default discount is added as an Entire invoice discount and skips Marketplace")
    void defaultDiscountIsAnEntireInvoiceDiscount() {
        accountHasDiscount("10.00");

        Invoice draft = generate();

        assertThat(draft.getDiscounts()).hasSize(1);
        Discount discount = draft.getDiscounts().get(0);
        assertThat(discount.getServiceName()).isEqualTo("ALL");
        assertThat(discount.getPercentage()).isEqualByComparingTo("10.00");
        // Described exactly like one applied on the Discounts tab, so the PDF and merging
        // treat it the same.
        assertThat(discount.getDescription()).isEqualTo("10.00% Overall Bill Discount");
        assertThat(discount.getInvoice()).isSameAs(draft);
        // 10% of $237.10: the $5 Marketplace charge is never discounted.
        assertThat(draft.getDiscountAmount()).isEqualByComparingTo("23.71");
    }

    // ── Saved rates ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("a saved shielded rate reprices its lines and stays outside the default discount")
    void savedRateIsShieldedFromTheDefaultDiscount() {
        accountHasDiscount("10.00");
        accountHasRates(rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", true));

        Invoice draft = generate();

        InvoiceLineItem ec2 = lineFor(draft, EC2);
        assertThat(ec2.getCost()).isEqualByComparingTo("150.0000"); // 1,000 hours at $0.15
        assertThat(ec2.getOriginalCost()).isEqualByComparingTo("212.10");
        assertThat(draft.getPrivatePricings()).hasSize(1);
        assertThat(draft.getPrivatePricings().get(0).isExcludeFromOverallDiscount()).isTrue();
        assertThat(draft.getPreDiscountTotal()).isEqualByComparingTo("180.00");
        assertThat(draft.getDiscountShieldedTotal()).isEqualByComparingTo("150.00");
        // Only the $25 of S3 is discountable: not the shielded EC2, not Marketplace.
        assertThat(draft.getDiscountAmount()).isEqualByComparingTo("2.50");
    }

    @Test
    @DisplayName("saved defaults give the same draft as applying the rate and discount by hand")
    void savedDefaultsMatchApplyingThemByHand() {
        // By hand: a plain draft, then the rate, then the discount.
        Invoice manual = generate();
        manual.setId(500L);
        when(invoiceRepository.findById(500L)).thenReturn(Optional.of(manual));
        PrivatePricingRequestDto request = new PrivatePricingRequestDto();
        request.setServiceName(EC2);
        request.setRegionName("ap-south-1");
        request.setUsageType(EC2_USAGE);
        request.setUnitRate(new BigDecimal("0.15"));
        request.setRateUnit("Hrs");
        request.setExcludeFromOverallDiscount(true);
        service.applyPrivatePricing(500L, request);
        service.applyDiscountToInvoice(500L, "ALL", new BigDecimal("10"));

        // Saved: the same rate and discount, applied as the draft is built.
        accountHasDiscount("10.00");
        accountHasRates(rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", true));
        Invoice saved = generate();

        assertThat(saved.getPreDiscountTotal()).isEqualByComparingTo(manual.getPreDiscountTotal());
        assertThat(saved.getDiscountShieldedTotal()).isEqualByComparingTo(manual.getDiscountShieldedTotal());
        assertThat(saved.getPrivatePricedTotal()).isEqualByComparingTo(manual.getPrivatePricedTotal());
        assertThat(saved.getDiscountAmount()).isEqualByComparingTo(manual.getDiscountAmount());
        assertThat(saved.getTaxAmount()).isEqualByComparingTo(manual.getTaxAmount());
        assertThat(saved.getAmount()).isEqualByComparingTo(manual.getAmount());
        assertThat(saved.getPrivatePricings().get(0).getDescription())
                .isEqualTo(manual.getPrivatePricings().get(0).getDescription());
    }

    @Test
    @DisplayName("an unshielded saved rate lets the default discount reach it, as by hand")
    void unshieldedSavedRateIsDiscounted() {
        accountHasDiscount("10.00");
        accountHasRates(rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", false));

        Invoice draft = generate();

        // 10% of $175 ($150 EC2 at the rate + $25 S3); Marketplace still excluded.
        assertThat(draft.getDiscountShieldedTotal()).isEqualByComparingTo("0");
        assertThat(draft.getDiscountAmount()).isEqualByComparingTo("17.50");
    }

    @Test
    @DisplayName("a saved rate with nothing to price this month is skipped and recorded, and the draft is still made")
    void unmatchedSavedRateIsSkipped() {
        accountHasDiscount("10.00");
        AccountPrivatePricingRule cloudFront = rule("Amazon CloudFront", null, null, "0.085", "GB", true);
        cloudFront.setId(11L);
        accountHasRates(cloudFront, rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", true));

        Invoice draft = generate();

        assertThat(draft.getPrivatePricings()).hasSize(1);
        assertThat(draft.getPrivatePricings().get(0).getServiceName()).isEqualTo(EC2);
        assertThat(lineFor(draft, S3).getCost()).isEqualByComparingTo("25.00");
        assertThat(draft.getDiscounts()).hasSize(1);

        assertThat(draft.getSkippedDefaultRates()).hasSize(1);
        InvoiceSkippedDefaultRate skipped = draft.getSkippedDefaultRates().get(0);
        assertThat(skipped.getInvoice()).isSameAs(draft);
        assertThat(skipped.getRuleId()).isEqualTo(11L);
        assertThat(skipped.getScopeLabel()).isEqualTo("Amazon CloudFront");
        assertThat(skipped.getUnitRate()).isEqualByComparingTo("0.085");
        assertThat(skipped.getRateUnit()).isEqualTo("GB");
        assertThat(skipped.getReason()).isEqualTo("No charges on this invoice match Amazon CloudFront.");
    }

    @Test
    @DisplayName("rates from the saved ones are marked, and the draft page gets them with what was skipped")
    void appliedAndSkippedReachTheDraftPage() {
        accountHasRates(
                rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", true),
                lineRule(S3, "ap-south-1", "APS3-TimedStorage-ByteHrs", "$0.025 per GB - first 50 TB", "0.02", "GB-Mo"));

        InvoiceDto dto = InvoiceDto.fromEntity(generate());

        assertThat(dto.getPrivatePricing()).extracting(InvoiceDto.PrivatePricingDto::isFromAccountDefault)
                .containsExactly(true);
        assertThat(dto.getSkippedDefaultRates()).hasSize(1);
        InvoiceDto.SkippedDefaultRateDto skipped = dto.getSkippedDefaultRates().get(0);
        assertThat(skipped.isLineScope()).isTrue();
        assertThat(skipped.getScopeLabel())
                .isEqualTo(S3 + " · ap-south-1 · APS3-TimedStorage-ByteHrs · $0.025 per GB - first 50 TB");
        assertThat(skipped.getReason()).isEqualTo("No charge on this draft matches it.");
    }

    @Test
    @DisplayName("a rate applied by hand is not marked as saved")
    void manualRateIsNotMarked() {
        Invoice draft = generate();
        draft.setId(500L);
        when(invoiceRepository.findById(500L)).thenReturn(Optional.of(draft));
        PrivatePricingRequestDto request = new PrivatePricingRequestDto();
        request.setServiceName(EC2);
        request.setUnitRate(new BigDecimal("0.15"));
        request.setRateUnit("Hrs");
        service.applyPrivatePricing(500L, request);

        assertThat(draft.getPrivatePricings().get(0).isFromAccountDefault()).isFalse();
        assertThat(draft.getSkippedDefaultRates()).isEmpty();
    }

    // ── Saved single-charge rates ───────────────────────────────────────────

    @Test
    @DisplayName("a saved single-charge rate prices the one line with the same service, region, usage type and description")
    void singleChargeRatePricesItsLine() {
        accountHasDiscount("10.00");
        // Case and spacing differ from the line, as they can between ingestion paths.
        accountHasRates(lineRule(EC2.toUpperCase(), " ap-south-1 ", EC2_USAGE, EC2_LINE.toLowerCase(), "0.15", "Hrs"));

        Invoice draft = generate();

        InvoiceLineItem ec2 = lineFor(draft, EC2);
        assertThat(ec2.getCost()).isEqualByComparingTo("150.0000");
        assertThat(draft.getPrivatePricings()).hasSize(1);
        InvoicePrivatePricing pricing = draft.getPrivatePricings().get(0);
        assertThat(pricing.isLineScope()).isTrue();
        assertThat(pricing.getLineItemId()).isEqualTo(ec2.getId());
        assertThat(pricing.isFromAccountDefault()).isTrue();
        assertThat(draft.getSkippedDefaultRates()).isEmpty();
        // Shielded like a hand-applied single-charge rate: only S3 is discounted.
        assertThat(draft.getDiscountAmount()).isEqualByComparingTo("2.50");
    }

    @Test
    @DisplayName("a saved single-charge rate whose description has changed is skipped and recorded")
    void singleChargeWithNoMatchIsSkipped() {
        accountHasRates(lineRule(EC2, "ap-south-1", EC2_USAGE, "$0.2200 per On Demand Linux m7i.xlarge Instance Hour",
                "0.15", "Hrs"));

        Invoice draft = generate();

        assertThat(lineFor(draft, EC2).getCost()).isEqualByComparingTo("212.10");
        assertThat(draft.getPrivatePricings()).isEmpty();
        assertThat(draft.getSkippedDefaultRates()).extracting(InvoiceSkippedDefaultRate::getReason)
                .containsExactly("No charge on this draft matches it.");
    }

    @Test
    @DisplayName("a saved single-charge rate matching several lines is applied to none of them")
    void singleChargeMatchingSeveralIsSkipped() {
        reportHolds(
                new CurAggregates.ChargeEntry(EC2, "ap-south-1", EC2_USAGE, EC2_LINE, "Hrs", 1000, 212.10),
                new CurAggregates.ChargeEntry(EC2, "ap-south-1", EC2_USAGE, EC2_LINE, "Hrs", 10, 2.12));
        accountHasRates(lineRule(EC2, "ap-south-1", EC2_USAGE, EC2_LINE, "0.15", "Hrs"));

        Invoice draft = generate();

        assertThat(draft.getLineItems()).allSatisfy(li -> assertThat(li.isPrivatelyPriced()).isFalse());
        assertThat(draft.getSkippedDefaultRates()).extracting(InvoiceSkippedDefaultRate::getReason)
                .containsExactly("2 charges on this draft match it, so it wasn't applied to any of them.");
    }

    @Test
    @DisplayName("a saved single-charge rate under a saved usage-type rate is skipped as an overlap")
    void singleChargeOverlappingALevelRateIsSkipped() {
        accountHasRates(
                rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", true),
                lineRule(EC2, "ap-south-1", EC2_USAGE, EC2_LINE, "0.10", "Hrs"));

        Invoice draft = generate();

        assertThat(lineFor(draft, EC2).getCost()).isEqualByComparingTo("150.0000"); // the first one won
        assertThat(draft.getSkippedDefaultRates()).hasSize(1);
        assertThat(draft.getSkippedDefaultRates().get(0).getReason()).startsWith("These charges are already priced by");
    }

    // ── Upload draft ────────────────────────────────────────────────────────

    @Test
    @DisplayName("a draft from an uploaded bill gets the account's defaults too")
    void uploadedDraftGetsDefaults() {
        accountHasDiscount("10.00");
        accountHasRates(rule(EC2, "ap-south-1", EC2_USAGE, "0.15", "Hrs", true));

        ParsedAwsBill bill = new ParsedAwsBill();
        bill.getLines().add(new ParsedAwsBill.Line("Amazon Web Services, Inc.", EC2, "ap-south-1", EC2_USAGE,
                "$0.2121 per On Demand Linux m7i.xlarge Instance Hour", "1000", "Hrs",
                new BigDecimal("212.10"), false, false));
        bill.getLines().add(new ParsedAwsBill.Line("Amazon Web Services, Inc.", S3, "ap-south-1",
                "APS3-TimedStorage-ByteHrs", "$0.025 per GB-Mo", "1000", "GB-Mo",
                new BigDecimal("25.00"), false, false));

        Invoice draft = service.createDraftFromUploadedBill(account, month, false, bill, "bill.pdf", 1L);

        assertThat(lineFor(draft, EC2).getCost()).isEqualByComparingTo("150.0000");
        assertThat(draft.getDiscounts()).extracting(Discount::getServiceName).containsExactly("ALL");
        assertThat(draft.getDiscountAmount()).isEqualByComparingTo("2.50");
    }
}

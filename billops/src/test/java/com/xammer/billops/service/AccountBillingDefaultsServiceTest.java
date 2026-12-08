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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * "Save as account default" replaces the saved rates with exactly what is on the invoice,
 * and the default discount is validated and scoped to accounts the admin may bill.
 */
class AccountBillingDefaultsServiceTest {

    private static final long ACCOUNT_DB_ID = 42L;

    private CloudAccountRepository cloudAccountRepository;
    private InvoiceRepository invoiceRepository;
    private AccountDefaultDiscountRepository discountRepository;
    private AccountPrivatePricingRuleRepository ruleRepository;
    private AccountAccessHelper accountAccessHelper;
    private AccountBillingDefaultsService service;
    private CloudAccount account;

    @BeforeEach
    void setUp() {
        cloudAccountRepository = mock(CloudAccountRepository.class);
        invoiceRepository = mock(InvoiceRepository.class);
        discountRepository = mock(AccountDefaultDiscountRepository.class);
        ruleRepository = mock(AccountPrivatePricingRuleRepository.class);
        accountAccessHelper = mock(AccountAccessHelper.class);
        service = new AccountBillingDefaultsService(cloudAccountRepository, invoiceRepository,
                discountRepository, ruleRepository, accountAccessHelper);

        account = new CloudAccount();
        account.setId(ACCOUNT_DB_ID);
        account.setAwsAccountId("605134457560");
        account.setProvider("AWS");
        account.setAccountName("Omni TTL");
        when(cloudAccountRepository.findById(ACCOUNT_DB_ID)).thenReturn(Optional.of(account));
        when(accountAccessHelper.getAllowedDbIds()).thenReturn(null); // a primary admin
    }

    private static InvoicePrivatePricing pricing(Long id, String service, String region, String usageType,
                                                 Long lineItemId, String rate, String unit, boolean shield) {
        InvoicePrivatePricing p = new InvoicePrivatePricing();
        p.setId(id);
        p.setServiceName(service);
        p.setRegionName(region);
        p.setUsageType(usageType);
        p.setLineItemId(lineItemId);
        p.setUnitRate(new BigDecimal(rate));
        p.setRateUnit(unit);
        p.setExcludeFromOverallDiscount(shield);
        return p;
    }

    private static final String EC2 = "Amazon Elastic Compute Cloud";
    private static final String S3 = "Amazon Simple Storage Service";
    private static final String S3_USAGE = "APS3-TimedStorage-ByteHrs";
    private static final String S3_TIER = "$0.025 per GB - first 50 TB / month of storage used";

    private static InvoiceLineItem line(long id, String service, String region, String usageType, String description) {
        InvoiceLineItem item = new InvoiceLineItem();
        item.setId(id);
        item.setServiceName(service);
        item.setRegionName(region);
        item.setUsageType(usageType);
        item.setResourceName(description);
        return item;
    }

    private static AccountPrivatePricingRule savedRule(long id, String service, String region, String usageType) {
        AccountPrivatePricingRule rule = new AccountPrivatePricingRule();
        rule.setId(id);
        rule.setServiceName(service);
        rule.setRegionName(region);
        rule.setUsageType(usageType);
        rule.setUnitRate(new BigDecimal("0.10"));
        return rule;
    }

    /**
     * A draft with three rates: CloudFront (level), EC2 in one region (level), and one S3
     * storage tier (single charge on line 99).
     */
    private Invoice draftWithRates() {
        Invoice invoice = new Invoice();
        invoice.setId(500L);
        invoice.setCloudAccount(account);
        invoice.setLineItems(new ArrayList<>(List.of(
                line(98L, S3, "ap-south-1", S3_USAGE, "$0.024 per GB - next 450 TB / month of storage used"),
                line(99L, S3, "ap-south-1", S3_USAGE, S3_TIER))));
        invoice.setPrivatePricings(new ArrayList<>(List.of(
                pricing(2L, "Amazon CloudFront", null, "DataTransfer-Out-Bytes", null, "0.085", "GB", false),
                pricing(1L, EC2, "ap-south-1", null, null, "0.15", "Hrs", true),
                pricing(3L, S3, null, null, 99L, "0.02", "GB-Mo", true))));
        when(invoiceRepository.findById(500L)).thenReturn(Optional.of(invoice));
        return invoice;
    }

    @SuppressWarnings("unchecked")
    private List<AccountPrivatePricingRule> savedRules() {
        ArgumentCaptor<List<AccountPrivatePricingRule>> saved = ArgumentCaptor.forClass(List.class);
        verify(ruleRepository).saveAll(saved.capture());
        return saved.getValue();
    }

    // ── Save as account default ─────────────────────────────────────────────

    @Test
    @DisplayName("with nothing chosen, every rate is saved, single-charge ones included, and the old ones go")
    void savingEverythingReplacesTheAccountsRates() {
        draftWithRates();
        AccountPrivatePricingRule removedEarlier = savedRule(50L, "Amazon Relational Database Service", null, null);
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(removedEarlier));

        AccountBillingDefaultsDto.SavedFromInvoice result = service.saveRatesFromInvoice(500L, null, null);

        // The rate the admin removed from this draft is no longer saved.
        verify(ruleRepository).deleteAll(List.of(removedEarlier));

        List<AccountPrivatePricingRule> rules = savedRules();
        assertThat(rules).extracting(AccountPrivatePricingRule::getServiceName)
                .containsExactly(EC2, "Amazon CloudFront", S3); // by id
        AccountPrivatePricingRule ec2 = rules.get(0);
        assertThat(ec2.getCloudAccount()).isSameAs(account);
        assertThat(ec2.isLineScope()).isFalse();
        assertThat(ec2.getRegionName()).isEqualTo("ap-south-1");
        assertThat(ec2.getUsageType()).isNull();
        assertThat(ec2.getUnitRate()).isEqualByComparingTo("0.15");
        assertThat(ec2.getRateUnit()).isEqualTo("Hrs");
        assertThat(ec2.isExcludeFromOverallDiscount()).isTrue();
        assertThat(ec2.getSourceInvoiceId()).isEqualTo(500L);
        assertThat(rules.get(1).isExcludeFromOverallDiscount()).isFalse();

        // The single charge is saved by what identifies its line on the bill.
        AccountPrivatePricingRule tier = rules.get(2);
        assertThat(tier.isLineScope()).isTrue();
        assertThat(tier.getRegionName()).isEqualTo("ap-south-1");
        assertThat(tier.getUsageType()).isEqualTo(S3_USAGE);
        assertThat(tier.getLineDescription()).isEqualTo(S3_TIER);
        assertThat(tier.getUnitRate()).isEqualByComparingTo("0.02");

        assertThat(result.saved()).isEqualTo(3);
        assertThat(result.kept()).isZero();
        assertThat(result.removed()).isEqualTo(1);
    }

    @Test
    @DisplayName("only the ticked rates are saved, and a saved rate the admin ticked to keep stays")
    void savingTheTickedRatesAndKeepingOne() {
        draftWithRates();
        AccountPrivatePricingRule rds = savedRule(50L, "Amazon Relational Database Service", null, null);
        AccountPrivatePricingRule lambda = savedRule(51L, "AWS Lambda", null, null);
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(rds, lambda));

        AccountBillingDefaultsDto.SavedFromInvoice result =
                service.saveRatesFromInvoice(500L, List.of(3L), List.of(50L));

        verify(ruleRepository).deleteAll(List.of(lambda));
        assertThat(savedRules()).extracting(AccountPrivatePricingRule::getServiceName).containsExactly(S3);
        assertThat(result.saved()).isEqualTo(1);
        assertThat(result.kept()).isEqualTo(1);
        assertThat(result.removed()).isEqualTo(1);
    }

    @Test
    @DisplayName("a saved rate with the same scope as a ticked one is replaced, not counted as removed")
    void sameScopeIsReplaced() {
        draftWithRates();
        AccountPrivatePricingRule oldEc2 = savedRule(50L, EC2, "AP-SOUTH-1", null);
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(oldEc2));

        AccountBillingDefaultsDto.SavedFromInvoice result = service.saveRatesFromInvoice(500L, List.of(1L), null);

        verify(ruleRepository).deleteAll(List.of(oldEc2));
        assertThat(savedRules()).extracting(AccountPrivatePricingRule::getUnitRate)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("0.15"));
        assertThat(result.removed()).isZero();
    }

    @Test
    @DisplayName("keeping a saved rate that covers the same charges as a ticked one is refused")
    void overlappingChoicesAreRefused() {
        draftWithRates();
        // EC2 in every region overlaps the draft's EC2 in ap-south-1.
        AccountPrivatePricingRule allEc2 = savedRule(50L, EC2, null, null);
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(allEc2));

        assertThatThrownBy(() -> service.saveRatesFromInvoice(500L, List.of(1L), List.of(50L)))
                .isInstanceOf(AccountBillingDefaultsException.class)
                .hasMessage("\"Amazon Elastic Compute Cloud\" and \"Amazon Elastic Compute Cloud · ap-south-1\""
                        + " cover the same charges, so only one of them can be saved. Untick one.")
                .extracting(e -> ((AccountBillingDefaultsException) e).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);
        verify(ruleRepository, never()).deleteAll(any());
        verify(ruleRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("a single charge under a kept usage-type rate overlaps it")
    void singleChargeUnderAUsageTypeOverlaps() {
        draftWithRates();
        AccountPrivatePricingRule s3Storage = savedRule(50L, S3, "ap-south-1", S3_USAGE);
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(s3Storage));

        assertThatThrownBy(() -> service.saveRatesFromInvoice(500L, List.of(3L), List.of(50L)))
                .isInstanceOf(AccountBillingDefaultsException.class)
                .hasMessageContaining("cover the same charges");
    }

    @Test
    @DisplayName("a rate that isn't on the draft, or a saved rate that doesn't exist, is refused")
    void unknownIdsAreRefused() {
        draftWithRates();

        assertThatThrownBy(() -> service.saveRatesFromInvoice(500L, List.of(77L), null))
                .isInstanceOf(AccountBillingDefaultsException.class)
                .hasMessage("One of those rates is no longer on this draft. Reload and try again.");
        assertThatThrownBy(() -> service.saveRatesFromInvoice(500L, List.of(1L), List.of(88L)))
                .isInstanceOf(AccountBillingDefaultsException.class)
                .hasMessage("One of the saved rates no longer exists. Reload and try again.");
        verify(ruleRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("a single-charge rate whose line is gone can't be saved")
    void singleChargeWithoutItsLineIsRefused() {
        Invoice invoice = draftWithRates();
        invoice.getLineItems().removeIf(li -> li.getId() == 99L);

        assertThatThrownBy(() -> service.saveRatesFromInvoice(500L, List.of(3L), null))
                .isInstanceOf(AccountBillingDefaultsException.class)
                .hasMessage("\"Amazon Simple Storage Service · charge #99\" can't be saved: "
                        + "its charge is no longer on this draft.");
    }

    @Test
    @DisplayName("an invoice with no rates clears the saved ones")
    void savingAnInvoiceWithNoRatesClearsThem() {
        Invoice invoice = new Invoice();
        invoice.setId(500L);
        invoice.setCloudAccount(account);
        when(invoiceRepository.findById(500L)).thenReturn(Optional.of(invoice));

        AccountBillingDefaultsDto.SavedFromInvoice result = service.saveRatesFromInvoice(500L, null, null);

        assertThat(savedRules()).isEmpty();
        assertThat(result.saved()).isZero();
    }

    // ── The dialog's list ───────────────────────────────────────────────────

    @Test
    @DisplayName("the preview lists the draft's rates, marks replacements, and lists the other saved rates")
    void previewListsDraftAndOtherSavedRates() {
        Invoice invoice = draftWithRates();
        // A second line with the tier's description: that single charge can't be told apart.
        invoice.getLineItems().add(line(100L, S3, "ap-south-1", S3_USAGE, S3_TIER));
        AccountPrivatePricingRule oldEc2 = savedRule(50L, EC2, "ap-south-1", null);
        AccountPrivatePricingRule rds = savedRule(51L, "Amazon Relational Database Service", null, null);
        when(ruleRepository.findByCloudAccountIdOrderByIdAsc(ACCOUNT_DB_ID)).thenReturn(List.of(oldEc2, rds));

        AccountBillingDefaultsDto.SavePreview preview = service.previewSaveFromInvoice(500L);

        assertThat(preview.savedRateCount()).isEqualTo(2);
        assertThat(preview.draftRates()).extracting(AccountBillingDefaultsDto.DraftRate::pricingId)
                .containsExactly(1L, 2L, 3L);
        AccountBillingDefaultsDto.DraftRate ec2 = preview.draftRates().get(0);
        assertThat(ec2.saveable()).isTrue();
        assertThat(ec2.replacesSaved()).isTrue();
        assertThat(preview.draftRates().get(1).replacesSaved()).isFalse();
        AccountBillingDefaultsDto.DraftRate tier = preview.draftRates().get(2);
        assertThat(tier.lineScope()).isTrue();
        assertThat(tier.saveable()).isFalse();
        assertThat(tier.reason()).isEqualTo(
                "another charge on this draft has the same description, so other drafts couldn't tell them apart.");

        assertThat(preview.otherSavedRates()).extracting(AccountBillingDefaultsDto.SavedRate::id).containsExactly(51L);
        verify(ruleRepository, never()).saveAll(any());
        verify(ruleRepository, never()).deleteAll(any());
    }

    // ── Default discount ────────────────────────────────────────────────────

    @Test
    @DisplayName("a discount is stored at two decimals")
    void setsTheDiscount() {
        service.setDiscount(ACCOUNT_DB_ID, new BigDecimal("12.5"));

        ArgumentCaptor<AccountDefaultDiscount> saved = ArgumentCaptor.forClass(AccountDefaultDiscount.class);
        verify(discountRepository).save(saved.capture());
        assertThat(saved.getValue().getCloudAccount()).isSameAs(account);
        assertThat(saved.getValue().getPercentage()).isEqualByComparingTo("12.50");
        assertThat(saved.getValue().getPercentage().scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("zero clears the discount")
    void zeroClearsTheDiscount() {
        AccountDefaultDiscount existing = new AccountDefaultDiscount();
        existing.setCloudAccount(account);
        existing.setPercentage(new BigDecimal("10.00"));
        when(discountRepository.findByCloudAccountId(ACCOUNT_DB_ID)).thenReturn(Optional.of(existing));

        service.setDiscount(ACCOUNT_DB_ID, BigDecimal.ZERO);

        verify(discountRepository).delete(existing);
        verify(discountRepository, never()).save(any());
    }

    @Test
    @DisplayName("a discount over 100 or below 0 is refused")
    void outOfRangeDiscountIsRefused() {
        for (String pct : List.of("100.01", "-1")) {
            assertThatThrownBy(() -> service.setDiscount(ACCOUNT_DB_ID, new BigDecimal(pct)))
                    .isInstanceOf(AccountBillingDefaultsException.class)
                    .hasMessage("Discount must be between 0 and 100 percent.")
                    .extracting(e -> ((AccountBillingDefaultsException) e).getStatus())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
        verify(discountRepository, never()).save(any());
    }

    // ── Access ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("an admin limited to other accounts can't change this one, or see it in the list")
    void limitedAdminCannotTouchOtherAccounts() {
        when(accountAccessHelper.getAllowedDbIds()).thenReturn(Set.of(1L));
        when(cloudAccountRepository.findAllIncludingInvoiceOnly()).thenReturn(List.of(account));

        assertThatThrownBy(() -> service.setDiscount(ACCOUNT_DB_ID, new BigDecimal("10")))
                .isInstanceOf(AccountBillingDefaultsException.class)
                .extracting(e -> ((AccountBillingDefaultsException) e).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(service.listAccounts()).isEmpty();
        verify(discountRepository, never()).save(any());
    }

    @Test
    @DisplayName("the list shows every account with its discount and saved rates")
    void listShowsDefaults() {
        CloudAccount invoiceOnly = new CloudAccount();
        invoiceOnly.setId(43L);
        invoiceOnly.setAwsAccountId("080310056820");
        invoiceOnly.setProvider("AWS");
        invoiceOnly.setAccountName("GSA Electronics");
        invoiceOnly.setStatus(CloudAccount.STATUS_INVOICE_ONLY);
        when(cloudAccountRepository.findAllIncludingInvoiceOnly()).thenReturn(List.of(account, invoiceOnly));

        AccountDefaultDiscount discount = new AccountDefaultDiscount();
        discount.setCloudAccount(account);
        discount.setPercentage(new BigDecimal("10.00"));
        when(discountRepository.findAll()).thenReturn(List.of(discount));
        AccountPrivatePricingRule rule = new AccountPrivatePricingRule();
        rule.setId(5L);
        rule.setCloudAccount(account);
        rule.setServiceName("Amazon Elastic Compute Cloud");
        rule.setRegionName("ap-south-1");
        rule.setUnitRate(new BigDecimal("0.15"));
        when(ruleRepository.findAll(any(org.springframework.data.domain.Sort.class))).thenReturn(List.of(rule));

        List<AccountBillingDefaultsDto> list = service.listAccounts();

        assertThat(list).extracting(AccountBillingDefaultsDto::accountName).containsExactly("GSA Electronics", "Omni TTL");
        AccountBillingDefaultsDto gsa = list.get(0);
        assertThat(gsa.invoiceOnly()).isTrue();
        assertThat(gsa.discountPercent()).isNull();
        assertThat(gsa.rates()).isEmpty();
        AccountBillingDefaultsDto omni = list.get(1);
        assertThat(omni.accountId()).isEqualTo("605134457560");
        assertThat(omni.discountPercent()).isEqualByComparingTo("10.00");
        assertThat(omni.rates()).extracting(AccountBillingDefaultsDto.SavedRate::scopeLabel)
                .containsExactly("Amazon Elastic Compute Cloud · ap-south-1");
    }
}

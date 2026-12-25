package com.xammer.cloud.dto.autospotting.v2;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code GET /api/autospotting/v2/accounts/{accountId}/cost}: what the customer would pay on On-Demand, what
 * they pay now and what they save, per group and for the account, for today, the month so far and the projected
 * month (UTC). Every figure is an ESTIMATE (instance-hours the reconciler recorded, priced at the current list
 * On-Demand and latest Spot rates); it never enters the ledger. Money is a decimal string with its currency.
 * An unknown price is {@code NOT_PRICED} with a reason, never 0. A group with some instances of unknown type is
 * priced from the hours that can be priced, and {@code coveragePercent} says how many of its hours that is.
 */
public record CostViewDto(String currency, String basis, Instant asOf, Map<String, Figure> account,
                          List<GroupCost> groups, List<Unpriced> unpricedGroups, Ledger ledger) {

    public static final String TODAY = "TODAY";
    public static final String MONTH_TO_DATE = "MONTH_TO_DATE";
    public static final String PROJECTED_MONTH = "PROJECTED_MONTH";
    public static final String ESTIMATE = "ESTIMATE";
    public static final String PRICED = "PRICED";
    public static final String NOT_PRICED = "NOT_PRICED";

    public record Money(String amount, String currency) {
    }

    /** One period. {@code status} is PRICED (all money fields set) or NOT_PRICED (money null, {@code reason} set). */
    public record Figure(String status, String basis, String reason, Money onDemandCost, Money youPay, Money saved,
                         BigDecimal savedPercent, Instant asOf, BigDecimal coveragePercent, BigDecimal pricedHours,
                         BigDecimal totalHours) {
        /** A figure with no coverage information (kept for callers that do not track hours). */
        public Figure(String status, String basis, String reason, Money onDemandCost, Money youPay, Money saved,
                      BigDecimal savedPercent, Instant asOf) {
            this(status, basis, reason, onDemandCost, youPay, saved, savedPercent, asOf, null, null, null);
        }
    }

    /** A range total with one entry per UTC day; money is null and {@code reason} set when NOT_PRICED. */
    public record Range(String status, String basis, String reason, Money onDemandCost, Money youPay, Money saved,
                        BigDecimal savedPercent, List<CostDay> days, BigDecimal coveragePercent,
                        BigDecimal pricedHours, BigDecimal totalHours) {
        public Range(String status, String basis, String reason, Money onDemandCost, Money youPay, Money saved,
                     BigDecimal savedPercent, List<CostDay> days) {
            this(status, basis, reason, onDemandCost, youPay, saved, savedPercent, days, null, null, null);
        }
    }

    public record CostDay(String day, Money onDemandCost, Money youPay, Money saved) {
    }

    /** {@code removed} is true for a group whose Auto Scaling group is gone from AWS (its past savings still count). */
    public record GroupCost(UUID groupId, String groupKey, Map<String, Figure> periods, boolean removed) {
        public GroupCost(UUID groupId, String groupKey, Map<String, Figure> periods) {
            this(groupId, groupKey, periods, false);
        }
    }

    public record Unpriced(UUID groupId, String groupKey, String reason) {
    }

    /** The ledger's accruing figure for the month; {@code mtd} null with a {@code reason} when it is not tracked. */
    public record Ledger(boolean enabled, Money mtd, String label, String reason) {
    }
}

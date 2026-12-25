package com.xammer.cloud.dto.autospotting.v2;

import com.xammer.cloud.service.autospotting.spi.EligibilityResult;

import java.util.List;
import java.util.UUID;

/**
 * One row of the group list and the head of the group detail (design-core.md §11, design-ux-ops.md
 * §4). A DTO, never a JPA entity (FR-SEC-02, AC-SEC-04). {@code id} is the {@code spot_group} id and
 * is null for a group XamOps has no row for yet.
 *
 * <p><strong>Savings.</strong> {@code monthlySavings} is a number only when every price input was
 * priced; otherwise it is null and {@code savingsUnknown} is true with {@code savingsLabel}
 * {@code "Not priced"}. An unknown price is never 0 (AC-PLN-09, FR-PRC-02). A group with no savings
 * to show (no profile runs Spot at its size) has {@code savingsUnknown=false} and a null amount.
 *
 * @param blockers     the eligibility blockers (Enable is disabled when any exists, with its reason)
 * @param warnings     the eligibility warnings (each needs acknowledgment at confirm)
 * @param deferred     checks LIST mode did not run, shown as "Checked at plan"
 * @param stateView    the group's state as the spine row says it, the same object the detail and Analytics carry;
 *                     null for a group XamOps has no row for
 * @param removedFromAws true for a group XamOps managed whose cloud group no longer exists (listed from the spine)
 * @param enableBlockedBy the code of the first blocker, or null when Enable is available
 */
public record GroupRowDto(
        UUID id,
        String provider,
        String groupKey,
        String location,
        String name,
        String state,
        boolean managed,
        boolean externalSpot,
        Integer desired,
        Integer min,
        Integer max,
        String instanceType,
        boolean enableAllowed,
        String enableBlockedBy,
        List<CheckDto> blockers,
        List<CheckDto> warnings,
        List<CheckDto> deferred,
        Double monthlySavings,
        boolean savingsUnknown,
        String savingsLabel,
        GroupStateView stateView,
        boolean removedFromAws) {

    /** The label shown when a price is unknown (never 0). */
    public static final String NOT_PRICED = "Not priced";
    /** The label on a priced figure. */
    public static final String ESTIMATE = "Estimate";

    /** A row without state view or removal flag (a group XamOps has no row for). */
    public GroupRowDto(UUID id, String provider, String groupKey, String location, String name, String state,
                       boolean managed, boolean externalSpot, Integer desired, Integer min, Integer max,
                       String instanceType, boolean enableAllowed, String enableBlockedBy, List<CheckDto> blockers,
                       List<CheckDto> warnings, List<CheckDto> deferred, Double monthlySavings,
                       boolean savingsUnknown, String savingsLabel) {
        this(id, provider, groupKey, location, name, state, managed, externalSpot, desired, min, max, instanceType,
                enableAllowed, enableBlockedBy, blockers, warnings, deferred, monthlySavings, savingsUnknown,
                savingsLabel, null, false);
    }

    public GroupRowDto {
        blockers = blockers == null ? List.of() : List.copyOf(blockers);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        deferred = deferred == null ? List.of() : List.copyOf(deferred);
    }

    /** The same row with the state of the spine row {@code g} (the one source of a group's state). */
    public GroupRowDto withState(com.xammer.cloud.domain.autospotting.SpotGroup g) {
        if (g == null) {
            return this;
        }
        GroupStateView view = GroupStateView.of(g);
        return new GroupRowDto(id, provider, groupKey, location, name, view.state(), managed, externalSpot, desired,
                min, max, instanceType, enableAllowed, enableBlockedBy, blockers, warnings, deferred, monthlySavings,
                savingsUnknown, savingsLabel, view, removedFromAws);
    }

    /**
     * The row the spine alone can show: a group XamOps managed whose cloud group is gone. Nothing is read from the
     * cloud, so there is no forecast, no eligibility and no instance type; {@code state} is the row's own state.
     */
    public static GroupRowDto fromSpine(com.xammer.cloud.domain.autospotting.SpotGroup row, boolean removedFromAws) {
        String key = row.getGroupKey();
        // AWS keys are region/name; GCP keys are project/location/name (design-core.md §9.1).
        String[] parts = key.split("/");
        String location = parts.length == 3 ? parts[1] : parts.length == 2 ? parts[0] : null;
        String name = parts[parts.length - 1];
        GroupRowDto base = of(row.getId(), row.getProvider().name(), key, location, name, row.getState().name(), true,
                false, null, null, null, null, new EligibilityResult(List.of(), List.of(), List.of()), null, false);
        GroupStateView view = GroupStateView.of(row);
        return new GroupRowDto(base.id, base.provider, base.groupKey, base.location, base.name, base.state, true,
                false, null, null, null, null, !removedFromAws && base.enableAllowed, null, base.blockers, base.warnings, base.deferred, null, false,
                null, view, removedFromAws);
    }

    /** A check as the UI sees it. */
    public record CheckDto(String id, String code, String text, String errorKind) {
        public static CheckDto from(EligibilityResult.Check c) {
            return new CheckDto(c.id(), c.code(), c.text(), c.errorKind() == null ? null : c.errorKind().name());
        }
    }

    /**
     * Build a row. {@code monthlySavings} null with {@code savingsApplicable} true means the price is
     * unknown ("Not priced"); null with {@code savingsApplicable} false means there is nothing to show.
     */
    public static GroupRowDto of(UUID id, String provider, String groupKey, String location, String name,
                                 String state, boolean managed, boolean externalSpot, Integer desired, Integer min,
                                 Integer max, String instanceType, EligibilityResult eligibility,
                                 Double monthlySavings, boolean savingsApplicable) {
        boolean unknown = savingsApplicable && monthlySavings == null;
        String blockedBy = eligibility.blockers().isEmpty() ? null : eligibility.blockers().get(0).code();
        return new GroupRowDto(id, provider, groupKey, location, name, state, managed, externalSpot, desired, min,
                max, instanceType, eligibility.eligible(), blockedBy,
                eligibility.blockers().stream().map(CheckDto::from).toList(),
                eligibility.warnings().stream().map(CheckDto::from).toList(),
                eligibility.deferred().stream().map(CheckDto::from).toList(),
                unknown ? null : monthlySavings, unknown,
                unknown ? NOT_PRICED : (monthlySavings == null ? null : ESTIMATE));
    }
}

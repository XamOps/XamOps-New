package com.xammer.cloud.service.autospotting.aws.stateful;

import com.xammer.cloud.domain.autospotting.OperationKind;

/**
 * A planned operation that retires one market's instances while it runs (design.md 4.4 donor rule iii).
 * Carryover finding 2: the retired market flips while the operation compensates, and a REVERT drains Spot,
 * so the rule is a function of the kind <em>and</em> the phase.
 *
 * <p>Forward: ENABLE, ADOPT and FALLBACK_EXIT retire On-Demand (Spot takes over); FALLBACK_ENTER and REVERT
 * retire Spot (On-Demand takes over). A compensation restores the prior shape, so the market flips.
 */
public record PlannedOp(java.util.UUID operationId, OperationKind kind, boolean compensating) {

    /** The market whose instances this operation retires, or null for a kind that retires no instance. */
    public Market retiredMarket() {
        Market forward = switch (kind) {
            case ENABLE, ADOPT, FALLBACK_EXIT -> Market.ON_DEMAND;
            case FALLBACK_ENTER, REVERT -> Market.SPOT;
            default -> null;
        };
        if (forward == null) {
            return null;
        }
        return compensating ? (forward == Market.SPOT ? Market.ON_DEMAND : Market.SPOT) : forward;
    }

    /** The purchase option of an instance. */
    public enum Market { SPOT, ON_DEMAND }
}

package com.xammer.cloud.controller.autospotting;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.autospotting.v2.CostViewDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.autospotting.cost.AutoSpottingCostService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/autospotting/v2/accounts/{accountId}/cost}: the customer's cost and savings estimate per group
 * and for the account (FEAT-003, PD-21). Read only, tenancy by {@code requireAccess}, never cached by the browser.
 */
@RestController("autoSpottingCostController")
@RequestMapping("/api/autospotting/v2")
public class CostController {

    private final CloudAccountAccessService access;
    private final AutoSpottingCostService cost;

    @Autowired
    public CostController(CloudAccountAccessService access, AutoSpottingCostService cost) {
        this.access = access;
        this.cost = cost;
    }

    @GetMapping("/accounts/{accountId}/cost")
    public ResponseEntity<CostViewDto> cost(@PathVariable Long accountId,
                                            @AuthenticationPrincipal ClientUserDetails user) {
        CloudAccount account = access.requireAccess(user, accountId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cost.view(account));
    }
}

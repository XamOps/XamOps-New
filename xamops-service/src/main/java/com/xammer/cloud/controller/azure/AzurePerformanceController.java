package com.xammer.cloud.controller.azure;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.azure.AzurePerformanceResponse;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.azure.AzurePerformanceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;

/**
 * REST controller for Azure Advisor Performance insights.
 *
 * GET /api/xamops/azure/performance?accountId={subscriptionId}&forceRefresh=false
 */
@RestController
@RequestMapping("/api/xamops/azure")
public class AzurePerformanceController {

    private static final Logger log = LoggerFactory.getLogger(AzurePerformanceController.class);

    private final AzurePerformanceService azurePerformanceService;
    private final CloudAccountAccessService accountAccessService;

    public AzurePerformanceController(AzurePerformanceService azurePerformanceService,
                                      CloudAccountAccessService accountAccessService) {
        this.azurePerformanceService = azurePerformanceService;
        this.accountAccessService = accountAccessService;
    }

    @GetMapping("/performance")
    public ResponseEntity<AzurePerformanceResponse> getPerformanceInsights(
            @RequestParam String accountId,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        // Any signed-in user could read another tenant's Advisor results, or make ARM calls with
        // its stored service principal (forceRefresh), by passing its subscription id. Checked
        // before the try so a denial is a 403, not an error payload.
        CloudAccount account = accountAccessService.requireAccessByIdentifier(userDetails, accountId);
        if (!"Azure".equalsIgnoreCase(account.getProvider())) {
            throw new AccessDeniedException("Account not found or access denied.");
        }
        try {
            log.info("Azure Performance request - Subscription: {} (forceRefresh={})", accountId, forceRefresh);
            AzurePerformanceResponse response = azurePerformanceService.getPerformanceInsights(accountId, forceRefresh);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Failed to fetch Azure performance data for {}: {}", accountId, e.getMessage(), e);
            return ResponseEntity.ok(new AzurePerformanceResponse(
                    AzurePerformanceResponse.Status.API_ERROR, 0, new ArrayList<>()));
        }
    }
}

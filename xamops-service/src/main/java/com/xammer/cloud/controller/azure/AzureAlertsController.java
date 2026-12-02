package com.xammer.cloud.controller.azure;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.azure.AzureAlertsResponse;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.azure.AzureAlertsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;

/**
 * REST controller for Azure Monitor alerts.
 *
 * GET /api/xamops/azure/alerts?accountId={subscriptionId}&forceRefresh=false
 */
@RestController
@RequestMapping("/api/xamops/azure")
public class AzureAlertsController {

    private static final Logger log = LoggerFactory.getLogger(AzureAlertsController.class);

    private final AzureAlertsService azureAlertsService;
    private final CloudAccountAccessService accountAccessService;

    public AzureAlertsController(AzureAlertsService azureAlertsService,
                                 CloudAccountAccessService accountAccessService) {
        this.azureAlertsService = azureAlertsService;
        this.accountAccessService = accountAccessService;
    }

    @GetMapping("/alerts")
    public ResponseEntity<AzureAlertsResponse> getAlerts(
            @RequestParam String accountId,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        // Before the try, so a denial is a 403 rather than an API_ERROR payload. There was no
        // check, so any signed-in user could read another tenant's Azure Monitor alerts.
        CloudAccount account = accountAccessService.requireAccessByIdentifier(userDetails, accountId);
        if (!"Azure".equalsIgnoreCase(account.getProvider())) {
            throw new AccessDeniedException("Account not found or access denied.");
        }
        try {
            log.info("Azure Alerts request - Subscription: {} (forceRefresh={})", accountId, forceRefresh);
            AzureAlertsResponse response = azureAlertsService.getAlerts(accountId, forceRefresh);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Failed to fetch Azure alerts for {}: {}", accountId, e.getMessage(), e);
            return ResponseEntity.ok(new AzureAlertsResponse(
                    AzureAlertsResponse.Status.API_ERROR, new ArrayList<>()));
        }
    }
}

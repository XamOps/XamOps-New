package com.xammer.cloud.controller.azure;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.dto.DashboardData;
import com.xammer.cloud.dto.azure.AzureSecurityAlert;
import com.xammer.cloud.dto.azure.AzureSecurityResponse;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.azure.AzureBillingCurrencyService;
import com.xammer.cloud.service.azure.AzureCostAnomalyService;
import com.xammer.cloud.service.azure.AzureSecurityService;
import com.xammer.cloud.service.security.SecuritySeverity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Azure's equivalent of {@code /api/xamops/cloudguard/alerts}: the one list both the dashboard's
 * Alerts &amp; Anomalies card and the Azure Alerts page read, as on AWS and GCP.
 *
 * <p>Two sources, in the items shape {@code normaliseAlerts} reads:
 * <ul>
 *   <li>cost anomalies as {@code ANOMALY} items, in the subscription's billing currency;</li>
 *   <li>active Defender for Cloud security alerts as {@code SECURITY} items. Resolved and dismissed
 *       alerts are history, not something to act on, and are left out, as AWS leaves out closed
 *       Security Hub findings.</li>
 * </ul>
 *
 * <p>The body is the AWS envelope, {@code {alerts, errors}}. It used to be a bare array that
 * swallowed failures, so a source that could not be read looked the same as one with nothing to
 * report. Each error names its source with the service names the page's sections recognise, so a
 * section can say it is incomplete rather than empty.
 */
@RestController
@RequestMapping("/api/xamops/azure/cloudguard")
public class AzureCloudGuardAlertsController {

    private static final Logger log = LoggerFactory.getLogger(AzureCloudGuardAlertsController.class);

    /** Error service names the Alerts page maps to its Cost and Security sections. */
    static final String COST_SOURCE = "Cost anomalies";
    static final String SECURITY_SOURCE = "Live security findings";

    private final AzureCostAnomalyService azureCostAnomalyService;
    private final AzureSecurityService azureSecurityService;
    private final AzureBillingCurrencyService billingCurrencyService;
    private final CloudAccountAccessService accountAccessService;

    public AzureCloudGuardAlertsController(AzureCostAnomalyService azureCostAnomalyService,
            AzureSecurityService azureSecurityService,
            AzureBillingCurrencyService billingCurrencyService,
            CloudAccountAccessService accountAccessService) {
        this.azureCostAnomalyService = azureCostAnomalyService;
        this.azureSecurityService = azureSecurityService;
        this.billingCurrencyService = billingCurrencyService;
        this.accountAccessService = accountAccessService;
    }

    @GetMapping("/alerts")
    public ResponseEntity<Map<String, Object>> getAlerts(
            @RequestParam String accountId,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        // Outside any try: a denial is a 403, not a list with an error in it. There was no check
        // here at all, so any signed-in user could read another tenant's anomalies and alerts.
        CloudAccount account = accountAccessService.requireAccessByIdentifier(userDetails, accountId);
        if (!"Azure".equalsIgnoreCase(account.getProvider())) {
            throw new AccessDeniedException("Account not found or access denied.");
        }
        log.info("Azure CloudGuard alerts request - Subscription: {} (forceRefresh={})", accountId, forceRefresh);

        List<Map<String, Object>> alerts = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();

        // Cost anomalies -> ANOMALY items. The card's TopList reads `usage` and `service`.
        try {
            AzureCostAnomalyService.AnomalyOutcome outcome =
                    azureCostAnomalyService.detect(accountId, forceRefresh);
            if (outcome != null && outcome.unavailableReason() != null) {
                errors.add(error(COST_SOURCE, "SERVICE_NOT_ENABLED", outcome.unavailableReason()));
            }
            if (outcome != null && outcome.anomalies() != null) {
                String currency = currencyCode(accountId);
                for (DashboardData.CostAnomaly anomaly : outcome.anomalies()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", anomaly.getAnomalyId());
                    item.put("type", "ANOMALY");
                    item.put("service", anomaly.getService());
                    item.put("name", anomaly.getService());
                    item.put("usage", anomaly.getUnexpectedSpend());
                    item.put("description", "Unexpected spend detected for " + anomaly.getService()
                            + (anomaly.getStartDate() != null ? " on " + anomaly.getStartDate() : ""));
                    item.put("severity", SecuritySeverity.MEDIUM);
                    item.put("region", "");
                    // The anomaly series is in the billing currency. "$" was hardcoded, so an
                    // INR-billed subscription's ₹55 spike was labelled $55 on the Alerts page.
                    item.put("currency", currency);
                    item.put("currencySymbol", symbolFor(currency));
                    alerts.add(item);
                }
            }
        } catch (Exception e) {
            // A failed anomaly read must not drop the security alerts below.
            log.error("Azure cost anomaly read failed for {}: {}", accountId, e.getMessage(), e);
            errors.add(error(COST_SOURCE, "API_ERROR", "Cost anomalies could not be read: " + e.getMessage()));
        }

        // Active Defender security alerts -> SECURITY items.
        try {
            AzureSecurityResponse security = azureSecurityService.getSecurityData(accountId, forceRefresh);
            if (security == null) {
                errors.add(error(SECURITY_SOURCE, "API_ERROR", "Defender alerts could not be read."));
            } else if (security.getStatus() == AzureSecurityResponse.Status.PERMISSION_ERROR) {
                errors.add(error(SECURITY_SOURCE, "PERMISSION_DENIED",
                        "The service principal needs the Security Reader role to read Defender alerts."));
            } else if (security.getStatus() == AzureSecurityResponse.Status.API_ERROR) {
                errors.add(error(SECURITY_SOURCE, "API_ERROR", security.getErrorMessage() != null
                        ? security.getErrorMessage() : "Defender alerts could not be read."));
            } else {
                if (security.getUnavailable() != null && security.getUnavailable().contains("alerts")) {
                    errors.add(error(SECURITY_SOURCE, "API_ERROR", "Microsoft Defender did not return its alerts."));
                }
                for (AzureSecurityAlert alert : security.getAlerts() == null
                        ? List.<AzureSecurityAlert>of() : security.getAlerts()) {
                    if (!"Active".equalsIgnoreCase(alert.getStatus())) continue;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", alert.getAlertId());
                    item.put("type", "SECURITY");
                    item.put("service", alert.getResourceName());
                    item.put("name", alert.getAlertName());
                    item.put("description", alert.getDescription());
                    item.put("severity", SecuritySeverity.normalize(alert.getSeverity()));
                    item.put("region", "");
                    alerts.add(item);
                }
            }
        } catch (Exception e) {
            // Partial result over a false all-clear: keep whatever anomalies were collected above.
            log.error("Azure Defender alert read failed for {}: {}", accountId, e.getMessage(), e);
            errors.add(error(SECURITY_SOURCE, "API_ERROR", "Defender alerts could not be read: " + e.getMessage()));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("alerts", alerts);
        body.put("errors", errors);
        return ResponseEntity.ok(body);
    }

    private String currencyCode(String subscriptionId) {
        try {
            AzureBillingCurrencyService.BillingCurrency currency = billingCurrencyService.forSubscription(subscriptionId);
            return currency == null || currency.code() == null ? "USD" : currency.code();
        } catch (Exception e) {
            log.warn("Billing currency unavailable for {}: {}", subscriptionId, e.getMessage());
            return "USD";
        }
    }

    static String symbolFor(String code) {
        if (code == null) return "$";
        switch (code.toUpperCase()) {
            case "USD": return "$";
            case "INR": return "\u20B9";
            case "EUR": return "\u20AC";
            case "GBP": return "\u00A3";
            case "JPY": return "\u00A5";
            default: return code.toUpperCase() + " ";
        }
    }

    private static Map<String, Object> error(String service, String type, String message) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("service", service);
        e.put("errorType", type);
        e.put("message", message);
        e.put("partial", true);
        e.put("timestamp", Instant.now().toString());
        return e;
    }
}

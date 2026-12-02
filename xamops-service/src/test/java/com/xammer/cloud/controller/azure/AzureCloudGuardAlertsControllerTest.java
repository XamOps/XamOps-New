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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The {@code /azure/cloudguard/alerts} list that both the dashboard's Alerts &amp; Anomalies card
 * and the Azure Alerts page read, as AWS's {@code /cloudguard/alerts} is for both of its views.
 */
class AzureCloudGuardAlertsControllerTest {

    private static final String SUB = "sub-123";

    private AzureCostAnomalyService anomalies;
    private AzureSecurityService security;
    private AzureBillingCurrencyService currency;
    private CloudAccountAccessService access;
    private AzureCloudGuardAlertsController controller;
    private final ClientUserDetails user = mock(ClientUserDetails.class);

    @BeforeEach
    void setUp() {
        anomalies = mock(AzureCostAnomalyService.class);
        security = mock(AzureSecurityService.class);
        currency = mock(AzureBillingCurrencyService.class);
        access = mock(CloudAccountAccessService.class);
        controller = new AzureCloudGuardAlertsController(anomalies, security, currency, access);
        CloudAccount account = new CloudAccount();
        account.setProvider("Azure");
        account.setAzureSubscriptionId(SUB);
        when(access.requireAccessByIdentifier(user, SUB)).thenReturn(account);
        when(currency.forSubscription(SUB)).thenReturn(new AzureBillingCurrencyService.BillingCurrency("INR", 83.0));
    }

    private static AzureSecurityResponse defender(AzureSecurityAlert... alerts) {
        return new AzureSecurityResponse(AzureSecurityResponse.Status.OK, 50, 100,
                new ArrayList<>(List.of(alerts)), new ArrayList<>());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(ResponseEntity<Map<String, Object>> r, String key) {
        return (List<Map<String, Object>>) r.getBody().get(key);
    }

    @Test
    @DisplayName("anomalies and active Defender alerts in one list, anomalies in the billing currency")
    void mergesAnomalyAndActiveSecurityItems() {
        DashboardData.CostAnomaly anomaly = new DashboardData.CostAnomaly(
                "anom-1", "Log Analytics", 55.07, LocalDate.now().minusDays(1), LocalDate.now());
        when(anomalies.detect(SUB, false)).thenReturn(new AzureCostAnomalyService.AnomalyOutcome(List.of(anomaly), null));
        when(security.getSecurityData(SUB, false)).thenReturn(defender(
                new AzureSecurityAlert("al-1", "Suspicious sign-in", "High", "Active", "vm-1", "desc", "t"),
                new AzureSecurityAlert("al-2", "Old alert", "High", "Resolved", "vm-2", "desc", "t")));

        ResponseEntity<Map<String, Object>> response = controller.getAlerts(SUB, false, user);

        List<Map<String, Object>> alerts = list(response, "alerts");
        assertThat(alerts).hasSize(2);
        Map<String, Object> cost = alerts.stream().filter(m -> "ANOMALY".equals(m.get("type"))).findFirst().orElseThrow();
        assertThat(cost.get("usage")).isEqualTo(55.07);
        assertThat(cost.get("currency")).isEqualTo("INR");
        assertThat(cost.get("currencySymbol")).isEqualTo("\u20B9");
        Map<String, Object> sec = alerts.stream().filter(m -> "SECURITY".equals(m.get("type"))).findFirst().orElseThrow();
        assertThat(sec.get("severity")).isEqualTo("HIGH");
        assertThat(sec.get("id")).isEqualTo("al-1");
        assertThat(list(response, "errors")).isEmpty();
    }

    @Test
    @DisplayName("a failed anomaly read keeps the Defender alerts and reports the cost source as incomplete")
    void anomalyFailureIsReportedNotHidden() {
        when(anomalies.detect(anyString(), anyBoolean())).thenThrow(new RuntimeException("boom"));
        when(security.getSecurityData(SUB, false)).thenReturn(defender(
                new AzureSecurityAlert("al-1", "Alert", "Medium", "Active", "vm-9", "desc", "t")));

        ResponseEntity<Map<String, Object>> response = controller.getAlerts(SUB, false, user);

        assertThat(list(response, "alerts")).extracting(m -> m.get("type")).containsExactly("SECURITY");
        assertThat(list(response, "errors")).extracting(m -> m.get("service"))
                .containsExactly(AzureCloudGuardAlertsController.COST_SOURCE);
    }

    @Test
    @DisplayName("no cost data yet and a missing Security Reader role are both reported")
    void unavailableSourcesAreReported() {
        when(anomalies.detect(SUB, false)).thenReturn(AzureCostAnomalyServiceTestAccess.unavailable("no data"));
        when(security.getSecurityData(SUB, false)).thenReturn(new AzureSecurityResponse(
                AzureSecurityResponse.Status.PERMISSION_ERROR, 0, 100, new ArrayList<>(), new ArrayList<>()));

        ResponseEntity<Map<String, Object>> response = controller.getAlerts(SUB, false, user);

        assertThat(list(response, "alerts")).isEmpty();
        assertThat(list(response, "errors")).extracting(m -> m.get("errorType"))
                .containsExactlyInAnyOrder("SERVICE_NOT_ENABLED", "PERMISSION_DENIED");
    }

    @Test
    @DisplayName("another tenant's subscription is refused before any read")
    void foreignSubscriptionDenied() {
        when(access.requireAccessByIdentifier(eq(user), eq("other-sub")))
                .thenThrow(new AccessDeniedException("Account not found or access denied."));

        assertThatThrownBy(() -> controller.getAlerts("other-sub", false, user))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(anomalies, security);
    }

    @Test
    @DisplayName("an AWS account id is refused on the Azure endpoint")
    void nonAzureAccountDenied() {
        CloudAccount aws = new CloudAccount();
        aws.setProvider("AWS");
        when(access.requireAccessByIdentifier(any(), eq("123456789012"))).thenReturn(aws);

        assertThatThrownBy(() -> controller.getAlerts("123456789012", false, user))
                .isInstanceOf(AccessDeniedException.class);
    }

    /** AnomalyOutcome.unavailable is package-private to the service; built the same way here. */
    private static final class AzureCostAnomalyServiceTestAccess {
        static AzureCostAnomalyService.AnomalyOutcome unavailable(String reason) {
            return new AzureCostAnomalyService.AnomalyOutcome(List.of(), reason);
        }
    }
}

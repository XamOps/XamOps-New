package com.xammer.cloud.service.azure;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.xammer.cloud.dto.azure.AzureSecurityResponse;
import com.xammer.cloud.repository.CachedDataRepository;
import com.xammer.cloud.service.RedisCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SEC-3 / SEC-4 / SEC-10: Defender reads page fully, and failures are reported as such. */
class AzureSecurityServiceFetchTest {

    private static final String SUB = "4d5d91d7-1399-4ba0-aab0-e727a408c1ee";

    private AzureArmClient arm;
    private RedisCacheService redis;
    private AzureSecurityService service;

    @BeforeEach
    void setUp() {
        arm = mock(AzureArmClient.class);
        redis = mock(RedisCacheService.class);
        AzureClientProvider provider = mock(AzureClientProvider.class);
        TokenCredential cred = mock(TokenCredential.class);
        when(cred.getToken(any())).thenReturn(Mono.just(new AccessToken("t", OffsetDateTime.now().plusHours(1))));
        when(provider.getCredential(SUB)).thenReturn(cred);
        service = new AzureSecurityService(provider, redis, mock(CachedDataRepository.class), arm);
        when(arm.get(anyString(), anyString())).thenReturn(Optional.of("{\"value\":[]}"));
        when(arm.list(anyString(), anyString())).thenReturn(List.of());
    }

    private static String alert(String name) {
        return "{\"name\":\"" + name + "\",\"properties\":{\"alertDisplayName\":\"" + name
                + "\",\"severity\":\"High\",\"status\":\"Active\"}}";
    }

    @Test
    void alertsAreReadAcrossEveryPage() {
        String page2 = "https://management.azure.com/next-page-2";
        when(arm.get(contains("/Microsoft.Security/alerts?"), anyString())).thenReturn(Optional.of(
                "{\"value\":[" + alert("a1") + "],\"nextLink\":\"" + page2 + "\"}"));
        when(arm.get(eq(page2), anyString())).thenReturn(Optional.of("{\"value\":[" + alert("a2") + "]}"));

        AzureSecurityResponse r = service.getSecurityData(SUB, true);

        assertEquals(2, r.getAlerts().size());
        assertTrue(r.getUnavailable().isEmpty());
    }

    @Test
    void throttledAlertsAreReportedUnavailableAndNotCached() {
        when(arm.get(contains("/Microsoft.Security/alerts?"), anyString()))
                .thenThrow(new AzureArmClient.AzureArmException("Azure throttled the request (HTTP 429). URL: x"));

        AzureSecurityResponse r = service.getSecurityData(SUB, true);

        assertEquals(List.of("alerts"), r.getUnavailable());
        verify(redis, never()).put(anyString(), any(), anyInt());
    }

    @Test
    void rejectedCredentialsAreNotReportedAsAMissingRole() {
        when(arm.get(contains("/secureScores?"), anyString())).thenThrow(new AzureArmClient.AzureArmException(
                "Azure denied access (HTTP 401). Check the service principal's role assignments. URL: x"));

        AzureSecurityResponse r = service.getSecurityData(SUB, true);

        assertEquals(AzureSecurityResponse.Status.API_ERROR, r.getStatus());
        assertNotNull(r.getErrorMessage());
        assertTrue(r.getErrorMessage().contains("credentials"));
    }

    @Test
    void forbiddenIsAPermissionError() {
        when(arm.get(contains("/secureScores?"), anyString())).thenThrow(new AzureArmClient.AzureArmException(
                "Azure denied access (HTTP 403). Check the service principal's role assignments. URL: x"));

        assertEquals(AzureSecurityResponse.Status.PERMISSION_ERROR, service.getSecurityData(SUB, true).getStatus());
    }
}

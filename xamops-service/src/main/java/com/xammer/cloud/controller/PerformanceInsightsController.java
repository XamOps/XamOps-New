package com.xammer.cloud.controller;

import com.xammer.cloud.dto.PerformanceInsightDto;
import com.xammer.cloud.dto.WhatIfScenarioDto;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.PerformanceInsightsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/xamops/metrics/insights")
public class PerformanceInsightsController {

    private static final Logger logger = LoggerFactory.getLogger(PerformanceInsightsController.class);

    private final PerformanceInsightsService performanceInsightsService;
    private final CloudAccountAccessService accountAccessService;

    public PerformanceInsightsController(PerformanceInsightsService performanceInsightsService,
                                         CloudAccountAccessService accountAccessService) {
        this.performanceInsightsService = performanceInsightsService;
        this.accountAccessService = accountAccessService;
    }

    /**
     * Every id in the (comma-separated) list must be an account the caller holds. Nothing checked
     * this, so any signed-in user could read, export or force-refresh another tenant's insights.
     */
    private void requireAccounts(ClientUserDetails userDetails, String accountIds) {
        boolean any = false;
        for (String raw : accountIds == null ? new String[0] : accountIds.split(",")) {
            String id = raw.trim();
            if (id.isEmpty()) continue;
            any = true;
            if (id.matches("^[0-9]{1,12}$")) {
                accountAccessService.requireAwsAccess(userDetails, id);
            } else {
                accountAccessService.requireAccessByIdentifier(userDetails, id);
            }
        }
        if (!any) {
            accountAccessService.requireAccessByIdentifier(userDetails, null);
        }
    }

    @GetMapping
    public ResponseEntity<List<PerformanceInsightDto>> getInsights(
            @RequestParam String accountId,
            @RequestParam(required = false) String severity,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        requireAccounts(userDetails, accountId);
        List<PerformanceInsightDto> insights = performanceInsightsService.getInsights(accountId, severity, forceRefresh);
        return ResponseEntity.ok(insights);
    }

    @GetMapping("/summary")
    public ResponseEntity<Map<String, Object>> getInsightsSummary(
            @RequestParam String accountId,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        requireAccounts(userDetails, accountId);
        Map<String, Object> summary = performanceInsightsService.getInsightsSummary(accountId, forceRefresh);
        return ResponseEntity.ok(summary);
    }

    @GetMapping("/what-if")
    public CompletableFuture<ResponseEntity<WhatIfScenarioDto>> getWhatIfScenario(
            @RequestParam String accountId,
            @RequestParam String resourceId,
            @RequestParam String targetInstanceType,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        requireAccounts(userDetails, accountId);
        return performanceInsightsService.getWhatIfScenario(accountId, resourceId, targetInstanceType, forceRefresh)
                .thenApply(result -> ResponseEntity.ok(result))
                .exceptionally(ex -> {
                    logger.error("Error generating what-if scenario for resource {}", resourceId, ex);
                    return ResponseEntity.status(500).body(null);
                });
    }

    @PostMapping("/{insightId}/archive")
    public ResponseEntity<Void> archiveInsight(@PathVariable String insightId) {
        performanceInsightsService.archiveInsight(insightId);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/bulk-archive")
    public ResponseEntity<Void> bulkArchiveInsights(@RequestBody List<String> insightIds) {
        performanceInsightsService.bulkArchiveInsights(insightIds);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/export")
    public void exportInsights(
            @RequestParam String accountId,
            @RequestParam(required = false) String severity,
            HttpServletResponse response,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        requireAccounts(userDetails, accountId);
        performanceInsightsService.exportInsightsToExcel(accountId, severity, response);
    }
}
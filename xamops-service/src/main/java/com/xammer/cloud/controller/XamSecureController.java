package com.xammer.cloud.controller;

import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.upwind.XamSecureService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/xamsecure")
@RequiredArgsConstructor
public class XamSecureController {

    private final XamSecureService xamSecureService;
    private final CloudAccountAccessService accessService;

    /**
     * The service scopes by client id, which is right for a primary user but let a sub-user
     * restricted to some accounts read all of the client's. This narrows the selection to the
     * caller's grants first; unrestricted callers get it back unchanged. Throws 403 otherwise.
     */
    private String scope(ClientUserDetails user, String accountId) {
        return accessService.narrowToGrants(user, accountId);
    }

    @GetMapping("/summary")
    public ResponseEntity<?> summary(@AuthenticationPrincipal ClientUserDetails user,
                                     @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getSummary(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/issues")
    public ResponseEntity<?> issues(@AuthenticationPrincipal ClientUserDetails user,
                                    @RequestParam(required = false) String accountId,
                                    @RequestParam(required = false) String severity) {
        return ResponseEntity.ok(xamSecureService.getIssues(user.getClientId(), scope(user, accountId), severity));
    }

    @GetMapping("/issues/detail")
    public ResponseEntity<?> issueDetail(@AuthenticationPrincipal ClientUserDetails user,
                                         @RequestParam(required = false) String accountId,
                                         @RequestParam String check) {
        return ResponseEntity.ok(xamSecureService.getIssueDetail(user.getClientId(), scope(user, accountId), check));
    }

    /**
     * One threat story in full, for the detail panel. Returns an empty object when the story
     * references no detection in the caller's accounts — stories carry no account id of their
     * own, so detection ownership is what establishes tenancy.
     */
    @GetMapping("/stories/{storyId}")
    public ResponseEntity<?> storyDetail(@AuthenticationPrincipal ClientUserDetails user,
                                         @PathVariable String storyId,
                                         @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(
                xamSecureService.getThreatStoryDetail(user.getClientId(), scope(user, accountId), storyId));
    }

    @GetMapping("/stories")
    public ResponseEntity<?> stories(@AuthenticationPrincipal ClientUserDetails user,
                                     @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getThreatStories(user.getClientId(), scope(user, accountId)));
    }

    /**
     * Findings grouped by image, package or resource — the dimensions Upwind offers next to
     * CVE, and usually the more actionable ones.
     */
    @GetMapping("/vulnerabilities/groups")
    public ResponseEntity<?> vulnerabilityGroups(@AuthenticationPrincipal ClientUserDetails user,
                                                 @RequestParam(required = false) String accountId,
                                                 @RequestParam(defaultValue = "image") String dimension,
                                                 @RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(xamSecureService.getVulnerabilityGroups(
                user.getClientId(), scope(user, accountId), dimension, page, size));
    }

    /**
     * Aggregates for the Threats dashboard: funnel, seven-day trend, MITRE tactic and source
     * breakdowns. The funnel's raw event count is reported unavailable rather than guessed.
     */
    /**
     * Per-control compliance for one framework: pass/fail per rule, with remediation.
     *
     * Reads v2 findings live, which carry both statuses plus the rule id. The synced v1 walk
     * cannot answer this, and re-pointing it is a separate change.
     */
    @GetMapping("/compliance/frameworks/{frameworkId}/controls")
    public ResponseEntity<?> frameworkControls(@AuthenticationPrincipal ClientUserDetails user,
                                              @PathVariable String frameworkId,
                                              @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getFrameworkControls(
                user.getClientId(), scope(user, accountId), frameworkId));
    }

    /**
     * Provider-native relationships for one asset (security groups, VPC, instances, target
     * groups). One upstream request per asset, so this is a drill-down rather than a graph.
     */
    @GetMapping("/inventory/assets/{assetId}/relationships")
    public ResponseEntity<?> assetRelationships(@AuthenticationPrincipal ClientUserDetails user,
                                                @PathVariable String assetId) {
        return ResponseEntity.ok(xamSecureService.getAssetRelationships(
                user.getClientId(), scope(user, null), assetId));
    }

    /**
     * CI scan history from Upwind's shift-left stream.
     *
     * Org-level: these events carry no cloud account, so the response is empty with a reason for
     * any client that does not own the whole Upwind organization.
     */
    @GetMapping("/code/scans")
    public ResponseEntity<?> codeScans(@AuthenticationPrincipal ClientUserDetails user,
                                      @RequestParam(defaultValue = "200") int limit) {
        return ResponseEntity.ok(xamSecureService.getCodeScans(
                user.getClientId(), scope(user, null), limit));
    }

    /** CVEs a single build introduced, left unchanged, or resolved. */
    @GetMapping("/code/scans/{fingerprint}")
    public ResponseEntity<?> codeScanFindings(@AuthenticationPrincipal ClientUserDetails user,
                                             @PathVariable String fingerprint) {
        return ResponseEntity.ok(xamSecureService.getCodeScanFindings(
                user.getClientId(), scope(user, null), fingerprint));
    }

    /** Detections grouped by threat, resource or account — Upwind's Group by chips. */
    @GetMapping("/threats/groups")
    public ResponseEntity<?> threatGroups(@AuthenticationPrincipal ClientUserDetails user,
                                          @RequestParam(required = false) String accountId,
                                          @RequestParam(defaultValue = "threat") String dimension) {
        return ResponseEntity.ok(
                xamSecureService.getThreatGroups(user.getClientId(), scope(user, accountId), dimension));
    }

    @GetMapping("/threats/overview")
    public ResponseEntity<?> threatOverview(@AuthenticationPrincipal ClientUserDetails user,
                                            @RequestParam(required = false) String accountId,
                                            @RequestParam(defaultValue = "7") int days) {
        return ResponseEntity.ok(
                xamSecureService.getThreatOverview(user.getClientId(), scope(user, accountId), days));
    }

    @GetMapping("/attack-surface")
    public ResponseEntity<?> attackSurface(@AuthenticationPrincipal ClientUserDetails user,
                                           @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getAttackSurface(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/threats")
    public ResponseEntity<?> threats(@AuthenticationPrincipal ClientUserDetails user,
                                     @RequestParam(required = false) String accountId,
                                     @RequestParam(required = false) String severity,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(xamSecureService.getThreats(user.getClientId(), scope(user, accountId), severity, page, size));
    }

    @GetMapping("/vulnerabilities/dashboard")
    public ResponseEntity<?> vulnerabilityDashboard(@AuthenticationPrincipal ClientUserDetails user,
                                                    @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getVulnerabilityDashboard(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/vulnerabilities/by-cve")
    public ResponseEntity<?> vulnerabilitiesByCve(@AuthenticationPrincipal ClientUserDetails user,
                                                  @RequestParam(required = false) String accountId,
                                                  @RequestParam(required = false) String severity,
                                                  @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "50") int size,
                                                  @RequestParam(required = false) String view) {
        return ResponseEntity.ok(xamSecureService.getVulnerabilitiesByCve(
                user.getClientId(), scope(user, accountId), severity, page, size, view));
    }

    @GetMapping("/vulnerabilities/cve/findings")
    public ResponseEntity<?> cveFindings(@AuthenticationPrincipal ClientUserDetails user,
                                         @RequestParam(required = false) String accountId,
                                         @RequestParam String cveId) {
        return ResponseEntity.ok(xamSecureService.getCveFindings(user.getClientId(), scope(user, accountId), cveId));
    }

    @GetMapping("/vulnerabilities")
    public ResponseEntity<?> vulnerabilities(@AuthenticationPrincipal ClientUserDetails user,
                                             @RequestParam(required = false) String accountId,
                                             @RequestParam(required = false) String severity,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(xamSecureService.getVulnerabilities(user.getClientId(), scope(user, accountId), severity, page, size));
    }

    @GetMapping("/posture")
    public ResponseEntity<?> posture(@AuthenticationPrincipal ClientUserDetails user,
                                     @RequestParam(required = false) String accountId,
                                     @RequestParam(required = false) String severity,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(xamSecureService.getPosture(user.getClientId(), scope(user, accountId), severity, page, size));
    }

    @GetMapping("/inventory/categories")
    public ResponseEntity<?> inventoryCategories(@AuthenticationPrincipal ClientUserDetails user,
                                                 @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getInventoryCategories(user.getClientId(), scope(user, accountId)));
    }

    /** Data-classification / privilege / EOL / exposure rollup over the synced asset catalog. */
    @GetMapping("/inventory/risk")
    public ResponseEntity<?> inventoryRisk(@AuthenticationPrincipal ClientUserDetails user,
                                           @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getInventoryRisk(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/inventory/network")
    public ResponseEntity<?> inventoryNetwork(@AuthenticationPrincipal ClientUserDetails user,
                                              @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getNetworkTopology(user.getClientId(), scope(user, accountId)));
    }

    /**
     * Sensor coverage per account — whether the workloads in each connected account are actually
     * being protected, rather than merely connected.
     *
     * Served from synced inventory, so it costs nothing upstream.
     */
    @GetMapping("/sensor-coverage")
    public ResponseEntity<?> sensorCoverage(@AuthenticationPrincipal ClientUserDetails user,
                                           @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getSensorCoverage(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/inventory")
    public ResponseEntity<?> inventory(@AuthenticationPrincipal ClientUserDetails user,
                                       @RequestParam(required = false) String accountId,
                                       @RequestParam(required = false) String category,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(xamSecureService.getInventory(user.getClientId(), scope(user, accountId), category, page, size));
    }

    @GetMapping("/compliance")
    public ResponseEntity<?> compliance(@AuthenticationPrincipal ClientUserDetails user,
                                        @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getCompliance(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/configurations/dashboard")
    public ResponseEntity<?> configurationsDashboard(@AuthenticationPrincipal ClientUserDetails user,
                                                     @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getConfigurationsDashboard(user.getClientId(), scope(user, accountId)));
    }

    /**
     * Identities with failing configuration checks. Derived, not fetched — Upwind's
     * Identities module is not reachable on our credential.
     */
    @GetMapping("/identities")
    public ResponseEntity<?> identities(@AuthenticationPrincipal ClientUserDetails user,
                                        @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getIdentities(user.getClientId(), scope(user, accountId)));
    }

    /**
     * Unified view of one resource across configurations, vulnerabilities, detections and
     * API endpoints — the cross-tab join the flat tables couldn't express.
     */
    @GetMapping("/resource")
    public ResponseEntity<?> resourceDetail(@AuthenticationPrincipal ClientUserDetails user,
                                            @RequestParam(required = false) String accountId,
                                            @RequestParam String resourceId) {
        return ResponseEntity.ok(
                xamSecureService.getResourceDetail(user.getClientId(), scope(user, accountId), resourceId));
    }

    /**
     * Sync freshness per domain, so the UI can show when Upwind data was last reconciled
     * instead of silently rendering stale rows.
     */
    @GetMapping("/sync-status")
    public ResponseEntity<?> syncStatus() {
        return ResponseEntity.ok(xamSecureService.getSyncStatus());
    }

    @GetMapping("/api-security")
    public ResponseEntity<?> apiSecurity(@AuthenticationPrincipal ClientUserDetails user,
                                         @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getApiSecurity(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/components")
    public ResponseEntity<?> components(@AuthenticationPrincipal ClientUserDetails user,
                                        @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getComponents(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/threat-policies")
    public ResponseEntity<?> threatPolicies(@AuthenticationPrincipal ClientUserDetails user,
                                            @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getThreatPolicies(user.getClientId(), scope(user, accountId)));
    }

    @GetMapping("/workflows")
    public ResponseEntity<?> workflows(@AuthenticationPrincipal ClientUserDetails user,
                                       @RequestParam(required = false) String accountId) {
        return ResponseEntity.ok(xamSecureService.getWorkflows(user.getClientId(), scope(user, accountId)));
    }

    @PostMapping("/threats/{upwindId}/status")
    public ResponseEntity<?> updateThreatStatus(@AuthenticationPrincipal ClientUserDetails user,
                                                @PathVariable String upwindId,
                                                @RequestBody Map<String, String> body) {
        String status = body.getOrDefault("status", "ARCHIVED");
        xamSecureService.updateThreatStatus(user.getClientId(), scope(user, null), upwindId, status);
        return ResponseEntity.ok(Map.of("status", status));
    }
}

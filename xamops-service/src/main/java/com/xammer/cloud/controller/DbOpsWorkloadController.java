package com.xammer.cloud.controller;

import com.xammer.cloud.domain.CloudAccount;
import com.xammer.cloud.domain.DbFindingStatus;
import com.xammer.cloud.dto.dbops.AgentActiveSessionsDto;
import com.xammer.cloud.dto.dbops.AgentQuerySampleDto;
import com.xammer.cloud.dto.dbops.AgentQueryStatDto;
import com.xammer.cloud.dto.dbops.DbFindingStatusDto;
import com.xammer.cloud.repository.DbFindingStatusRepository;
import com.xammer.cloud.security.ClientUserDetails;
import com.xammer.cloud.security.CloudAccountAccessService;
import com.xammer.cloud.service.DbOpsWorkloadService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

/**
 * DBOps workload reads that need the agent's history (load over time, statement totals for a
 * time window, sample statements) and the shared finding marks.
 *
 * <p>Every handler checks entitlement first (SEC-1). These are provider-shared like the other
 * agent panels, because the GCP and Azure DataOps drawers call the same endpoints.
 */
@RestController
@RequestMapping("/api/dbops/aws")
public class DbOpsWorkloadController {

    private static final Logger logger = LoggerFactory.getLogger(DbOpsWorkloadController.class);
    private static final DateTimeFormatter ISO_Z = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");
    /** Same as SNOOZE_DAYS in the page. */
    static final int SNOOZE_DAYS = 7;
    static final int MAX_FIX_ID = 400;

    private final DbOpsWorkloadService workloadService;
    private final DbFindingStatusRepository findingStatusRepository;
    private final CloudAccountAccessService accessService;

    public DbOpsWorkloadController(DbOpsWorkloadService workloadService,
                                   DbFindingStatusRepository findingStatusRepository,
                                   CloudAccountAccessService accessService) {
        this.workloadService = workloadService;
        this.findingStatusRepository = findingStatusRepository;
        this.accessService = accessService;
    }

    /** GET /api/dbops/aws/{accountId}/agent-active-sessions?hours=24 — load over time per database. */
    @GetMapping("/{accountId}/agent-active-sessions")
    public ResponseEntity<List<AgentActiveSessionsDto>> getActiveSessions(
            @PathVariable String accountId,
            @RequestParam(defaultValue = "24") int hours,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        CloudAccount account = accessService.requireAccessByIdentifier(userDetails, accountId);
        try {
            return ResponseEntity.ok(workloadService.getActiveSessions(account, hours));
        } catch (Exception e) {
            logger.error("[DbOps] active sessions read failed for account {}: {}", account.getId(), e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * GET /api/dbops/aws/{accountId}/agent-query-stats-window?hours=24 — the statements of the
     * latest push with calls, time and rows for the window instead of since the last reset.
     */
    @GetMapping("/{accountId}/agent-query-stats-window")
    public ResponseEntity<List<AgentQueryStatDto>> getQueryStatsWindow(
            @PathVariable String accountId,
            @RequestParam(defaultValue = "24") int hours,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        CloudAccount account = accessService.requireAccessByIdentifier(userDetails, accountId);
        try {
            return ResponseEntity.ok(workloadService.getQueryStatsWindow(account, hours));
        } catch (Exception e) {
            logger.error("[DbOps] query stats window read failed for account {}: {}", account.getId(), e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /** GET /api/dbops/aws/{accountId}/agent-query-samples — recent executions, literals removed by the agent. */
    @GetMapping("/{accountId}/agent-query-samples")
    public ResponseEntity<List<AgentQuerySampleDto>> getQuerySamples(
            @PathVariable String accountId,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        CloudAccount account = accessService.requireAccessByIdentifier(userDetails, accountId);
        try {
            return ResponseEntity.ok(workloadService.getQuerySamples(account));
        } catch (Exception e) {
            logger.error("[DbOps] query samples read failed for account {}: {}", account.getId(), e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    // ── Shared finding marks ──────────────────────────────────────────────────

    @GetMapping("/{accountId}/finding-status")
    public ResponseEntity<List<DbFindingStatusDto>> getFindingStatuses(
            @PathVariable String accountId,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        CloudAccount account = accessService.requireAccessByIdentifier(userDetails, accountId);
        return ResponseEntity.ok(findingStatusRepository.findByCloudAccountId(account.getId()).stream()
                .map(DbOpsWorkloadController::toDto).toList());
    }

    /**
     * PUT /api/dbops/aws/{accountId}/finding-status {fixId, status}. status done or snoozed sets the
     * mark (snoozed for {@value #SNOOZE_DAYS} days from now); open removes it. Returns the mark, or
     * the open state.
     */
    @PutMapping("/{accountId}/finding-status")
    @Transactional
    public ResponseEntity<DbFindingStatusDto> putFindingStatus(
            @PathVariable String accountId,
            @RequestBody DbFindingStatusDto body,
            @AuthenticationPrincipal ClientUserDetails userDetails) {
        CloudAccount account = accessService.requireAccessByIdentifier(userDetails, accountId);
        String fixId = body == null ? null : body.getFixId();
        String status = body == null || body.getStatus() == null ? "" : body.getStatus().trim().toLowerCase();
        if (fixId == null || fixId.isBlank() || fixId.length() > MAX_FIX_ID
                || !(status.equals("done") || status.equals("snoozed") || status.equals("open"))) {
            return ResponseEntity.badRequest().build();
        }
        Optional<DbFindingStatus> existing = findingStatusRepository.findByCloudAccountIdAndFixId(account.getId(), fixId);
        if (status.equals("open")) {
            existing.ifPresent(findingStatusRepository::delete);
            DbFindingStatusDto open = new DbFindingStatusDto();
            open.setFixId(fixId);
            open.setStatus("open");
            return ResponseEntity.ok(open);
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        DbFindingStatus row = existing.orElseGet(DbFindingStatus::new);
        row.setCloudAccountId(account.getId());
        row.setFixId(fixId);
        row.setStatus(status);
        row.setMarkedAt(now);
        row.setSnoozedUntil(status.equals("snoozed") ? now.plusDays(SNOOZE_DAYS) : null);
        row.setMarkedByUserId(userDetails.getId());
        row.setMarkedBy(userDetails.getUsername());
        return ResponseEntity.ok(toDto(findingStatusRepository.save(row)));
    }

    static DbFindingStatusDto toDto(DbFindingStatus row) {
        DbFindingStatusDto d = new DbFindingStatusDto();
        d.setFixId(row.getFixId());
        d.setStatus(row.getStatus());
        d.setAt(row.getMarkedAt() == null ? null : row.getMarkedAt().format(ISO_Z));
        d.setUntil(row.getSnoozedUntil() == null ? null : row.getSnoozedUntil().format(ISO_Z));
        d.setBy(row.getMarkedBy());
        return d;
    }
}

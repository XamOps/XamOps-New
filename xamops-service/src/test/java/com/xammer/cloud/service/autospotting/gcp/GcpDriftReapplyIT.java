package com.xammer.cloud.service.autospotting.gcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.domain.autospotting.OperationKind;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D-23d-04 on GCP through the whole path (PlanService, ConfirmService, OperationRunner, the real GCP provider over a
 * stubbed Compute): "Re-apply" on a PAUSED(DRIFT) MIG targets the stored configuration of its config_mode, never the
 * default (conservative) profile, and ends in that mode's state with the pause and the drift cleared. No GCP call.
 */
@Tag("containers")
class GcpDriftReapplyIT {

    /** The MIG's versions as the customer left them: xas-standard at {@code floor} plus the Spot copy. */
    private static void customerVersions(GcpOpsHarness h, int floor, String spot) {
        ArrayNode versions = GcpConversionFixture.JSON.createArrayNode();
        ObjectNode std = versions.addObject();
        std.put("name", GcpMigFacts.STANDARD_VERSION).put("instanceTemplate", GcpConversionFixture.ORIGINAL);
        std.putObject("targetSize").put("fixed", floor);
        versions.addObject().put("name", GcpMigFacts.SPOT_VERSION).put("instanceTemplate", spot);
        h.f.gcp.mig().set("versions", versions);
        h.f.gcp.mig().put("fingerprint", "fp-customer");
        h.f.completeRollout(floor, spot);
    }

    private static void pausedForDrift(GcpOpsHarness h, String configMode, String pausedFrom) {
        h.jdbc.update("UPDATE spot_group SET state = 'PAUSED', pause_reason = 'DRIFT', paused_from_state = ?,"
                + " config_mode = ?, drift_status = 'MATERIAL' WHERE id = ?", pausedFrom, configMode, h.f.groupId);
    }

    private static String spotLink(GcpOpsHarness h) {
        return h.jdbc.queryForObject("SELECT self_link FROM spot_gcp_template WHERE created_by_op = ?", String.class,
                h.f.opId);
    }

    /** Runs the op; once its PATCH is sent the rollout completes with {@code completion}. */
    private static String runToEnd(GcpOpsHarness h, Runnable completion) {
        boolean completed = false;
        for (int i = 0; i < 40; i++) {
            String status = h.opStatus();
            if ("SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status)) {
                return status;
            }
            if (!completed && !h.f.mutating.patches.isEmpty()) {
                completion.run();
                completed = true;
            }
            if (i > 0) {
                h.f.clock.advance(Duration.ofSeconds(61));
                h.makeDue();
            }
            h.claimAndRun();
        }
        return h.opStatus();
    }

    private static String error(GcpOpsHarness h) {
        return h.jdbc.queryForObject("SELECT status || ' ' || coalesce(error_code, '') || ' '"
                + " || coalesce(error_message, '') FROM spot_operation WHERE id = ?", String.class, h.opId);
    }

    @Test
    void aManagedModeReapplyPutsBackTheStoredFloorNotTheConservativeProfile() {
        try (GcpOpsHarness h = new GcpOpsHarness()) {
            h.enableToActive(1);
            String spot = spotLink(h);
            customerVersions(h, 4, spot); // the customer's hand edit: floor 1 -> 4
            pausedForDrift(h, "MANAGED", "ACTIVE");
            var plan = h.planThroughService(OperationKind.CONFIG_APPLY, null);
            assertThat(plan.getBody()).doesNotContain("NO_STORED_CONFIG");
            h.confirmPlan(plan.getId());
            String status = runToEnd(h, () -> h.f.completeRollout(1,
                    h.f.mutating.inserted.get(0).path("selfLink").asText()));
            assertThat(status).as(error(h)).isEqualTo("SUCCEEDED");
            JsonNode sent = h.f.mutating.patches.get(0).path("versions");
            assertThat(sent.path(0).path("name").asText()).isEqualTo(GcpMigFacts.STANDARD_VERSION);
            assertThat(sent.path(0).path("targetSize").path("fixed").asInt())
                    .as("the stored floor (1), not the conservative profile's (3)").isEqualTo(1);
            assertThat(h.groupState()).isEqualTo("ACTIVE");
            assertThat(h.groupColumn("pause_reason")).isNull();
            assertThat(h.groupColumn("drift_status")).isEqualTo("NONE");
        }
    }

    @Test
    void aFallbackModeReapplyPutsBackTheFallbackVersionAndEndsInFallback() {
        try (GcpOpsHarness h = new GcpOpsHarness()) {
            h.enableToActive(1);
            String spot = spotLink(h);
            // In fallback the customer put the Spot version back by hand (xas-standard at 2 plus the Spot copy).
            customerVersions(h, 2, spot);
            pausedForDrift(h, "FALLBACK", "FALLBACK");
            h.jdbc.update("UPDATE spot_group SET fallback_fingerprint = 'fp-old' WHERE id = ?", h.f.groupId);
            String desired = h.groupColumn("desired_config");
            var plan = h.planThroughService(OperationKind.CONFIG_APPLY, null);
            assertThat(plan.getBody()).doesNotContain("NO_STORED_CONFIG");
            h.confirmPlan(plan.getId());
            String status = runToEnd(h, () -> {
                h.f.gcp.managedInstances.clear();
                for (int i = 0; i < 6; i++) {
                    h.f.gcp.managedInstances.add(GcpConversionFixture.instance(i, GcpMigFacts.STANDARD_VERSION,
                            GcpConversionFixture.ORIGINAL, "NONE"));
                }
                ObjectNode st = (ObjectNode) h.f.gcp.mig().path("status");
                st.put("isStable", true);
                ((ObjectNode) st.path("versionTarget")).put("isReached", true);
            });
            assertThat(status).as(error(h)).isEqualTo("SUCCEEDED");
            JsonNode sent = h.f.mutating.patches.get(0).path("versions");
            assertThat(sent).as("the single fallback version").hasSize(1);
            assertThat(sent.path(0).path("name").asText()).isEqualTo(GcpMigFacts.STANDARD_VERSION);
            assertThat(sent.path(0).path("instanceTemplate").asText()).isEqualTo(GcpConversionFixture.ORIGINAL);
            assertThat(sent.path(0).has("targetSize")).isFalse();
            assertThat(h.f.mutating.inserted).as("no Spot template is created for a fallback").isEmpty();
            assertThat(h.groupState()).isEqualTo("FALLBACK");
            assertThat(h.groupColumn("config_mode")).isEqualTo("FALLBACK");
            assertThat(h.groupColumn("pause_reason")).isNull();
            assertThat(h.groupColumn("drift_status")).isEqualTo("NONE");
            assertThat(h.groupColumn("fallback_fingerprint")).as("the live hash is the fallback baseline")
                    .isEqualTo(GcpFingerprint.planHash(GcpMigFacts.from(FakeGcp.PROJECT, h.f.gcp.mig())));
            assertThat(h.groupColumn("desired_config")).as("the managed target is kept for the exit").isEqualTo(desired);
            assertThat(h.count("SELECT count(*) FROM spot_gcp_template WHERE status = 'RETIRED'")).as("the Spot copy is kept")
                    .isZero();
        }
    }

    @Test
    void aFallbackModeReapplyRestoresTheStoredStandardTemplateWhenTheLiveOneDrifted() {
        try (GcpOpsHarness h = new GcpOpsHarness()) {
            h.enableToActive(1);
            String spot = spotLink(h);
            customerVersions(h, 2, spot);
            // The customer also swapped the xas-standard template itself: the live link differs from the stored one.
            String drifted = GcpConversionFixture.ORIGINAL + "-drifted";
            ((ObjectNode) h.f.gcp.mig().path("versions").path(0)).put("instanceTemplate", drifted);
            pausedForDrift(h, "FALLBACK", "FALLBACK");
            var plan = h.planThroughService(OperationKind.CONFIG_APPLY, null);
            assertThat(plan.getBody()).doesNotContain("NO_STORED_CONFIG");
            h.confirmPlan(plan.getId());
            String status = runToEnd(h, () -> {
                h.f.gcp.managedInstances.clear();
                for (int i = 0; i < 6; i++) {
                    h.f.gcp.managedInstances.add(GcpConversionFixture.instance(i, GcpMigFacts.STANDARD_VERSION,
                            GcpConversionFixture.ORIGINAL, "NONE"));
                }
                ObjectNode st = (ObjectNode) h.f.gcp.mig().path("status");
                st.put("isStable", true);
                ((ObjectNode) st.path("versionTarget")).put("isReached", true);
            });
            assertThat(status).as(error(h)).isEqualTo("SUCCEEDED");
            JsonNode sent = h.f.mutating.patches.get(0).path("versions");
            assertThat(sent).hasSize(1);
            assertThat(sent.path(0).path("instanceTemplate").asText()).as("the stored template, not the drifted live one")
                    .isEqualTo(GcpConversionFixture.ORIGINAL);
        }
    }
    @Test
    void aReapplyWithNoStoredConfigIsBlockedInsteadOfUsingADefaultProfile() {
        try (GcpOpsHarness h = new GcpOpsHarness()) {
            h.enableToActive(1);
            customerVersions(h, 4, spotLink(h));
            pausedForDrift(h, "MANAGED", "ACTIVE");
            h.jdbc.update("UPDATE spot_group SET desired_config = NULL WHERE id = ?", h.f.groupId);
            var plan = h.planThroughService(OperationKind.CONFIG_APPLY, null);
            assertThat(plan.getBody()).contains("NO_STORED_CONFIG");
            assertThat(h.f.mutating.patches).isEmpty();
        }
    }
}

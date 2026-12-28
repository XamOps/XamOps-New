package com.xammer.cloud.xampulse.service.setup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.domain.XpAccountRegion;
import com.xammer.cloud.xampulse.dto.XpSetupPlanRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Shared persisted target-state rules used by every serialized target writer. */
public final class XpTargetState {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int IDS_PER_CHUNK = 50;
    private static final String PENDING_NONE = "PENDING_NONE";
    private static final String PENDING_OK = "PENDING_OK";
    private static final String PENDING_DEPLOY = "PENDING_DEPLOY";
    private static final String PENDING_FAILED = "PENDING_FAILED";

    private XpTargetState() {
    }

    public static boolean pending(XpAccountRegion row) {
        return row != null && row.getState() != null && row.getState().startsWith("PENDING_");
    }

    public static String stackState(String persistedState) {
        if (persistedState == null) {
            return "NONE";
        }
        return switch (persistedState) {
            case "OK", PENDING_OK -> "OK";
            case "DEPLOYING", PENDING_DEPLOY -> "DEPLOYING";
            case "FAILED", PENDING_FAILED -> "FAILED";
            case "NONE", PENDING_NONE -> "NONE";
            default -> "NONE";
        };
    }

    public static String markPending(String persistedState) {
        return switch (stackState(persistedState)) {
            case "OK" -> PENDING_OK;
            case "DEPLOYING" -> PENDING_DEPLOY;
            case "FAILED" -> PENDING_FAILED;
            default -> PENDING_NONE;
        };
    }

    /** Opaque compare-and-set token for one region's target and stack state. */
    public static String revision(XpAccountRegion row) {
        if (row == null) {
            return null;
        }
        String canonical = String.join("\u0000",
                value(row.getRegion()), value(row.getTargetMode()), value(row.getTargetInstanceIdsJson()),
                value(row.getObserveTagKey()), value(row.getObserveTagValue()), value(row.getState()),
                value(row.getStackId()), value(row.getStackName()));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean sameTarget(XpAccountRegion row, String mode, List<String> ids, String tagKey, String tagValue) {
        String targetMode = mode == null ? "INSTANCES" : mode;
        if (!Objects.equals(row.getTargetMode() == null ? "INSTANCES" : row.getTargetMode(), targetMode)) {
            return false;
        }
        return switch (targetMode) {
            case "TAG" -> Objects.equals(row.getObserveTagKey(), tagKey)
                    && Objects.equals(normalizeTagValue(row.getObserveTagValue()), normalizeTagValue(tagValue))
                    && sameIds(row, ids);
            case "ALL_MANAGED" -> true;
            default -> sameIds(row, ids);
        };
    }

    private static boolean sameIds(XpAccountRegion row, List<String> ids) {
        return targetIds(row).equals(ids == null ? List.of() : new ArrayList<>(new java.util.LinkedHashSet<>(ids)));
    }

    /**
     * The target a stack runs, read back from its parameters: the inverse of the parameters a plan writes (TargetMode,
     * ObserveTagKey/ObserveTagValue, InstanceIds..InstanceIds10). Empty when the parameters name no target XamOps
     * writes, or a tag rule without its key.
     */
    public static Optional<XpSetupPlanRequest.RegionSelection> deployedSelection(String region, Map<String, String> parameters) {
        if (parameters == null || parameters.isEmpty()) {
            return Optional.empty();
        }
        List<String> ids = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            String chunk = parameters.get(index == 0 ? "InstanceIds" : "InstanceIds" + (index + 1));
            if (chunk == null) {
                continue;
            }
            for (String id : chunk.split(",")) {
                if (!id.isBlank()) {
                    ids.add(id.trim());
                }
            }
        }
        List<String> unique = List.copyOf(new java.util.LinkedHashSet<>(ids));
        String mode = parameters.get("TargetMode");
        if ("Tag".equals(mode)) {
            String key = value(parameters.get("ObserveTagKey"));
            return key.isEmpty() ? Optional.empty() : Optional.of(new XpSetupPlanRequest.RegionSelection(
                    region, "TAG", unique, key, normalizeTagValue(parameters.get("ObserveTagValue")), null));
        }
        if ("AllManaged".equals(mode)) {
            return Optional.of(new XpSetupPlanRequest.RegionSelection(region, "ALL_MANAGED", List.of(), null, null, Boolean.TRUE));
        }
        if ("InstanceIds".equals(mode)) {
            return unique.isEmpty() ? Optional.empty()
                    : Optional.of(new XpSetupPlanRequest.RegionSelection(region, "INSTANCES", unique, null, null, null));
        }
        return Optional.empty();
    }

    /** True only when DescribeStacks confirms the persisted target is the deployed target. */
    public static boolean deployedTargetMatches(XpAccountRegion row, Map<String, String> parameters) {
        if (parameters == null || parameters.isEmpty()) {
            return false;
        }
        String mode = row.getTargetMode() == null ? "INSTANCES" : row.getTargetMode();
        String expectedMode = switch (mode) {
            case "TAG" -> "Tag";
            case "ALL_MANAGED" -> "AllManaged";
            default -> "InstanceIds";
        };
        if (!Objects.equals(expectedMode, parameters.get("TargetMode"))) {
            return false;
        }
        if ("TAG".equals(mode)) {
            // A tag rule may also carry instances added by id: both must be what AWS runs.
            return Objects.equals(value(row.getObserveTagKey()), value(parameters.get("ObserveTagKey")))
                    && Objects.equals(normalizeTagValue(row.getObserveTagValue()), normalizeTagValue(parameters.get("ObserveTagValue")))
                    && deployedIdsMatch(row, parameters);
        }
        if ("ALL_MANAGED".equals(mode)) {
            return true;
        }
        return deployedIdsMatch(row, parameters);
    }

    private static boolean deployedIdsMatch(XpAccountRegion row, Map<String, String> parameters) {
        List<String> ids = targetIds(row);
        for (int index = 0; index < 10; index++) {
            int from = index * IDS_PER_CHUNK;
            String expected = from >= ids.size() ? "" : String.join(",", ids.subList(from,
                    Math.min(ids.size(), from + IDS_PER_CHUNK)));
            String key = index == 0 ? "InstanceIds" : "InstanceIds" + (index + 1);
            if (!Objects.equals(expected, value(parameters.get(key)))) {
                return false;
            }
        }
        return true;
    }

    public static List<String> unionTargetIds(XpAccountRegion row, List<String> additions) {
        java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(targetIds(row));
        if (additions != null) {
            merged.addAll(additions);
        }
        return List.copyOf(merged);
    }

    public static List<String> targetIds(XpAccountRegion row) {
        if (row == null || row.getTargetInstanceIdsJson() == null || row.getTargetInstanceIdsJson().isBlank()) {
            return List.of();
        }
        try {
            return new ArrayList<>(JSON.readValue(row.getTargetInstanceIdsJson(), new TypeReference<List<String>>() {}));
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String normalizeTagValue(String value) {
        return value == null || value.isEmpty() ? "true" : value;
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }
}

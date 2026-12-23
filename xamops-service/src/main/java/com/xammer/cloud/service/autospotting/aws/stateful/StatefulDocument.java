package com.xammer.cloud.service.autospotting.aws.stateful;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The Systems Manager Command document that fences and mounts a slot (design.md 8.4). The script is the
 * resource {@code autospotting/stateful/handoff.sh}; this class wraps it into the document JSON the region
 * fan-out creates in every enabled region. XamOps sends only the declared parameters, each with an
 * {@code allowedPattern}, and never builds a shell string.
 *
 * <p>Exit codes: 0 ok, 3 WRONG_TARGET, 4 STALE, 5 NO_FILESYSTEM, 6 PATH_IN_USE, 7 NO_IMMUTABLE, 8 HOOK_MISSING,
 * 10 UNMOUNT_FAILED, and three codes the design leaves implicit: 11 DEVICE_MISSING (the volume did not appear),
 * 12 MOUNT_FAILED, 13 POST_ATTACH_FAILED.
 */
public final class StatefulDocument {

    /** The marker the description starts with; pre-flight compares it (design.md 7.1 {@code region}). */
    public static final String VERSION = "xamops-stateful-handoff v1";
    /** The rendered document must stay under this (design.md 8.3). */
    public static final int MAX_BYTES = 8 * 1024;

    public static final int EXIT_OK = 0;
    public static final int EXIT_WRONG_TARGET = 3;
    public static final int EXIT_STALE = 4;
    public static final int EXIT_NO_FILESYSTEM = 5;
    public static final int EXIT_PATH_IN_USE = 6;
    public static final int EXIT_NO_IMMUTABLE = 7;
    public static final int EXIT_HOOK_MISSING = 8;
    public static final int EXIT_UNMOUNT_FAILED = 10;
    public static final int EXIT_DEVICE_MISSING = 11;
    public static final int EXIT_MOUNT_FAILED = 12;
    public static final int EXIT_POST_ATTACH_FAILED = 13;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RESOURCE = "/autospotting/stateful/handoff.sh";

    private StatefulDocument() {
    }

    /** The script text with its {@code {{ Parameter }}} placeholders. */
    public static String script() {
        try (InputStream in = StatefulDocument.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + RESOURCE, e);
        }
    }

    /** The document JSON (schema 2.2). */
    public static String json() {
        ObjectNode doc = JSON.createObjectNode();
        doc.put("schemaVersion", "2.2");
        doc.put("description", VERSION + ": fence, attach, unfence or probe a slot volume for XamOps AutoSpotting.");
        ObjectNode params = doc.putObject("parameters");
        param(params, "Action", "^(fence|attach|unfence|probe)$", null);
        param(params, "Token", "^[0-9a-f-]{36}$", null);
        param(params, "SlotOwner", "^i-[0-9a-f]{8,17}$", null);
        param(params, "SlotId", "^[0-9a-f-]{36}$", "00000000-0000-0000-0000-000000000000");
        param(params, "Generation", "^[0-9]{1,18}$", "0");
        param(params, "MountPath", "^/[A-Za-z0-9/_.-]{1,255}$", "/data");
        param(params, "VolumeIds", "^vol-[0-9a-f]{8,17}(,vol-[0-9a-f]{8,17})*$", "vol-00000000");
        param(params, "Devices", "^/dev/[A-Za-z0-9]{3,8}(,/dev/[A-Za-z0-9]{3,8})*$", "/dev/sdf");
        param(params, "FormatIfBlank", "^(true|false)$", "false");
        param(params, "ScriptTimeout", "^[0-9]{1,4}$", "30");
        ArrayNode steps = doc.putArray("mainSteps");
        ObjectNode step = steps.addObject();
        step.put("action", "aws:runShellScript");
        step.put("name", "handoff");
        ObjectNode inputs = step.putObject("inputs");
        ArrayNode lines = inputs.putArray("runCommand");
        for (String line : script().split("\n", -1)) {
            if (!line.isEmpty() && !line.startsWith("#!") && !(line.startsWith("#") && line.contains("Parameters are"))) {
                lines.add(line);
            }
        }
        try {
            return JSON.writeValueAsString(doc);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The document name in a region: the prefix plus the stack's suffix (design.md 8.3). */
    public static String name(String prefix, String stackSuffix) {
        return prefix + (stackSuffix == null ? "" : stackSuffix);
    }

    private static void param(ObjectNode params, String name, String pattern, String def) {
        ObjectNode p = params.putObject(name);
        p.put("type", "String");
        p.put("description", name);
        p.put("allowedPattern", pattern);
        if (def != null) {
            p.put("default", def);
        }
    }
}

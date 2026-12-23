package com.xammer.cloud.xamai.core;

import com.xammer.cloud.security.ClientUserDetails;

import java.util.Map;

/**
 * A read-only capability XamAI can call. The {@code parameters} map is a JSON Schema object
 * describing the arguments; {@code handler} runs the call as the signed-in user, limited to the
 * accounts that user may open in XamOps.
 */
public record AgentTool(String name, String description, Map<String, Object> parameters, ToolHandler handler) {

    @FunctionalInterface
    public interface ToolHandler {
        String run(ClientUserDetails user, Map<String, Object> args) throws Exception;
    }
}

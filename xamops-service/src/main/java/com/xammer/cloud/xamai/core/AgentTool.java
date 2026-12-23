package com.xammer.cloud.xamai.core;

import java.util.Map;

/**
 * A read-only capability XamAI can call. The {@code parameters} map is a JSON Schema object
 * describing the arguments; {@code handler} runs the call scoped to the caller's client.
 */
public record AgentTool(String name, String description, Map<String, Object> parameters, ToolHandler handler) {

    @FunctionalInterface
    public interface ToolHandler {
        String run(Long clientId, Map<String, Object> args) throws Exception;
    }
}

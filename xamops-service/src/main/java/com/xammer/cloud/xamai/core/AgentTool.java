package com.xammer.cloud.xamai.core;

import com.xammer.cloud.security.ClientUserDetails;

import java.util.Map;

/**
 * A read-only capability XamAI can call. The {@code parameters} map is a JSON Schema object
 * describing the arguments; {@code handler} runs the call as the signed-in user, limited to the
 * accounts that user may open in XamOps.
 *
 * <p>A handler that draws on a knowledge source may add a top-level {@code "citations"} array of
 * {@code {title, section, source}} objects to its JSON result. XamAiService collects them as the answer's
 * sources, unless the safety screen withheld that result.
 */
public record AgentTool(String name, String description, Map<String, Object> parameters, ToolHandler handler) {

    @FunctionalInterface
    public interface ToolHandler {
        String run(ClientUserDetails user, Map<String, Object> args) throws Exception;
    }
}

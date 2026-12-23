package com.xammer.cloud.xamai.spi;

/** A request from the model to run one tool. {@code argumentsJson} is the raw JSON object text. */
public record ToolCall(String id, String name, String argumentsJson) {

    public ToolCall {
        argumentsJson = argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson;
    }
}

package com.xammer.cloud.xamai.spi;

import java.util.Map;

/** A tool the model may call: its name, a description, and a JSON Schema for its arguments. */
public record ToolSpec(String name, String description, Map<String, Object> parametersSchema) {}

package com.xammer.cloud.xamai.spi;

import java.util.List;

/** The model's next turn: final text, or tool calls to run before it continues, and what the call cost. */
public record ModelReply(String content, List<ToolCall> toolCalls, ModelUsage usage) {

    public ModelReply {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        usage = usage == null ? ModelUsage.NONE : usage;
    }

    public ModelReply(String content, List<ToolCall> toolCalls) {
        this(content, toolCalls, ModelUsage.NONE);
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}

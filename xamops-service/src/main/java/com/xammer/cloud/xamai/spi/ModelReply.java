package com.xammer.cloud.xamai.spi;

import java.util.List;

/** The model's next turn: final text, or tool calls to run before it continues. */
public record ModelReply(String content, List<ToolCall> toolCalls) {

    public ModelReply {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}

package com.xammer.cloud.xamai.core;

import com.xammer.cloud.xamai.spi.ToolSpec;

import java.util.List;
import java.util.Optional;

/** A set of tools one agent run may call. The assistant uses {@link AgentToolRegistry}; other runs build their own. */
public interface ToolBox {

    List<ToolSpec> specs();

    Optional<AgentTool> find(String name);

    /** A tool box over a fixed list of tools. */
    static ToolBox of(List<AgentTool> tools) {
        List<AgentTool> copy = List.copyOf(tools);
        return new ToolBox() {
            @Override
            public List<ToolSpec> specs() {
                return copy.stream().map(t -> new ToolSpec(t.name(), t.description(), t.parameters())).toList();
            }

            @Override
            public Optional<AgentTool> find(String name) {
                return copy.stream().filter(t -> t.name().equals(name)).findFirst();
            }
        };
    }
}

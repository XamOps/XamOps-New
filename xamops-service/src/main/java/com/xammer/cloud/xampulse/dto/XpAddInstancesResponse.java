package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpAddInstancesResponse(int retainedInScope, int selectedNew, int alreadyInScope,
                                     int inScopeAfterSave, List<RegionAction> actions) {

    public XpAddInstancesResponse {
        actions = actions == null ? List.of() : List.copyOf(actions);
    }

    public enum ActionKind {
        APPROVE_STACK,
        APPLY_TAG,
        APPLY_TAG_AND_APPROVE_STACK
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RegionAction(String region, ActionKind kind, List<String> instanceIds,
                               String tagKey, String tagValue, XpStackLink stackLink) {
        public RegionAction {
            instanceIds = instanceIds == null ? List.of() : List.copyOf(instanceIds);
        }
    }
}

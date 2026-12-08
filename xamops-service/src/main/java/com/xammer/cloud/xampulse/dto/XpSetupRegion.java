package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpSetupRegion(String region, int candidateInstances, String stackState, String targetMode,
                            int covered, int reporting, Boolean configured, List<String> targetInstanceIds,
                            String tagKey, String tagValue, Boolean pendingTargetChange, String targetRevision) {

    public XpSetupRegion(String region, int candidateInstances, String stackState, String targetMode,
                         int covered, int reporting) {
        this(region, candidateInstances, stackState, targetMode, covered, reporting,
                null, null, null, null, null, null);
    }
}

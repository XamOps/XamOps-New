package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** The target a region uses again after a restore: exactly what its AWS stack runs. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpTargetRestoreResult(String region, String targetMode, List<String> instanceIds, String tagKey, String tagValue) {}

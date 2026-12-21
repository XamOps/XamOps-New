package com.xammer.cloud.xampulse.dto;

import java.util.List;

/** The Azure VMs the plan covers, by vmId. It replaces the previous selection. */
public record XpAzurePlanRequest(List<String> vmIds) {}

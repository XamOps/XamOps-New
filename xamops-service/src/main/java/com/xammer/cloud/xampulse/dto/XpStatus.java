package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * @param azure whether XamPulse also watches Azure VMs here ({@code xampulse.azure.enabled}); the screens then offer
 *              Azure connections next to AWS ones
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpStatus(boolean enabled, boolean demoAvailable, boolean azure) {}

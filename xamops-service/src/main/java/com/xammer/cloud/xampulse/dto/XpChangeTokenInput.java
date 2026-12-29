package com.xammer.cloud.xampulse.dto;

import jakarta.validation.constraints.NotNull;

/** Request to create a change ingest token for one account. */
public record XpChangeTokenInput(@NotNull Long accountId, String name) {}

package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * A change ingest token as the Setup page shows it. {@code token} is the raw value and is set only in the response that
 * creates it: lists never carry it, and the server keeps only its SHA-256 hash.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpChangeToken(Long id, Long accountId, String name, String prefix, Instant createdAt, String createdBy,
                            Instant lastUsedAt, String token) {}

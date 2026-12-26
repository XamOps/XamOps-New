package com.xammer.cloud.dto.autospotting.v2;

import java.time.Instant;

/**
 * The link that creates (or, for a rotation, updates) the customer's stack. The URL carries the ExternalId and is
 * shown to the owner only. {@code newExternalId} is set for a rotation only: the value to paste into the stack's
 * ExternalId parameter.
 */
public record AsQuickCreateDto(String url, String stackName, String region, String roleName, Instant expiresAt,
                               String capabilitiesNote, String newExternalId, String templateUrl) {
}

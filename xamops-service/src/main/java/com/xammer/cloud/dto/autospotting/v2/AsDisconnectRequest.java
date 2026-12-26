package com.xammer.cloud.dto.autospotting.v2;

/**
 * Body of the disconnect call. {@code confirmRoleMissing} is the owner's explicit confirmation that XamOps can no
 * longer change the groups (OQ-49); it only matters when the role is already missing.
 */
public record AsDisconnectRequest(String reason, boolean confirmRoleMissing) {
}

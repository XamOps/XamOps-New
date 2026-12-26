package com.xammer.cloud.dto.autospotting.v2;

import java.time.Instant;
import java.util.List;

/**
 * The AutoSpotting-only connection of an account (design 5.9). No ExternalId, session data or policy text.
 * {@code state} is null when no connection was ever started. {@code setupStatus} is {@code SETTING_UP} while the
 * customer's stack is still being created (a wait, not a failure). {@code missingActions} is filled when
 * {@code permissionsVerified} is false, and {@code recheckAvailable} says the panel may offer "Check again".
 */
public record AsConnectionDto(boolean available, String access, String state, boolean canManage,
                              String templateVersion, String latestVersion, boolean updateRequired,
                              List<StackCapabilityDto.Missing> missing, String versionStatus, String roleName,
                              String stackName, String stackRegion, String stackStatus, Boolean permissionsVerified,
                              List<String> missingActions, String failureCode, String setupStatus,
                              Instant lastVerifiedAt, Instant pendingExpiresAt, Instant roleMissingSince,
                              boolean throttled, boolean eventsEnabled, int managedGroupCount,
                              boolean recheckAvailable, String deleteStackUrl) {
}

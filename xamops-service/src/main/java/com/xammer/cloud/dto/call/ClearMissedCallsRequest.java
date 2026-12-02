package com.xammer.cloud.dto.call;

/**
 * Request to clear the missed-call bell.
 *
 * Carries the newest missed call the user could see when they pressed "Clear all",
 * so a call missed in the same moment is not cleared before they have seen it.
 */
public class ClearMissedCallsRequest {
    private Long upToParticipantId;

    public Long getUpToParticipantId() {
        return upToParticipantId;
    }

    public void setUpToParticipantId(Long upToParticipantId) {
        this.upToParticipantId = upToParticipantId;
    }
}

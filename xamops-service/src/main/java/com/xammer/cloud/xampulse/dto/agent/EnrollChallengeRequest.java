package com.xammer.cloud.xampulse.dto.agent;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * An agent asks for an enrolment nonce. EC2 agents send their region; Azure agents send {@code provider = "azure"} and
 * may send {@code nonceFormat = "digits"} for Azure's documented 10-digit nonce (see EnrollmentNonceService).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EnrollChallengeRequest(String region, String provider, String nonceFormat) {

    @JsonCreator
    public EnrollChallengeRequest {
    }

    /** An EC2 agent's request. */
    public EnrollChallengeRequest(String region) {
        this(region, null, null);
    }
}

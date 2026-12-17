package com.xammer.cloud.xampulse.dto.agent;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * An agent's enrolment. EC2 agents prove themselves with {@code stsRequest} (a signed sts:GetCallerIdentity) and send
 * their region. Azure agents send {@code provider = "azure"} and {@code attestation}: the {@code signature} field of the
 * VM's attested document from the Azure metadata service (base64 PKCS#7), fetched with the nonce. Their
 * {@code region} is only a hint; the VM's location is read from Azure.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EnrollRequest(String nonce, String region, StsRequest stsRequest, String agentVersion, String os, String arch,
                            String hostname, String provider, String attestation) {

    @JsonCreator
    public EnrollRequest {
    }

    /** An EC2 agent's enrolment. */
    public EnrollRequest(String nonce, String region, StsRequest stsRequest, String agentVersion, String os, String arch, String hostname) {
        this(nonce, region, stsRequest, agentVersion, os, arch, hostname, null, null);
    }

    /** True when this is an Azure agent's enrolment. */
    public boolean azure() {
        return "azure".equals(provider);
    }
}

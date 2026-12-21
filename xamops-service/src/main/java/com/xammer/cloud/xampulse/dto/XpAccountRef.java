package com.xammer.cloud.xampulse.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * An account XamPulse can watch. {@code provider} is {@code AWS} or {@code AZURE}: an AWS account carries its account
 * id, an Azure one its subscription id.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record XpAccountRef(Long cloudAccountId, String awsAccountId, String name, XpAccountState state, boolean demo,
                           String provider, String azureSubscriptionId) {

    public static final String AWS = "AWS";
    public static final String AZURE = "AZURE";

    /** An AWS account. */
    public XpAccountRef(Long cloudAccountId, String awsAccountId, String name, XpAccountState state, boolean demo) {
        this(cloudAccountId, awsAccountId, name, state, demo, AWS, null);
    }
}

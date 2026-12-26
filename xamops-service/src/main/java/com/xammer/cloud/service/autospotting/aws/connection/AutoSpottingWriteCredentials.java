package com.xammer.cloud.service.autospotting.aws.connection;

/** The role, ExternalId and session name that sign an AutoSpotting write. {@code toString} carries no secret. */
public record AutoSpottingWriteCredentials(String roleArn, String externalId, String sessionName) {
    @Override
    public String toString() {
        return "AutoSpottingWriteCredentials[" + roleArn + "]";
    }
}

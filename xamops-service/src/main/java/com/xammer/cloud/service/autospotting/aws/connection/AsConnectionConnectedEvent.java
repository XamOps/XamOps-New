package com.xammer.cloud.service.autospotting.aws.connection;

/** Published after a probe connects an account. Used in the same JVM to invalidate caches, and by tests. */
public record AsConnectionConnectedEvent(Long cloudAccountId) {
}

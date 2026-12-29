package com.xammer.cloud.service.security;

import java.util.Map;

/**
 * Coverage of the built-in host security rules for one account, for the Security Center coverage body. Implemented by
 * XamPulse (present only while XamPulse is on).
 */
public interface HostRuleCoverageProvider {
    /**
     * Host counts per coverage state, whether the IP rules can be judged and a one-line message; an empty map when the
     * host rules are off (the key is then left out of the coverage body).
     */
    Map<String, Object> summaryFor(Long cloudAccountId);
}

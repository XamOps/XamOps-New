package com.xammer.cloud.xamai.spi;

/**
 * What one model call cost and where it ran.
 *
 * @param responseId the provider's id for this call (e.g. a Foundry response id), to find its trace; may be null
 * @param runtime    human-readable runtime, e.g. "Foundry Agent Service (xamai-1a2b3c4d5e)"
 */
public record ModelUsage(int inputTokens, int outputTokens, String responseId, String runtime) {

    public static final ModelUsage NONE = new ModelUsage(0, 0, null, null);
}

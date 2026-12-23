package com.xammer.cloud.xamai.spi;

/**
 * Screens text for prompt-injection attacks before the model reads it. One implementation per cloud
 * (Azure AI Prompt Shields, Amazon Bedrock Guardrails, Google Model Armor, ...), chosen with the model
 * provider by {@code xamai.provider}.
 *
 * <p>Two kinds of text are screened differently, because the attacks differ:
 * <ul>
 *   <li>the user's own message, for attempts to override the assistant's rules;</li>
 *   <li>tool results (cloud data such as resource names and tags), for instructions hidden in data.</li>
 * </ul>
 * The system prompt is never screened: it is trusted, and its rules look like attacks to a classifier.
 */
public interface SafetyProvider {

    /** Short stable id, e.g. "azure". */
    String id();

    /** Human-readable name shown to users, e.g. "Azure AI Prompt Shields". */
    String displayName();

    /** @throws SafetyCheckException if the check could not run */
    SafetyVerdict screenUserPrompt(String userPrompt);

    /** @throws SafetyCheckException if the check could not run */
    SafetyVerdict screenToolOutput(String toolOutput);
}

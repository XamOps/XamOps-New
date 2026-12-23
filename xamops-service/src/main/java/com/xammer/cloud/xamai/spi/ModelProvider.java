package com.xammer.cloud.xamai.spi;

import java.util.List;

/**
 * The reasoning model behind XamAI. One implementation per cloud (Azure OpenAI, Amazon Bedrock,
 * Google Vertex AI, ...), chosen by the {@code xamai.provider} setting.
 *
 * <p>This is the only seam the agent loop uses to reach a model. Implementations translate the
 * neutral {@link ChatMessage} and {@link ToolSpec} types to and from their vendor's wire format,
 * so nothing outside {@code providers.<cloud>} knows which vendor is in use.
 */
public interface ModelProvider {

    /** Short stable id, the value of {@code xamai.provider} that selects this implementation. */
    String id();

    /**
     * Sends the conversation and the tools the model may call, and returns its next turn: either
     * final text, or one or more tool calls.
     *
     * @throws IllegalStateException  if the provider is not configured (missing endpoint, model, ...)
     * @throws ModelProviderException if the call fails
     */
    ModelReply complete(List<ChatMessage> messages, List<ToolSpec> tools);
}

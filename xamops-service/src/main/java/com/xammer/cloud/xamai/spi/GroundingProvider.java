package com.xammer.cloud.xamai.spi;

import java.util.List;

/**
 * Searches XamOps knowledge (cost playbooks, runbooks, product docs) so answers can cite a source instead
 * of guessing. One implementation per cloud (Azure AI Search, Amazon Bedrock Knowledge Bases, Vertex AI
 * Search, ...), chosen with the model provider by {@code xamai.provider}.
 *
 * <p>The knowledge is shared product content, not client data, so it carries no client scope.
 */
public interface GroundingProvider {

    String id();

    /** Human-readable name, e.g. "Azure AI Search". */
    String displayName();

    /**
     * @return up to {@code top} passages, most relevant first; empty when nothing matches
     * @throws GroundingException if the search could not run
     */
    List<GroundingPassage> search(String query, int top);
}

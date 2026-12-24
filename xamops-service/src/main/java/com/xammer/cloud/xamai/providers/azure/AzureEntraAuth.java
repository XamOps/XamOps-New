package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.azure.identity.ClientSecretCredentialBuilder;
import com.azure.identity.DefaultAzureCredentialBuilder;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Entra ID sign-in shared by the Azure providers. Not a Spring bean: each provider owns one, built from
 * the same {@code xamai.azure.*} settings.
 *
 * <p>Credential order: a service principal when tenant, client id and secret are all set (XamOps outside
 * Azure, values from AWS Secrets Manager as Spring properties); otherwise {@code DefaultAzureCredential}
 * (managed identity in Azure, {@code az login} on a developer machine). Tokens are cached and refreshed
 * five minutes before they expire.
 */
final class AzureEntraAuth {

    static final String COGNITIVE_SCOPE = "https://cognitiveservices.azure.com/.default";
    private static final Duration REFRESH_MARGIN = Duration.ofMinutes(5);
    private static final Duration TOKEN_TIMEOUT = Duration.ofSeconds(30);

    /** Token audience for Foundry projects (agents and the Responses API). */
    static final String FOUNDRY_SCOPE = "https://ai.azure.com/.default";

    /** Token audience for Azure AI Search. */
    static final String SEARCH_SCOPE = "https://search.azure.com/.default";

    private final Supplier<TokenCredential> credentialFactory;
    private final Function<String, RuntimeException> errorFactory;
    private final String scope;
    private volatile TokenCredential credential;
    private volatile AccessToken cached;

    /**
     * @param errorFactory builds the exception thrown when no token can be obtained, so each provider
     *                     reports failures in its own exception type
     */
    AzureEntraAuth(Supplier<TokenCredential> credentialFactory, Function<String, RuntimeException> errorFactory) {
        this(credentialFactory, errorFactory, COGNITIVE_SCOPE);
    }

    /** @param scope token audience, e.g. {@link #COGNITIVE_SCOPE} or {@link #SEARCH_SCOPE} */
    AzureEntraAuth(Supplier<TokenCredential> credentialFactory, Function<String, RuntimeException> errorFactory,
                   String scope) {
        this.credentialFactory = credentialFactory;
        this.errorFactory = errorFactory;
        this.scope = scope;
    }

    /** A service principal when all three values are set, otherwise {@code DefaultAzureCredential}. */
    static Supplier<TokenCredential> credentialFor(String tenantId, String clientId, String clientSecret) {
        if (hasText(tenantId) && hasText(clientId) && hasText(clientSecret)) {
            return () -> new ClientSecretCredentialBuilder()
                    .tenantId(tenantId.trim()).clientId(clientId.trim()).clientSecret(clientSecret.trim()).build();
        }
        return () -> new DefaultAzureCredentialBuilder().build();
    }

    /** "service-principal" or "default" (managed identity, az login, or process environment variables). */
    static String credentialKind(String tenantId, String clientId, String clientSecret) {
        return hasText(tenantId) && hasText(clientId) && hasText(clientSecret) ? "service-principal" : "default";
    }

    static boolean hasText(String v) {
        return v != null && !v.isBlank();
    }

    String bearerToken() {
        AccessToken token = cached;
        if (isFresh(token)) {
            return token.getToken();
        }
        synchronized (this) {
            if (isFresh(cached)) {
                return cached.getToken();
            }
            if (credential == null) {
                credential = credentialFactory.get();
            }
            AccessToken fresh;
            try {
                fresh = credential.getToken(new TokenRequestContext().addScopes(scope)).block(TOKEN_TIMEOUT);
            } catch (RuntimeException e) {
                RuntimeException wrapped = errorFactory.apply("Could not get an Entra ID token: " + e.getMessage());
                wrapped.initCause(e);
                throw wrapped;
            }
            if (fresh == null) {
                throw errorFactory.apply("Could not get an Entra ID token");
            }
            cached = fresh;
            return fresh.getToken();
        }
    }

    private static boolean isFresh(AccessToken token) {
        return token != null && token.getExpiresAt() != null
                && token.getExpiresAt().isAfter(OffsetDateTime.now().plus(REFRESH_MARGIN));
    }
}

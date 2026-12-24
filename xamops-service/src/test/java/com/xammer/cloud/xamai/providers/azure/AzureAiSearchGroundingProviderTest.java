package com.xammer.cloud.xamai.providers.azure;

import com.azure.core.credential.AccessToken;
import com.azure.core.credential.TokenRequestContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.GroundingException;
import com.xammer.cloud.xamai.spi.GroundingPassage;
import com.xammer.cloud.xamai.spi.GroundingProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AzureAiSearchGroundingProviderTest {

    private static final String ENDPOINT = "https://xamai-test.search.windows.net/";
    private static final String URL =
            "https://xamai-test.search.windows.net/indexes/xamai-playbooks/docs/search?api-version=2024-07-01";
    private static final String HITS = "{\"value\":[{\"@search.score\":3.1,\"title\":\"Storage spend spike\","
            + "\"section\":\"Recommended actions\",\"content\":\"Add lifecycle rules.\","
            + "\"source\":\"docs/xamai/playbooks/storage-spend-spike.md#recommended-actions\"}]}";

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<String> requestedScope = new AtomicReference<>();

    private AzureAiSearchGroundingProvider keyless() {
        return new AzureAiSearchGroundingProvider(mapper, ENDPOINT, "xamai-playbooks", "", () -> (TokenRequestContext ctx) -> {
            requestedScope.set(ctx.getScopes().get(0));
            return Mono.just(new AccessToken("search-token", OffsetDateTime.now().plusHours(1)));
        });
    }

    @Test
    void searchesTheIndexWithAnEntraTokenForTheSearchAudience() {
        AzureAiSearchGroundingProvider p = keyless();
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer search-token"))
                .andExpect(headerDoesNotExist("api-key"))
                .andExpect(jsonPath("$.search").value("storage spike"))
                .andExpect(jsonPath("$.top").value(3))
                .andRespond(withSuccess(HITS, MediaType.APPLICATION_JSON));

        List<GroundingPassage> found = p.search("storage spike", 3);

        assertEquals(1, found.size());
        assertEquals("Storage spend spike", found.get(0).title());
        assertEquals("Recommended actions", found.get(0).section());
        assertEquals("docs/xamai/playbooks/storage-spend-spike.md#recommended-actions", found.get(0).source());
        assertEquals("https://search.azure.com/.default", requestedScope.get());
        server.verify();
    }

    @Test
    void capsTopAtFive() {
        AzureAiSearchGroundingProvider p = keyless();
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        server.expect(requestTo(URL)).andExpect(jsonPath("$.top").value(5))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON));

        assertTrue(p.search("x", 50).isEmpty());
    }

    @Test
    void aBlankQueryReturnsNothingWithoutCallingSearch() {
        AzureAiSearchGroundingProvider p = keyless();
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        assertTrue(p.search("  ", 3).isEmpty());
        server.verify();
    }

    @Test
    void usesTheApiKeyHeaderWhenSet() {
        AzureAiSearchGroundingProvider p = new AzureAiSearchGroundingProvider(mapper, ENDPOINT, "xamai-playbooks", "dev-key", () -> null);
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        server.expect(requestTo(URL)).andExpect(header("api-key", "dev-key")).andExpect(headerDoesNotExist("Authorization"))
                .andRespond(withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON));
        p.search("x", 3);
        server.verify();
    }

    @Test
    void failuresAreGroundingExceptions() {
        AzureAiSearchGroundingProvider p = keyless();
        MockRestServiceServer server = MockRestServiceServer.bindTo(p.restTemplate()).build();
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThrows(GroundingException.class, () -> p.search("x", 3));

        assertThrows(GroundingException.class, () ->
                new AzureAiSearchGroundingProvider(mapper, "", "i", "", () -> null).search("x", 3));
    }

    // ─── Spring wiring ───────────────────────────────────────────

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withUserConfiguration(AzureAiSearchGroundingProvider.class);

    @Test
    void startsThroughSpringWithNoSettings() {
        runner.run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(GroundingProvider.class));
    }

    @Test
    void isNotCreatedWhenGroundingIsDisabledOrAnotherProviderIsSelected() {
        runner.withPropertyValues("xamai.grounding.enabled=false")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(GroundingProvider.class));
        runner.withPropertyValues("xamai.provider=bedrock")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(GroundingProvider.class));
    }
}

package com.xammer.cloud.service.kytte;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The agent-key calls go to the configured Kytte host only, with the organisation key in X-API-Key. No live Kytte. */
class KytteAgentKeyClientTest {

    private MockRestServiceServer server;
    private KytteAgentKeyClient client;

    @BeforeEach
    void setUp() {
        RestTemplate http = new RestTemplate();
        server = MockRestServiceServer.bindTo(http).build();
        client = new KytteAgentKeyClient("https://kytte.test/api/", "org-key", http);
    }

    @Test
    void createsAKeyAndReturnsTheSecretOnce() {
        server.expect(requestTo("https://kytte.test/api/v2/agent-keys"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-API-Key", "org-key"))
                .andExpect(content().json("{\"name\":\"acme-retail-support\"}"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"id\":\"k-1\",\"name\":\"acme-retail-support\",\"prefix\":\"kyt_a_ab\",\"created_at\":\"2026-12-29T10:00:00Z\",\"key\":\"kyt_a_secret\"}"));
        KytteAgentKeyClient.CreatedKey k = client.create("acme-retail-support");
        assertThat(k.id()).isEqualTo("k-1");
        assertThat(k.key()).isEqualTo("kyt_a_secret");
        server.verify();
    }

    @Test
    void listsKeysAndRevokesOne() {
        server.expect(requestTo("https://kytte.test/api/v2/agent-keys?limit=200&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"items\":[{\"id\":\"k-1\",\"name\":\"a\",\"prefix\":\"kyt_a_ab\",\"last_used_at\":\"2026-12-29T10:00:00Z\"}],\"total\":1}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://kytte.test/api/v2/agent-keys/k-1"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        assertThat(client.list()).extracting(KytteAgentKeyClient.KeyInfo::lastUsedAt).containsExactly("2026-12-29T10:00:00Z");
        client.revoke("k-1");
        server.verify();
    }

    @Test
    void aKeyKytteNoLongerKnowsCountsAsRevoked() {
        server.expect(requestTo("https://kytte.test/api/v2/agent-keys/k-2")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        client.revoke("k-2");
        server.verify();
    }

    @Test
    void refusesKeyIdsThatAreNotPlainIds() {
        for (String bad : new String[]{"../traces", "k/1", "", "k?x=1", null}) {
            assertThatThrownBy(() -> client.revoke(bad)).as(String.valueOf(bad)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void saysSoWhenNotConfigured() {
        KytteAgentKeyClient none = new KytteAgentKeyClient("https://kytte.test", "", new RestTemplate());
        assertThat(none.configured()).isFalse();
        assertThatThrownBy(none::list).isInstanceOf(KytteCallException.class).hasMessage("kytte_not_configured");
    }

    @Test
    void reportsKytteErrorsByStatusOnly() {
        server.expect(requestTo("https://kytte.test/api/v2/agent-keys")).andRespond(withStatus(HttpStatus.FORBIDDEN).body("secret detail"));
        assertThatThrownBy(() -> client.create("x")).isInstanceOf(KytteCallException.class).hasMessage("kytte_upstream_403");
    }
}

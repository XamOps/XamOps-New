package com.xammer.cloud.xampulse.service.change;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class ChangeSanitizerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    @Test
    void secretNamedKeysAreDropped() throws Exception {
        String out = ChangeSanitizer.sanitizeDetail(json("{\"password\":\"p\",\"apiKey\":\"k\",\"AWS_SECRET_ACCESS_KEY\":\"s\","
                + "\"Authorization\":\"Bearer abc\",\"env\":{\"X\":\"1\"},\"pipeline\":\"build\",\"nested\":{\"db_token\":\"t\",\"stage\":\"deploy\"}}"));
        JsonNode n = json(out);
        assertThat(n.has("pipeline")).isTrue();
        assertThat(n.path("nested").path("stage").asText()).isEqualTo("deploy");
        for (String k : new String[]{"password", "apiKey", "AWS_SECRET_ACCESS_KEY", "Authorization", "env"}) {
            assertThat(n.has(k)).as(k).isFalse();
        }
        assertThat(n.path("nested").has("db_token")).isFalse();
        assertThat(out).doesNotContain("Bearer abc");
    }

    @Test
    void secretLookingValuesAreRedacted() throws Exception {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NSJ9.c2lnbmF0dXJlLXZhbHVl";
        String ghp = "ghp_" + "a".repeat(36);
        String out = ChangeSanitizer.sanitizeDetail(json("{\"note\":\"key AKIAABCDEFGHIJKLMNOP here\",\"j\":\"" + jwt + "\",\"g\":\"" + ghp
                + "\",\"cmd\":\"run password=hunter2 now\",\"s\":\"xoxb-1234567890-abcdef\",\"x\":\"xpc_" + "b".repeat(43) + "\"}"));
        assertThat(out).doesNotContain("AKIAABCDEFGHIJKLMNOP").doesNotContain(jwt).doesNotContain(ghp).doesNotContain("hunter2")
                .doesNotContain("xoxb-1234567890").doesNotContain("xpc_bbbb");
        assertThat(out).contains("[REDACTED_AWS_KEY]").contains("[REDACTED_JWT]").contains("[REDACTED_GITHUB_TOKEN]")
                .contains("password=[REDACTED]").contains("[REDACTED_SLACK_TOKEN]").contains("[REDACTED_CHANGE_TOKEN]");
    }

    @Test
    void scrubRemovesAPrivateKeyBlockAndKeepsOrdinaryText() {
        String pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIEow\nabc\n-----END RSA PRIVATE KEY-----";
        assertThat(ChangeSanitizer.scrub("k " + pem + " done")).isEqualTo("k [REDACTED_PRIVATE_KEY] done");
        assertThat(ChangeSanitizer.scrub("Deploy checkout-api v1.42 to prod")).isEqualTo("Deploy checkout-api v1.42 to prod");
    }

    @Test
    void containersDeeperThanThreeAreDropped() throws Exception {
        JsonNode n = json(ChangeSanitizer.sanitizeDetail(json("{\"a\":{\"b\":{\"c\":{\"d\":1},\"keep\":2}}}")));
        assertThat(n.path("a").path("b").path("keep").asInt()).isEqualTo(2);
        assertThat(n.path("a").path("b").has("c")).isFalse();
    }

    @Test
    void longStringsAreClippedAndArraysCapped() throws Exception {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < 30; i++) {
            arr.append(i == 0 ? "" : ",").append(i);
        }
        arr.append("]");
        JsonNode n = json(ChangeSanitizer.sanitizeDetail(json("{\"s\":\"" + "x".repeat(600) + "\",\"list\":" + arr + "}")));
        assertThat(n.path("s").asText()).hasSize(512);
        assertThat(n.path("list").size()).isEqualTo(20);
    }

    @Test
    void aResultOverEightKilobytesBecomesTruncated() throws Exception {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < 30; i++) {
            sb.append(i == 0 ? "" : ",").append("\"f").append(i).append("\":\"").append("y".repeat(500)).append("\"");
        }
        sb.append("}");
        String out = ChangeSanitizer.sanitizeDetail(json(sb.toString()));
        assertThat(out).isEqualTo("{\"truncated\":true}");
        String small = ChangeSanitizer.sanitizeDetail(json("{\"a\":\"b\"}"));
        assertThat(small.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(8192);
    }

    @Test
    void aDetailThatIsNotAnObjectBecomesEmpty() throws Exception {
        assertThat(ChangeSanitizer.sanitizeDetail(json("[1,2]"))).isEmpty();
        assertThat(ChangeSanitizer.sanitizeDetail(json("\"text\""))).isEmpty();
        assertThat(ChangeSanitizer.sanitizeDetail(null)).isEmpty();
    }
}

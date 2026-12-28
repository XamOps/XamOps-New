package com.xammer.cloud.xamai.providers.kytte;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.AnswerRecord;
import com.xammer.cloud.xamai.spi.TraceSink;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class KytteBridgeTraceSinkTest {

    private static final String URL = "http://bridge:5003/v1/events";
    private final ObjectMapper mapper = new ObjectMapper();

    private static AnswerRecord record(String answer) {
        return new AnswerRecord("chat", null, 7L, "904f8213", "what did we spend?", answer, false, false, false,
                "Azure AI Prompt Shields", "Foundry Agent Service (xamai-1)", 2, 3000, 77, 11009,
                List.of("resp_1"), List.of(
                        new AnswerRecord.Step("get_spend_summary", "{\"accountId\":\"904f8213\"}", "{\"mtd\":0.28}", false),
                        new AnswerRecord.Step("search_logs", "{}", "secret lines", true)));
    }

    private KytteBridgeTraceSink sink(boolean includeContent, MockRestServiceServer[] serverOut) {
        RestTemplate rt = new RestTemplate();
        serverOut[0] = MockRestServiceServer.bindTo(rt).build();
        return new KytteBridgeTraceSink(mapper, "http://bridge:5003/", includeContent, rt, Runnable::run);
    }

    @Test
    void metadataOnlyByDefault() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        KytteBridgeTraceSink sink = sink(false, server);
        server[0].expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.kind").value("chat"))
                .andExpect(jsonPath("$.clientId").value(7))
                .andExpect(jsonPath("$.runtime").value("Foundry Agent Service (xamai-1)"))
                .andExpect(jsonPath("$.inputTokens").value(3000))
                .andExpect(jsonPath("$.steps[0].tool").value("get_spend_summary"))
                .andExpect(jsonPath("$.steps[0].arguments").value("{\"accountId\":\"904f8213\"}"))
                .andExpect(jsonPath("$.question").doesNotExist())
                .andExpect(jsonPath("$.answer").doesNotExist())
                .andExpect(jsonPath("$.steps[0].result").doesNotExist())
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sink.record(record("INR 0.28"));
        server[0].verify();
    }

    @Test
    void contentIsSentOnlyWhenEnabledAndNeverForWithheldResults() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        KytteBridgeTraceSink sink = sink(true, server);
        server[0].expect(requestTo(URL))
                .andExpect(jsonPath("$.question").value("what did we spend?"))
                .andExpect(jsonPath("$.answer").value("INR 0.28"))
                .andExpect(jsonPath("$.steps[0].result").value("{\"mtd\":0.28}"))
                .andExpect(jsonPath("$.steps[1].withheld").value(true))
                .andExpect(jsonPath("$.steps[1].result").doesNotExist())
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        sink.record(record("INR 0.28"));
        server[0].verify();
    }

    @Test
    void longTextIsClippedBelowTheBridgeLimit() {
        KytteBridgeTraceSink sink = new KytteBridgeTraceSink(mapper, "http://bridge:5003", true, new RestTemplate(), Runnable::run);
        String answer = (String) sink.body(record("x".repeat(50_000))).get("answer");
        assertThat(answer.length()).isLessThanOrEqualTo(KytteBridgeTraceSink.MAX_TEXT + 3);
    }

    @Test
    void aDownBridgeNeverThrows() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        KytteBridgeTraceSink sink = sink(false, server);
        server[0].expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        sink.record(record("a"));
        server[0].verify();
    }

    @Test
    void aFullQueueDropsNewEventsInsteadOfBlocking() throws Exception {
        RestTemplate blocked = new RestTemplate() {
            @Override
            public <T> org.springframework.http.ResponseEntity<T> postForEntity(String url, Object request, Class<T> type,
                                                                                Object... vars) {
                try {
                    new CountDownLatch(1).await(2, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        };
        KytteBridgeTraceSink sink = new KytteBridgeTraceSink(mapper, "http://bridge:5003", false, blocked, null);
        long start = System.nanoTime();
        for (int i = 0; i < KytteBridgeTraceSink.QUEUE_SIZE + 50; i++) {
            sink.record(record("a"));
        }
        assertThat((System.nanoTime() - start) / 1_000_000).as("record() must not wait for the bridge").isLessThan(1500);
        assertThat(sink.dropped()).isGreaterThan(0);
        sink.shutdown();
    }

    @Test
    void wiringIsOffUnlessABridgeUrlIsSet() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean("objectMapper", ObjectMapper.class, ObjectMapper::new)
                .withBean("redisObjectMapper", ObjectMapper.class, ObjectMapper::new)
                .withUserConfiguration(KytteBridgeTraceSink.class);
        runner.run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(TraceSink.class));
        runner.withPropertyValues("xamai.kytte.bridge-url=http://bridge:5003")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().hasSingleBean(TraceSink.class);
                    assertEquals(KytteBridgeTraceSink.class, ctx.getBean(TraceSink.class).getClass());
                });
    }
}

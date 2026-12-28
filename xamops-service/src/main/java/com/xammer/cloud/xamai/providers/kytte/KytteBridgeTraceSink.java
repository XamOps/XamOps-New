package com.xammer.cloud.xamai.providers.kytte;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xamai.spi.AnswerRecord;
import com.xammer.cloud.xamai.spi.TraceSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PreDestroy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reports each XamAI answer to Kytte through the xamai-trace-bridge service.
 *
 * <p>Kytte's SDK exists only for Python and its wire format is private, so XamOps posts one small JSON event per
 * answer to the bridge, which writes the trace with Kytte's own SDK. Active only when {@code xamai.kytte.bridge-url}
 * is set. Fire and forget: events go through a small bounded queue and a single sender thread, a full queue drops the
 * newest events (counted and logged), and nothing here can slow down or fail an answer.
 *
 * <p>By default only metadata leaves XamOps: tools used, arguments, runtime, tokens, timing and ids. The question, the
 * answer and tool results are the customer's own text and data, so they are sent only when
 * {@code xamai.kytte.include-content=true}.
 */
@Component
@ConditionalOnExpression("'${xamai.kytte.bridge-url:}' != ''")
public class KytteBridgeTraceSink implements TraceSink {

    private static final Logger log = LoggerFactory.getLogger(KytteBridgeTraceSink.class);
    static final int QUEUE_SIZE = 200;
    /** The bridge refuses longer text; clip first so a long answer is shortened, not rejected. */
    static final int MAX_TEXT = 19_000;
    static final int MAX_STEP_TEXT = 4_000;

    private final ObjectMapper mapper;
    private final String eventsUrl;
    private final boolean includeContent;
    private final RestTemplate http;
    private final Executor executor;
    private final AtomicLong dropped = new AtomicLong();

    @Autowired
    public KytteBridgeTraceSink(@Qualifier("objectMapper") ObjectMapper mapper,
                                @Value("${xamai.kytte.bridge-url:}") String bridgeUrl,
                                @Value("${xamai.kytte.include-content:false}") boolean includeContent) {
        this(mapper, bridgeUrl, includeContent, newRestTemplate(), null);
    }

    /** Test seam: the HTTP client and the executor (a direct one makes sending synchronous). */
    KytteBridgeTraceSink(ObjectMapper mapper, String bridgeUrl, boolean includeContent, RestTemplate http,
                         Executor executor) {
        this.mapper = mapper;
        this.eventsUrl = bridgeUrl.trim().replaceAll("/+$", "") + "/v1/events";
        this.includeContent = includeContent;
        this.http = http;
        this.executor = executor != null ? executor : boundedSingleThread();
        log.info("XamAI traces go to the Kytte bridge at {} (content included: {})", eventsUrl, includeContent);
    }

    private static RestTemplate newRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1_000);
        factory.setReadTimeout(3_000);
        return new RestTemplate(factory);
    }

    private ExecutorService boundedSingleThread() {
        RejectedExecutionHandler dropNewest = (r, e) -> {
            long n = dropped.incrementAndGet();
            if (n == 1 || n % 100 == 0) {
                log.warn("XamAI trace queue is full; dropped {} trace(s) so far", n);
            }
        };
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(QUEUE_SIZE),
                r -> {
                    Thread t = new Thread(r, "xamai-kytte-sink");
                    t.setDaemon(true);
                    return t;
                }, dropNewest);
    }

    @Override
    public void record(AnswerRecord r) {
        try {
            Map<String, Object> body = body(r);
            executor.execute(() -> send(body));
        } catch (RuntimeException e) {
            log.debug("XamAI trace not queued: {}", e.toString());
        }
    }

    Map<String, Object> body(AnswerRecord r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", r.kind());
        m.put("reference", r.reference());
        m.put("clientId", r.clientId());
        m.put("accountId", r.accountId());
        if (includeContent) {
            m.put("question", clip(r.question(), MAX_TEXT));
            m.put("answer", clip(r.answer(), MAX_TEXT));
        }
        m.put("blocked", r.blocked());
        m.put("stoppedEarly", r.stoppedEarly());
        m.put("failed", r.failed());
        m.put("protection", r.protection());
        m.put("runtime", r.runtime());
        m.put("modelCalls", r.modelCalls());
        m.put("inputTokens", r.inputTokens());
        m.put("outputTokens", r.outputTokens());
        m.put("latencyMs", r.latencyMs());
        m.put("responseIds", r.responseIds().size() > 50 ? r.responseIds().subList(0, 50) : r.responseIds());
        List<Map<String, Object>> steps = new java.util.ArrayList<>();
        for (AnswerRecord.Step s : r.steps().subList(0, Math.min(50, r.steps().size()))) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("tool", clip(s.tool(), 100));
            step.put("arguments", clip(s.arguments() == null ? "{}" : s.arguments(), MAX_STEP_TEXT));
            if (includeContent && !s.withheld()) {
                step.put("result", clip(s.result(), MAX_TEXT));
            }
            step.put("withheld", s.withheld());
            steps.add(step);
        }
        m.put("steps", steps);
        m.values().removeIf(v -> v == null);
        return m;
    }

    private void send(Map<String, Object> body) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            http.postForEntity(eventsUrl, new HttpEntity<>(mapper.writeValueAsString(body), headers), String.class);
        } catch (Exception e) {
            // The bridge being down must never matter to an answer; one line, no payload.
            log.debug("Kytte bridge call failed: {}", e.getClass().getSimpleName());
        }
    }

    private static String clip(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    long dropped() {
        return dropped.get();
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService es) {
            es.shutdown();
        }
    }
}

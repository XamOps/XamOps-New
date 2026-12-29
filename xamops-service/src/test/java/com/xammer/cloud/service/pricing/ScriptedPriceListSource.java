package com.xammer.cloud.service.pricing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * The recorded Price List with knobs: a publication date per service and region, failures, a price
 * multiplier (a price change), and a latch that holds calls open, to test concurrency.
 */
final class ScriptedPriceListSource implements PriceListSource {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FixturePriceListSource fixtures;
    final Map<String, Instant> published = new ConcurrentHashMap<>();
    final Map<String, String> usdOverride = new ConcurrentHashMap<>();
    volatile Predicate<PriceQuery> fails = q -> false;
    volatile CountDownLatch hold;
    final AtomicInteger calls = new AtomicInteger();
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger maxInFlight = new AtomicInteger();
    final List<String> keys = java.util.Collections.synchronizedList(new ArrayList<>());

    ScriptedPriceListSource(FixturePriceListSource fixtures) {
        this.fixtures = fixtures;
    }

    void publish(String serviceCode, String region, Instant at) {
        published.put(serviceCode + "|" + region, at);
    }

    @Override
    public List<String> getProducts(PriceQuery query) {
        calls.incrementAndGet();
        keys.add(query.key());
        int now = inFlight.incrementAndGet();
        maxInFlight.accumulateAndGet(now, Math::max);
        try {
            CountDownLatch h = hold;
            if (h != null) {
                try {
                    if (!h.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("test latch never released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            if (fails.test(query)) {
                throw new IllegalStateException("simulated Price List failure");
            }
            Instant at = published.get(query.serviceCode() + "|" + query.regionCode());
            String usd = usdOverride.get(query.key());
            List<String> out = new ArrayList<>();
            for (String json : fixtures.getProducts(query)) {
                try {
                    ObjectNode p = (ObjectNode) MAPPER.readTree(json);
                    if (at != null) {
                        p.put("publicationDate", at.toString());
                    }
                    if (usd != null) {
                        p.path("terms").path("OnDemand").forEach(term -> term.path("priceDimensions")
                                .forEach(d -> ((ObjectNode) d.path("pricePerUnit")).put("USD", usd)));
                    }
                    out.add(p.toString());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
            return out;
        } finally {
            inFlight.decrementAndGet();
        }
    }

    /** A clock tests move by hand. */
    static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void set(Instant instant) {
            now = instant;
        }

        void advance(java.time.Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

package com.xammer.cloud.service.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link PriceListSource} over the GetProducts responses recorded live in {@code src/test/resources/aws-price-list}.
 * The recordings used broad filters, so this applies a query's own filters the way GetProducts does:
 * {@code TERM_MATCH} is an equal value, {@code CONTAINS} a substring, both ignoring case;
 * {@code productFamily} is the product's family, any other field an attribute. A {@link PriceQuery#GLOBAL}
 * query is answered from the {@code global} recordings, made without a region filter.
 */
public final class FixturePriceListSource implements PriceListSource {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** region to the products recorded there, one per SKU. */
    private final Map<String, List<JsonNode>> byRegion = new LinkedHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    public FixturePriceListSource() {
        Path root = root();
        try (DirectoryStream<Path> regions = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path region : regions) {
                List<JsonNode> products = new ArrayList<>();
                Set<String> skus = new HashSet<>();
                try (DirectoryStream<Path> files = Files.newDirectoryStream(region, "*.json")) {
                    for (Path file : files) {
                        try (InputStream in = Files.newInputStream(file)) {
                            for (JsonNode p : MAPPER.readTree(in)) {
                                if (skus.add(p.path("product").path("sku").asText())) {
                                    products.add(p);
                                }
                            }
                        }
                    }
                }
                byRegion.put(region.getFileName().toString(), products);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path root() {
        URL url = FixturePriceListSource.class.getClassLoader().getResource("aws-price-list");
        if (url == null) {
            throw new IllegalStateException("aws-price-list test resources missing");
        }
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    public Set<String> regions() {
        return byRegion.keySet();
    }

    public int calls() {
        return calls.get();
    }

    @Override
    public List<String> getProducts(PriceQuery query) {
        calls.incrementAndGet();
        List<String> out = new ArrayList<>();
        for (JsonNode p : byRegion.getOrDefault(query.regionCode(), List.of())) {
            JsonNode attributes = p.path("product").path("attributes");
            // A global query sends no regionCode filter (see SdkPriceListSource); the selector keeps the
            // products with none.
            if (!query.serviceCode().equals(attributes.path("servicecode").asText())
                    || (!query.global() && !query.regionCode().equals(attributes.path("regionCode").asText()))) {
                continue;
            }
            boolean matches = true;
            for (PriceQuery.Filter f : query.filters()) {
                String value = ("productFamily".equals(f.field())
                        ? p.path("product").path("productFamily") : attributes.path(f.field())).asText("");
                String v = value.toLowerCase(Locale.ROOT);
                String want = f.value().toLowerCase(Locale.ROOT);
                if (f.type() == PriceQuery.FilterType.TERM_MATCH ? !v.equals(want) : !v.contains(want)) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                out.add(p.toString());
            }
        }
        return out;
    }
}

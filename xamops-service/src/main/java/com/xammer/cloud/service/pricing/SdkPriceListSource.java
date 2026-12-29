package com.xammer.cloud.service.pricing;

import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.pricing.PricingClient;
import software.amazon.awssdk.services.pricing.model.Filter;
import software.amazon.awssdk.services.pricing.model.FilterType;
import software.amazon.awssdk.services.pricing.model.GetProductsRequest;
import software.amazon.awssdk.services.pricing.model.GetProductsResponse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link PriceListSource} on the Price List API ({@code GetProducts}, free, us-east-1 endpoint).
 *
 * <p>The shared {@code pricingClient} bean allows 4 s per call, which suits plan-time lookups. The
 * catalog reads each price once and then stores it, and some products (EC2 instances) are large, so its
 * calls get 20 s, with 10 s per attempt.
 */
@Component
public class SdkPriceListSource implements PriceListSource {

    /** A query here names one product; more than this many pages means its filters are wrong. */
    static final int MAX_PAGES = 10;
    private static final int PAGE_SIZE = 100;
    static final Duration CALL_TIMEOUT = Duration.ofSeconds(20);
    static final Duration ATTEMPT_TIMEOUT = Duration.ofSeconds(10);

    private final PricingClient pricing;

    public SdkPriceListSource(PricingClient pricingClient) {
        this.pricing = pricingClient;
    }

    @Override
    public List<String> getProducts(PriceQuery query) {
        List<Filter> filters = new ArrayList<>();
        if (!query.global()) {
            filters.add(Filter.builder().type(FilterType.TERM_MATCH).field("regionCode").value(query.regionCode())
                    .build());
        }
        for (PriceQuery.Filter f : query.filters()) {
            filters.add(Filter.builder()
                    .type(f.type() == PriceQuery.FilterType.CONTAINS ? FilterType.CONTAINS : FilterType.TERM_MATCH)
                    .field(f.field()).value(f.value()).build());
        }
        List<String> products = new ArrayList<>();
        String token = null;
        int pages = 0;
        do {
            GetProductsResponse response = pricing.getProducts(GetProductsRequest.builder()
                    .serviceCode(query.serviceCode())
                    .formatVersion("aws_v1")
                    .filters(filters)
                    .maxResults(PAGE_SIZE)
                    .nextToken(token)
                    .overrideConfiguration(o -> o.apiCallTimeout(CALL_TIMEOUT).apiCallAttemptTimeout(ATTEMPT_TIMEOUT))
                    .build());
            products.addAll(response.priceList());
            token = response.nextToken();
            pages++;
            if (token != null && !token.isEmpty() && pages >= MAX_PAGES) {
                throw new IllegalStateException("Price List returned more than " + MAX_PAGES * PAGE_SIZE
                        + " products for " + query.key());
            }
        } while (token != null && !token.isEmpty());
        return products;
    }
}

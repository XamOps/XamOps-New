package com.xammer.cloud.service.pricing;

import java.util.List;

/** Reads products from the AWS Price List; the seam tests replace with recorded responses. */
public interface PriceListSource {

    /**
     * Every product AWS returns for {@code query}'s region and filters, as the JSON strings GetProducts
     * gives. Throws when AWS cannot be read now; the caller must not store anything then.
     */
    List<String> getProducts(PriceQuery query);
}

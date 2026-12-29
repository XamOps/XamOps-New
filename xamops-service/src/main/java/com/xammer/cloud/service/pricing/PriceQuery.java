package com.xammer.cloud.service.pricing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * One AWS list price, named exactly: the Price List service, the region, the server-side filters that
 * narrow the products, and the usage type and unit the price must have.
 *
 * <p>The usage type is matched without its region prefix ({@code APS5-EBS:VolumeUsage.gp3} in
 * Hyderabad, {@code EBS:VolumeUsage.gp3} in N. Virginia) and must be equal, not merely contain the
 * suffix, so {@code EBS:VolumeUsage.MULTI_AZ_1.gp3} or {@code RegionalNatGateway-Hours} never stand in
 * for the price asked for. See {@link PriceSelector}.
 *
 * <p>{@link #key()} is the identity the catalog stores the price under. It is built from every field,
 * so two queries that would select different products never share a stored price.
 *
 * @param serviceCode     Price List service code, e.g. {@code AmazonEC2}
 * @param regionCode      AWS region id, e.g. {@code ap-south-2}, or {@link #GLOBAL} for a product AWS
 *                        lists with no region (the Global Accelerator fixed fee)
 * @param filters         server-side filters besides the region, in any order
 * @param exclusions      products to drop after the server returns them: any product whose attribute
 *                        equals the value. RDS Custom, for one, shares usage types with plain RDS.
 * @param usageTypeSuffix the usage type without its region prefix, e.g. {@code NatGateway-Hours}, or
 *                        {@link #ANY_USAGE_TYPE} where AWS's usage codes carry no meaning (WorkSpaces'
 *                        {@code AW-HW-1}): the filters alone must then name the product
 * @param unit            the price dimension's unit, e.g. {@code GB-Mo}; spellings AWS uses for the
 *                        same unit ({@code GB-month}, {@code Hours}) are accepted, see {@link PriceSelector}
 */
public record PriceQuery(String serviceCode, String regionCode, List<Filter> filters, List<Exclusion> exclusions,
                         String usageTypeSuffix, String unit) {

    /** Longest {@link #key()} the catalog table can hold. */
    public static final int MAX_KEY_LENGTH = 512;

    /**
     * The region of a product AWS lists for no region: its {@code regionCode} is empty and its usage
     * type has no region prefix. No region filter is sent, and the refresh job seeds no regional prices
     * for it.
     */
    public static final String GLOBAL = "global";

    /**
     * Any usage type of the region: for products whose usage codes are opaque, so the filters pick the
     * product by its attributes. {@link PriceSelector} still answers AMBIGUOUS when more than one product
     * is left at different prices.
     */
    public static final String ANY_USAGE_TYPE = "*";

    /** Filter types the Price List API accepts that this catalog uses. */
    public enum FilterType { TERM_MATCH, CONTAINS }

    /** One server-side Price List filter. */
    public record Filter(FilterType type, String field, String value) {
        public Filter {
            Objects.requireNonNull(type, "type");
            requireText(field, "field");
            requireText(value, "value");
        }

        static Filter term(String field, String value) {
            return new Filter(FilterType.TERM_MATCH, field, value);
        }

        static Filter contains(String field, String value) {
            return new Filter(FilterType.CONTAINS, field, value);
        }
    }

    /** Drops a returned product whose attribute {@code field} equals {@code value}. */
    public record Exclusion(String field, String value) {
        public Exclusion {
            requireText(field, "field");
            requireText(value, "value");
        }
    }

    public PriceQuery {
        requireText(serviceCode, "serviceCode");
        requireText(regionCode, "regionCode");
        requireText(usageTypeSuffix, "usageTypeSuffix");
        requireText(unit, "unit");
        List<Filter> sorted = new ArrayList<>(filters == null ? List.of() : filters);
        sorted.sort(Comparator.comparing(Filter::field).thenComparing(f -> f.type().name())
                .thenComparing(Filter::value));
        for (Filter f : sorted) {
            if ("regionCode".equals(f.field())) {
                throw new IllegalArgumentException("regionCode is a field of the query, not a filter");
            }
        }
        filters = List.copyOf(sorted);
        List<Exclusion> sortedExclusions = new ArrayList<>(exclusions == null ? List.of() : exclusions);
        sortedExclusions.sort(Comparator.comparing(Exclusion::field).thenComparing(Exclusion::value));
        exclusions = List.copyOf(sortedExclusions);
        if (key(serviceCode, regionCode, filters, exclusions, usageTypeSuffix, unit).length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("price key longer than " + MAX_KEY_LENGTH + " characters");
        }
    }

    /** A query with server-side filters only. */
    public static PriceQuery of(String serviceCode, String regionCode, List<Filter> filters, String usageTypeSuffix,
                                String unit) {
        return new PriceQuery(serviceCode, regionCode, filters, List.of(), usageTypeSuffix, unit);
    }

    /** Whether this is a {@link #GLOBAL} product. */
    public boolean global() {
        return GLOBAL.equals(regionCode);
    }

    /** The identity this price is stored under. */
    public String key() {
        return key(serviceCode, regionCode, filters, exclusions, usageTypeSuffix, unit);
    }

    private static String key(String serviceCode, String regionCode, List<Filter> filters,
                              List<Exclusion> exclusions, String usageTypeSuffix, String unit) {
        StringBuilder sb = new StringBuilder()
                .append(serviceCode).append('|').append(regionCode).append('|')
                .append(usageTypeSuffix).append('|').append(unit);
        for (Filter f : filters) {
            sb.append('|').append(f.field()).append(f.type() == FilterType.CONTAINS ? "~" : "=").append(f.value());
        }
        for (Exclusion e : exclusions) {
            sb.append('|').append(e.field()).append("!=").append(e.value());
        }
        return sb.toString();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}

package com.xammer.cloud.service.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Picks the one price a {@link PriceQuery} names from the products the Price List API returned, or says
 * why there is no single price.
 *
 * <p>The old lookups took the first product the API returned. A filter usually matches several products
 * (the Multi-AZ gp3 rate next to the plain one, Redis Extended Support next to the node rate, the PITR
 * backup rate next to table storage), and the API does not order them, so the same code was right in
 * one region and wrong in the next. Here a product counts only when its usage type, with the region's
 * own prefix removed, equals the one asked for and its unit is the one asked for. When the products
 * left disagree on the price, the answer is {@link CatalogPrice.Status#AMBIGUOUS} and nothing is
 * priced: a shown figure must be one AWS lists for exactly this resource.
 */
public final class PriceSelector {

    /**
     * The prefix AWS puts on usage types in each region, read from the live Price List on 2026-12-29
     * (EBS gp3 storage in every region and local zone). us-east-1 uses no prefix for most services and
     * {@code USE1-} for some (EKS, CloudWatch, EFS), so both are accepted there; eu-west-1 likewise
     * {@code EU-} for most and {@code EUW1-} for Amazon MQ. The product's own regionCode is checked as
     * well, so a second prefix cannot bring in another region's product.
     */
    static final Map<String, Set<String>> REGION_USAGE_PREFIXES = Map.ofEntries(
            Map.entry("us-east-1", Set.of("", "USE1-")),
            Map.entry("us-east-2", Set.of("USE2-")),
            Map.entry("us-west-1", Set.of("USW1-")),
            Map.entry("us-west-2", Set.of("USW2-")),
            Map.entry("af-south-1", Set.of("AFS1-")),
            Map.entry("ap-east-1", Set.of("APE1-")),
            Map.entry("ap-east-2", Set.of("APE2-")),
            Map.entry("ap-northeast-1", Set.of("APN1-")),
            Map.entry("ap-northeast-2", Set.of("APN2-")),
            Map.entry("ap-northeast-3", Set.of("APN3-")),
            Map.entry("ap-south-1", Set.of("APS3-")),
            Map.entry("ap-south-2", Set.of("APS5-")),
            Map.entry("ap-southeast-1", Set.of("APS1-")),
            Map.entry("ap-southeast-2", Set.of("APS2-")),
            Map.entry("ap-southeast-3", Set.of("APS4-")),
            Map.entry("ap-southeast-4", Set.of("APS6-")),
            Map.entry("ap-southeast-5", Set.of("APS7-")),
            Map.entry("ap-southeast-6", Set.of("APS8-")),
            Map.entry("ap-southeast-7", Set.of("APS9-")),
            Map.entry("ca-central-1", Set.of("CAN1-")),
            Map.entry("ca-west-1", Set.of("CAN2-")),
            Map.entry("eu-central-1", Set.of("EUC1-")),
            Map.entry("eu-central-2", Set.of("EUC2-")),
            Map.entry("eu-north-1", Set.of("EUN1-")),
            Map.entry("eu-south-1", Set.of("EUS1-")),
            Map.entry("eu-south-2", Set.of("EUS2-")),
            Map.entry("eu-west-1", Set.of("EU-", "EUW1-")),
            Map.entry("eu-west-2", Set.of("EUW2-")),
            Map.entry("eu-west-3", Set.of("EUW3-")),
            Map.entry("il-central-1", Set.of("ILC1-")),
            Map.entry("me-central-1", Set.of("MEC1-")),
            Map.entry("me-south-1", Set.of("MES1-")),
            Map.entry("mx-central-1", Set.of("MXC1-")),
            Map.entry("sa-east-1", Set.of("SAE1-")),
            Map.entry("sa-west-1", Set.of("SAW1-")),
            Map.entry("us-gov-east-1", Set.of("UGE1-")),
            Map.entry("us-gov-west-1", Set.of("UGW1-")),
            // Listed for no region at all: Global Accelerator's fixed fee is "Global-Accelerator-fixed-fee".
            Map.entry(PriceQuery.GLOBAL, Set.of("")));

    /**
     * Services whose usage types start with the region's own code and a hyphen instead of the short
     * prefix above: KMS writes {@code ap-south-1-KMS-Keys}, {@code us-east-1-KMS-Keys} in every region
     * (read from the Price List in ten regions on 2026-12-30), and its free tier is
     * {@code Global-KMS-Requests}, which this cannot match.
     */
    static final Set<String> REGION_CODE_PREFIX_SERVICES = Set.of("awskms");

    /**
     * A region launched after the table above: one prefix shaped like every known one (letters, then
     * digits). It cannot swallow a qualifier such as {@code TS-} or {@code Outposts-}, because those
     * have no digits and the table only falls back to this outside us-east-1, where every usage type
     * carries the region prefix.
     */
    private static final String UNKNOWN_REGION_PREFIX = "[A-Z]{2,4}[0-9]{1,2}-";

    /** Spellings AWS uses for the same unit in different products (io2 storage is "GB-month"). */
    private static final Map<String, String> UNIT_SYNONYMS = Map.of(
            "gb-month", "gb-mo",
            "hours", "hrs",
            "hour", "hrs",
            "hr", "hrs");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PriceSelector() {
    }

    /**
     * The outcome of one selection, with what was considered, for logs.
     *
     * @param publishedAt the newest {@code publicationDate} among all the products returned, matching or
     *                    not: when AWS last published this service's price list. Null when none had one.
     */
    public record Selection(CatalogPrice.Status status, List<PriceTier> tiers, String sku, String description,
                            int matchingProducts, String detail, Instant publishedAt) {
        public Selection {
            tiers = tiers == null ? List.of() : List.copyOf(tiers);
            if (status == CatalogPrice.Status.FOUND && tiers.isEmpty()) {
                throw new IllegalArgumentException("a found price needs at least one tier");
            }
        }
    }

    /**
     * Selects the price for {@code query} from {@code priceList}, the JSON strings GetProducts returned.
     * Never throws for malformed products: they are skipped and counted in the detail.
     */
    public static Selection select(PriceQuery query, List<String> priceList) {
        Pattern usageType = usageTypePattern(query.serviceCode(), query.regionCode(), query.usageTypeSuffix());
        String wantedUnit = normaliseUnit(query.unit());
        List<Candidate> candidates = new ArrayList<>();
        int unreadable = 0;
        int wrongUnit = 0;
        Instant publishedAt = null;
        for (String json : priceList == null ? List.<String>of() : priceList) {
            JsonNode product;
            try {
                product = MAPPER.readTree(json);
            } catch (Exception e) {
                unreadable++;
                continue;
            }
            Instant published = publicationDate(product);
            if (published != null && (publishedAt == null || published.isAfter(publishedAt))) {
                publishedAt = published;
            }
            JsonNode attributes = product.path("product").path("attributes");
            if (!inRegion(query, attributes)) {
                continue;
            }
            if (!usageType.matcher(attributes.path("usagetype").asText("")).matches()) {
                continue;
            }
            if (excluded(query, attributes)) {
                continue;
            }
            List<PriceTier> tiers = new ArrayList<>();
            String description = null;
            boolean readable = true;
            for (JsonNode dimension : onDemandDimensions(product)) {
                if (!wantedUnit.equals(normaliseUnit(dimension.path("unit").asText("")))) {
                    continue;
                }
                PriceTier tier = tier(dimension);
                if (tier == null) {
                    readable = false;
                    break;
                }
                tiers.add(tier);
                if (description == null) {
                    description = dimension.path("description").asText(null);
                }
            }
            if (!readable) {
                unreadable++;
                continue;
            }
            if (tiers.isEmpty()) {
                wrongUnit++;
                continue;
            }
            tiers.sort(Comparator.comparing(PriceTier::beginRange));
            candidates.add(new Candidate(product.path("product").path("sku").asText(null), tiers, description));
        }

        String counts = "unreadable=" + unreadable + ", other unit=" + wrongUnit;
        if (candidates.isEmpty()) {
            return new Selection(CatalogPrice.Status.NOT_FOUND, List.of(), null, null, 0,
                    "no product with usage type " + query.usageTypeSuffix() + " in " + query.unit() + " ("
                            + counts + ")", publishedAt);
        }
        candidates.sort(Comparator.comparing(c -> c.sku == null ? "" : c.sku));
        Candidate first = candidates.get(0);
        for (Candidate other : candidates) {
            if (!PriceTier.sameTiers(first.tiers, other.tiers)) {
                return new Selection(CatalogPrice.Status.AMBIGUOUS, List.of(), null, null, candidates.size(),
                        candidates.size() + " products match with different prices (" + counts + ")",
                        publishedAt);
            }
        }
        return new Selection(CatalogPrice.Status.FOUND, first.tiers, first.sku, first.description,
                candidates.size(), candidates.size() + " matching product(s) (" + counts + ")", publishedAt);
    }

    /** The usage type pattern: the region's prefix, then exactly the suffix asked for. */
    static Pattern usageTypePattern(String regionCode, String suffix) {
        return usageTypePattern(null, regionCode, suffix);
    }

    /**
     * {@link #usageTypePattern(String, String)} for one Price List service: a service in
     * {@link #REGION_CODE_PREFIX_SERVICES} takes the region code and a hyphen as its only prefix.
     */
    static Pattern usageTypePattern(String serviceCode, String regionCode, String suffix) {
        Set<String> prefixes = REGION_USAGE_PREFIXES.get(regionCode);
        String prefix;
        if (serviceCode != null && REGION_CODE_PREFIX_SERVICES.contains(serviceCode)
                && !PriceQuery.GLOBAL.equals(regionCode)) {
            prefix = "(?:" + Pattern.quote(regionCode + "-") + ")";
        } else if (prefixes == null) {
            prefix = "(?:" + UNKNOWN_REGION_PREFIX + ")";
        } else {
            List<String> alternatives = new ArrayList<>();
            for (String p : prefixes) {
                alternatives.add(Pattern.quote(p));
            }
            alternatives.sort(Comparator.naturalOrder());
            prefix = "(?:" + String.join("|", alternatives) + ")";
        }
        String rest = PriceQuery.ANY_USAGE_TYPE.equals(suffix) ? ".+" : Pattern.quote(suffix);
        return Pattern.compile("^" + prefix + rest + "$");
    }

    /**
     * Whether a product belongs to the query's region. A product with no {@code regionCode} attribute is
     * taken to be the region's (the API filtered on it); one that names a region must name this one. A
     * {@link PriceQuery#GLOBAL} query takes only products whose {@code regionCode} is empty or absent.
     */
    private static boolean inRegion(PriceQuery query, JsonNode attributes) {
        JsonNode region = attributes.path("regionCode");
        if (query.global()) {
            return region.asText("").isBlank();
        }
        return region.isMissingNode() || query.regionCode().equals(region.asText());
    }

    static String normaliseUnit(String unit) {
        String u = unit == null ? "" : unit.trim().toLowerCase(Locale.ROOT);
        return UNIT_SYNONYMS.getOrDefault(u, u);
    }

    /** A product's {@code publicationDate}, or null when it has none or it cannot be read. */
    static Instant publicationDate(JsonNode product) {
        String text = product.path("publicationDate").asText("");
        if (text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(text).toInstant();
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    private static boolean excluded(PriceQuery query, JsonNode attributes) {
        for (PriceQuery.Exclusion e : query.exclusions()) {
            if (e.value().equals(attributes.path(e.field()).asText(null))) {
                return true;
            }
        }
        return false;
    }

    private static List<JsonNode> onDemandDimensions(JsonNode product) {
        List<JsonNode> dimensions = new ArrayList<>();
        Iterator<JsonNode> terms = product.path("terms").path("OnDemand").elements();
        while (terms.hasNext()) {
            Iterator<JsonNode> dims = terms.next().path("priceDimensions").elements();
            while (dims.hasNext()) {
                dimensions.add(dims.next());
            }
        }
        return dimensions;
    }

    /** A price dimension as a tier, or null when its numbers cannot be read. */
    private static PriceTier tier(JsonNode dimension) {
        try {
            String usd = dimension.path("pricePerUnit").path("USD").asText(null);
            if (usd == null || usd.isBlank()) {
                return null;
            }
            String begin = dimension.path("beginRange").asText("0");
            String end = dimension.path("endRange").asText("Inf");
            return new PriceTier(new BigDecimal(begin.isBlank() ? "0" : begin),
                    "Inf".equalsIgnoreCase(end) || end.isBlank() ? null : new BigDecimal(end),
                    new BigDecimal(usd));
        } catch (RuntimeException e) {
            return null;
        }
    }


    private record Candidate(String sku, List<PriceTier> tiers, String description) {
    }
}

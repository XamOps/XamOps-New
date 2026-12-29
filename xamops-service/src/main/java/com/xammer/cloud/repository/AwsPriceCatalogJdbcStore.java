package com.xammer.cloud.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xammer.cloud.domain.AwsPriceCatalogRun;
import com.xammer.cloud.service.pricing.CatalogPrice;
import com.xammer.cloud.service.pricing.PriceCatalogStore;
import com.xammer.cloud.service.pricing.PriceQuery;
import com.xammer.cloud.service.pricing.PriceSelector;
import com.xammer.cloud.service.pricing.PriceTier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The AWS price catalog in Postgres ({@code V20261230_2__aws_price_catalog.sql}). Plain SQL rather than
 * JPA, so a save is one short transaction with a row lock and the nightly claim is one atomic UPDATE.
 */
@Repository
public class AwsPriceCatalogJdbcStore implements PriceCatalogStore {

    private static final Logger log = LoggerFactory.getLogger(AwsPriceCatalogJdbcStore.class);

    private static final String COLUMNS = "price_key, service_code, region_code, query_json, status, unit, tiers_json,"
            + " sku, description, detail, published_at, checked_at, changed_at";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM aws_price_catalog WHERE price_key = ?";

    /** Writes created_at itself: a table Hibernate created locally has no default for it. */
    private static final String INSERT = "INSERT INTO aws_price_catalog (" + COLUMNS + ", created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (price_key) DO NOTHING";

    private static final String UPDATE = "UPDATE aws_price_catalog SET query_json = ?, status = ?, unit = ?,"
            + " tiers_json = ?, sku = ?, description = ?, detail = ?, published_at = ?, checked_at = ?, changed_at = ?"
            + " WHERE price_key = ?";

    private static final String INSERT_CHANGE = "INSERT INTO aws_price_change (price_key, old_status, new_status,"
            + " old_tiers_json, new_tiers_json, changed_at) VALUES (?, ?, ?, ?, ?, ?)";

    private static final String ENSURE_RUN_ROW =
            "INSERT INTO aws_price_catalog_run (id) VALUES (?) ON CONFLICT (id) DO NOTHING";

    /** Claims the run when no one holds it or the holder started before the stale time. */
    private static final String CLAIM_RUN = "UPDATE aws_price_catalog_run SET owner = ?, started_at = ?"
            + " WHERE id = ? AND (owner IS NULL OR started_at IS NULL OR started_at < ?)";

    private static final String RELEASE_RUN = "UPDATE aws_price_catalog_run SET owner = NULL, started_at = NULL,"
            + " last_change_check_at = COALESCE(?, last_change_check_at),"
            + " last_full_check_at = COALESCE(?, last_full_check_at), last_outcome = ?"
            + " WHERE id = ? AND owner = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper = new ObjectMapper();

    /** @param dataSource the {@code @Primary} application DataSource */
    public AwsPriceCatalogJdbcStore(DataSource dataSource, PlatformTransactionManager transactionManager) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Override
    public Optional<StoredPrice> find(String key) {
        return jdbc.query(SELECT_ONE, rowMapper(), key).stream().filter(Objects::nonNull).findFirst();
    }

    @Override
    public List<StoredPrice> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM aws_price_catalog ORDER BY price_key", rowMapper())
                .stream().filter(Objects::nonNull).toList();
    }

    @Override
    public StoredPrice save(PriceQuery query, PriceSelector.Selection selection, Instant now) {
        Objects.requireNonNull(now, "now");
        String key = query.key();
        String queryJson = queryJson(query);
        String tiersJson = selection.status() == CatalogPrice.Status.FOUND ? tiersJson(selection.tiers()) : null;
        Timestamp at = Timestamp.from(now);
        Timestamp published = selection.publishedAt() == null ? null : Timestamp.from(selection.publishedAt());
        return tx.execute(status -> {
            Optional<StoredPrice> old = lockRow(key);
            if (old.isEmpty()) {
                int inserted = jdbc.update(INSERT, key, query.serviceCode(), query.regionCode(), queryJson,
                        selection.status().name(), query.unit(), tiersJson, selection.sku(), selection.description(),
                        selection.detail(), published, at, at, at);
                if (inserted == 1) {
                    return lockRow(key).orElseThrow();
                }
                // Another server stored it first; that row is committed now, so lock it and compare.
                old = lockRow(key);
                if (old.isEmpty()) {
                    throw new IllegalStateException("price " + key + " was neither inserted nor found");
                }
            }
            StoredPrice previous = old.get();
            if (previous.price().checkedAt() != null && previous.price().checkedAt().isAfter(now)) {
                return previous; // a newer answer is already stored
            }
            boolean changed = previous.price().status() != selection.status()
                    || !PriceTier.sameTiers(previous.price().tiers(), selection.tiers());
            Timestamp changedAt = changed ? at : Timestamp.from(previous.price().changedAt());
            jdbc.update(UPDATE, queryJson, selection.status().name(), query.unit(), tiersJson, selection.sku(),
                    selection.description(), selection.detail(), published, at, changedAt, key);
            if (changed) {
                jdbc.update(INSERT_CHANGE, key, previous.price().status().name(), selection.status().name(),
                        previous.price().found() ? tiersJson(previous.price().tiers()) : null, tiersJson, at);
                log.info("AWS price changed: {} {} {} -> {} {}", key, previous.price().status(),
                        previous.price().tiers(), selection.status(), selection.tiers());
            }
            return lockRow(key).orElseThrow();
        });
    }

    private Optional<StoredPrice> lockRow(String key) {
        return jdbc.query(SELECT_ONE + " FOR UPDATE", rowMapper(), key).stream().filter(Objects::nonNull).findFirst();
    }

    @Override
    public boolean claimRun(String owner, Instant now, Instant staleBefore) {
        jdbc.update(ENSURE_RUN_ROW, AwsPriceCatalogRun.SINGLETON_ID);
        return jdbc.update(CLAIM_RUN, owner, Timestamp.from(now), AwsPriceCatalogRun.SINGLETON_ID,
                Timestamp.from(staleBefore)) == 1;
    }

    @Override
    public RunState runState() {
        List<RunState> rows = jdbc.query("SELECT last_change_check_at, last_full_check_at, last_outcome"
                        + " FROM aws_price_catalog_run WHERE id = ?",
                (rs, i) -> new RunState(instant(rs, "last_change_check_at"), instant(rs, "last_full_check_at"),
                        rs.getString("last_outcome")),
                AwsPriceCatalogRun.SINGLETON_ID);
        return rows.isEmpty() ? new RunState(null, null, null) : rows.get(0);
    }

    @Override
    public void releaseRun(String owner, Instant changeCheckAt, Instant fullCheckAt, String outcome) {
        int rows = jdbc.update(RELEASE_RUN, changeCheckAt == null ? null : Timestamp.from(changeCheckAt),
                fullCheckAt == null ? null : Timestamp.from(fullCheckAt), outcome, AwsPriceCatalogRun.SINGLETON_ID,
                owner);
        if (rows != 1) {
            log.warn("Price catalog run of {} was not held when it ended (taken over as stale?)", owner);
        }
    }

    // ── row and JSON mapping ────────────────────────────────────────────────────

    /** Maps a row, or null for one that cannot be read (it is then skipped, never priced). */
    private RowMapper<StoredPrice> rowMapper() {
        return (rs, i) -> {
            String key = rs.getString("price_key");
            try {
                PriceQuery query = readQuery(rs.getString("query_json"));
                if (!key.equals(query.key())) {
                    log.warn("Stored price {} has a query whose key is now {}; ignoring it", key, query.key());
                    return null;
                }
                CatalogPrice.Status status = CatalogPrice.Status.valueOf(rs.getString("status"));
                List<PriceTier> tiers = status == CatalogPrice.Status.FOUND
                        ? readTiers(rs.getString("tiers_json")) : List.of();
                CatalogPrice price = new CatalogPrice(key, status, rs.getString("unit"), tiers, rs.getString("sku"),
                        rs.getString("description"), instant(rs, "checked_at"), instant(rs, "changed_at"));
                return new StoredPrice(price, query, instant(rs, "published_at"));
            } catch (RuntimeException e) {
                log.warn("Stored price {} cannot be read; ignoring it: {}", key, e.toString());
                return null;
            }
        };
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    String queryJson(PriceQuery query) {
        ObjectNode root = mapper.createObjectNode();
        root.put("serviceCode", query.serviceCode());
        root.put("regionCode", query.regionCode());
        root.put("usageTypeSuffix", query.usageTypeSuffix());
        root.put("unit", query.unit());
        ArrayNode filters = root.putArray("filters");
        for (PriceQuery.Filter f : query.filters()) {
            filters.addObject().put("type", f.type().name()).put("field", f.field()).put("value", f.value());
        }
        ArrayNode exclusions = root.putArray("exclusions");
        for (PriceQuery.Exclusion e : query.exclusions()) {
            exclusions.addObject().put("field", e.field()).put("value", e.value());
        }
        return root.toString();
    }

    PriceQuery readQuery(String json) {
        JsonNode root = readTree(json);
        List<PriceQuery.Filter> filters = new ArrayList<>();
        for (JsonNode f : root.path("filters")) {
            filters.add(new PriceQuery.Filter(PriceQuery.FilterType.valueOf(f.path("type").asText()),
                    f.path("field").asText(), f.path("value").asText()));
        }
        List<PriceQuery.Exclusion> exclusions = new ArrayList<>();
        for (JsonNode e : root.path("exclusions")) {
            exclusions.add(new PriceQuery.Exclusion(e.path("field").asText(), e.path("value").asText()));
        }
        return new PriceQuery(root.path("serviceCode").asText(), root.path("regionCode").asText(), filters,
                exclusions, root.path("usageTypeSuffix").asText(), root.path("unit").asText());
    }

    String tiersJson(List<PriceTier> tiers) {
        ArrayNode array = mapper.createArrayNode();
        for (PriceTier t : tiers) {
            ObjectNode o = array.addObject();
            o.put("beginRange", t.beginRange().toPlainString());
            if (t.endRange() == null) {
                o.putNull("endRange");
            } else {
                o.put("endRange", t.endRange().toPlainString());
            }
            o.put("usd", t.usd().toPlainString());
        }
        return array.toString();
    }

    List<PriceTier> readTiers(String json) {
        List<PriceTier> tiers = new ArrayList<>();
        for (JsonNode t : readTree(json)) {
            JsonNode end = t.path("endRange");
            tiers.add(new PriceTier(new BigDecimal(t.path("beginRange").asText()),
                    end.isNull() || end.isMissingNode() ? null : new BigDecimal(end.asText()),
                    new BigDecimal(t.path("usd").asText())));
        }
        return tiers;
    }

    private JsonNode readTree(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("unreadable JSON", e);
        }
    }

}

package com.xammer.cloud.xampulse.service.change;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xammer.cloud.xampulse.exception.XamPulseException;
import com.xammer.cloud.xampulse.service.platform.ClickHouseWrites;
import com.xammer.cloud.xampulse.service.stream.TicketStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChangeIngestServiceTest {

    private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");
    private static final long ACCOUNT = 7L;

    private static final class MemoryStore implements TicketStore {
        final Map<String, String> data = new HashMap<>();
        boolean broken;
        public void put(String k, String v, Duration ttl) { data.put(k, v); }
        public Optional<String> getAndDelete(String k) { return Optional.ofNullable(data.remove(k)); }
        public Optional<String> get(String k) { return Optional.ofNullable(data.get(k)); }
        public boolean putIfAbsent(String k, String v, Duration ttl) {
            if (broken) {
                throw new IllegalStateException("redis down");
            }
            return data.putIfAbsent(k, v) == null;
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<List<Object>> rows = new ArrayList<>();
    private SQLException fail;
    private final ClickHouseWrites writes = (table, columns, r) -> {
        if (fail != null) {
            throw fail;
        }
        rows.addAll(r);
    };
    private final MemoryStore store = new MemoryStore();
    private final ChangeIngestService service = new ChangeIngestService(new ChangeWriter(writes), store, Clock.fixed(NOW, ZoneOffset.UTC));

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    private ChangeIngestService.IngestResult ingest(String body) throws Exception {
        return service.ingest(ACCOUNT, json(body));
    }

    private String invalid(String body) {
        XamPulseException e = assertThrows(XamPulseException.class, () -> ingest(body));
        assertThat(e.getHttpStatus()).isEqualTo(400);
        assertThat(rows).isEmpty();
        return e.getMessage();
    }

    @Test
    void aMinimalDeployIsStoredWithDefaults() throws Exception {
        ChangeIngestService.IngestResult r = ingest("{\"title\":\"Deploy api v2\"}");
        assertThat(r.duplicate()).isFalse();
        assertThat(r.changeId()).hasSize(64);
        List<Object> row = rows.get(0);
        assertThat(row.get(0)).isEqualTo(ACCOUNT);
        assertThat(row.get(1)).isEqualTo(r.changeId());
        assertThat(row.get(2)).isEqualTo(Timestamp.from(NOW));
        assertThat(row.subList(4, 8)).containsExactly("DEPLOY_API", "DEPLOY", "SUCCEEDED", "Deploy api v2");
    }

    @Test
    void everyFieldIsStored() throws Exception {
        ingest("{\"id\":\"run-123\",\"title\":\"Deploy checkout-api v1.42\",\"category\":\"config\",\"status\":\"FAILED\","
                + "\"ts\":\"2026-03-01T09:48:00Z\",\"service\":\"checkout-api\",\"environment\":\"prod\",\"version\":\"v1.42\","
                + "\"commitSha\":\"3f9c2ab\",\"repo\":\"acme/shop\",\"actor\":\"ci-bot\",\"region\":\"us-east-1\","
                + "\"resources\":[\"i-1\",\"asg-web\"],\"hosts\":[\"i-1\",\"i-2\"],\"url\":\"https://github.com/acme/shop/actions/runs/123\"}");
        List<Object> row = rows.get(0);
        assertThat(row.get(1)).isEqualTo("run-123");
        assertThat(row.get(2)).isEqualTo(Timestamp.from(Instant.parse("2026-03-01T09:48:00Z")));
        assertThat(row.subList(4, 15)).containsExactly("DEPLOY_API", "CONFIG", "FAILED", "Deploy checkout-api v1.42", "checkout-api", "prod",
                "v1.42", "3f9c2ab", "acme/shop", "ci-bot", "us-east-1");
        assertThat((String[]) row.get(15)).containsExactly("i-1", "asg-web", "i-2");
        assertThat(row.get(16)).isEqualTo("https://github.com/acme/shop/actions/runs/123");
    }

    @Test
    void titleIsRequiredAndBounded() {
        assertThat(invalid("{}")).contains("title");
        assertThat(invalid("{\"title\":\"  \"}")).contains("title");
        assertThat(invalid("{\"title\":\"" + "t".repeat(301) + "\"}")).contains("title");
        assertThat(invalid("{\"title\":5}")).contains("title");
    }

    @Test
    void enumsAreChecked() {
        assertThat(invalid("{\"title\":\"t\",\"category\":\"REBOOT\"}")).contains("category");
        assertThat(invalid("{\"title\":\"t\",\"status\":\"DONE\"}")).contains("status");
    }

    @Test
    void tsMustBeIsoAndInsideTheWindow() {
        assertThat(invalid("{\"title\":\"t\",\"ts\":\"yesterday\"}")).contains("ts");
        assertThat(invalid("{\"title\":\"t\",\"ts\":\"2026-02-21T10:00:00Z\"}")).contains("ts");
        assertThat(invalid("{\"title\":\"t\",\"ts\":\"2026-03-01T10:11:00Z\"}")).contains("ts");
    }

    @Test
    void patternsAndLengthsAreChecked() {
        assertThat(invalid("{\"title\":\"t\",\"commitSha\":\"xyz\"}")).contains("commitSha");
        assertThat(invalid("{\"title\":\"t\",\"region\":\"US East\"}")).contains("region");
        assertThat(invalid("{\"title\":\"t\",\"id\":\"has space\"}")).contains("id");
        assertThat(invalid("{\"title\":\"t\",\"service\":\"" + "s".repeat(201) + "\"}")).contains("service");
        assertThat(invalid("{\"title\":\"t\",\"repo\":\"" + "r".repeat(301) + "\"}")).contains("repo");
        assertThat(invalid("{\"title\":\"t\",\"actor\":\"" + "a".repeat(201) + "\"}")).contains("actor");
    }

    @Test
    void resourcesAndHostsAreBounded() {
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i < 51; i++) {
            many.append(i == 0 ? "" : ",").append("\"i-").append(i).append("\"");
        }
        many.append("]");
        assertThat(invalid("{\"title\":\"t\",\"hosts\":" + many + "}")).contains("hosts");
        assertThat(invalid("{\"title\":\"t\",\"resources\":[\"" + "r".repeat(257) + "\"]}")).contains("resources");
        assertThat(invalid("{\"title\":\"t\",\"resources\":\"i-1\"}")).contains("resources");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://ci.example.com/1", "javascript:alert(1)", "https:///nohost", "https://user:pw@ci.example.com/1", "ftp://x.example.com"})
    void onlyHttpsUrlsWithAHostAreAccepted(String url) {
        assertThat(invalid("{\"title\":\"t\",\"url\":\"" + url + "\"}")).contains("url");
    }

    @Test
    void anHttpsUrlIsAccepted() throws Exception {
        ingest("{\"title\":\"t\",\"url\":\"https://ci.example.com/run/1\"}");
        assertThat(rows.get(0).get(16)).isEqualTo("https://ci.example.com/run/1");
    }

    @Test
    void theSameChangeTwiceIsADuplicateAndWrittenOnce() throws Exception {
        String body = "{\"id\":\"run-9\",\"title\":\"t\"}";
        assertThat(ingest(body).duplicate()).isFalse();
        ChangeIngestService.IngestResult again = ingest(body);
        assertThat(again.duplicate()).isTrue();
        assertThat(again.changeId()).isEqualTo("run-9");
        assertThat(rows).hasSize(1);
        assertThat(ingest("{\"id\":\"run-9\",\"title\":\"t\",\"status\":\"FAILED\"}").duplicate()).as("another status is a new event").isFalse();
        assertThat(rows).hasSize(2);
    }

    @Test
    void theDerivedIdIsStableForTheSamePayload() throws Exception {
        String body = "{\"title\":\"Deploy api\",\"service\":\"api\",\"version\":\"v2\",\"commitSha\":\"abcdef1\",\"ts\":\"2026-03-01T09:00:00Z\"}";
        ChangeIngestService.IngestResult first = ingest(body);
        ChangeIngestService.IngestResult second = ingest(body);
        assertThat(second.changeId()).isEqualTo(first.changeId());
        assertThat(second.duplicate()).isTrue();
        assertThat(ingest(body.replace("v2", "v3")).changeId()).isNotEqualTo(first.changeId());
    }

    @Test
    void theAccountIsTheArgumentWhateverTheBodySays() throws Exception {
        service.ingest(ACCOUNT, json("{\"title\":\"t\",\"accountId\":99,\"tenant\":99,\"tenant_id\":99}"));
        assertThat(rows.get(0).get(0)).isEqualTo(ACCOUNT);
    }

    @Test
    void detailIsSanitizedAndTitleScrubbedBeforeTheWrite() throws Exception {
        ingest("{\"title\":\"Deploy with AKIAABCDEFGHIJKLMNOP\",\"detail\":{\"password\":\"hunter2\",\"stage\":\"prod\",\"note\":\"token=abc123\"}}");
        List<Object> row = rows.get(0);
        assertThat((String) row.get(7)).doesNotContain("AKIA").contains("[REDACTED_AWS_KEY]");
        assertThat((String) row.get(17)).contains("\"stage\":\"prod\"").doesNotContain("hunter2").doesNotContain("abc123");
    }

    @Test
    void aBrokenDuplicateCheckStillWrites() throws Exception {
        store.broken = true;
        assertThat(ingest("{\"title\":\"t\"}").duplicate()).isFalse();
        assertThat(rows).hasSize(1);
    }

    @Test
    void aStoreFailureIs503AndDoesNotMarkTheChangeAsSeen() throws Exception {
        fail = new SQLException("down");
        XamPulseException e = assertThrows(XamPulseException.class, () -> ingest("{\"id\":\"run-1\",\"title\":\"t\"}"));
        assertThat(e.getHttpStatus()).isEqualTo(503);
        fail = null;
        assertThat(ingest("{\"id\":\"run-1\",\"title\":\"t\"}").duplicate()).as("the retry is stored").isFalse();
        assertThat(rows).hasSize(1);
    }

    @Test
    void aBodyThatIsNotAnObjectIsRefused() {
        assertThat(invalid("[1]")).contains("object");
    }
}

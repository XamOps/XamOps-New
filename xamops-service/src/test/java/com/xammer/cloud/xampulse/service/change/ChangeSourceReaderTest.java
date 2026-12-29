package com.xammer.cloud.xampulse.service.change;
import com.xammer.cloud.xampulse.dto.ChangeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
/** ChangeSourceReader: cache per account and window, missing data as notes, bounded waits, persistence, isolation. */
class ChangeSourceReaderTest {
    private static final Instant FROM = Instant.parse("2026-03-01T10:00:00Z");
    private static final Instant TO = Instant.parse("2026-03-01T12:05:00Z");
    private final List<ChangeEvent> written = Collections.synchronizedList(new ArrayList<>());
    private final List<ChangeSourceReader> readers = new ArrayList<>();
    private static void waitUntil(java.util.function.BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("condition not met in time");
            }
            Thread.sleep(10);
        }
    }
    @AfterEach
    void tearDown() {
        readers.forEach(ChangeSourceReader::shutdown);
    }
    /** A source that records each call and answers with what the test gives it. */
    private static final class FakeSource implements ChangeSource {
        final List<Long> calls = Collections.synchronizedList(new ArrayList<>());
        final List<List<String>> regions = Collections.synchronizedList(new ArrayList<>());
        volatile java.util.function.Function<Long, Read> answer = a -> new Read(List.of(change("ev-" + a, a)), null);
        @Override
        public String label() {
            return "AWS";
        }
        @Override
        public Read changes(Long accountId, List<String> r, Instant from, Instant to) {
            calls.add(accountId);
            regions.add(r);
            return answer.apply(accountId);
        }
    }
    private static ChangeEvent change(String id, long account) {
        return new ChangeEvent(id, account, FROM.plusSeconds(600), "CLOUDTRAIL", "NETWORK", "SUCCEEDED", "Security group sg-1 ingress changed",
                null, null, null, null, null, "arn:aws:iam::123456789012:user/alice", "us-east-1", List.of("sg-1"), null, "");
    }
    private ChangeSourceReader reader(FakeSource source, long waitMs, ChangeWriter writer) {
        ChangeSourceReader r = new ChangeSourceReader(writer, waitMs, 50);
        r.setSources(List.of(source));
        readers.add(r);
        return r;
    }
    private ChangeWriter recordingWriter() {
        return new ChangeWriter(null) {
            @Override
            public void write(ChangeEvent e, Instant receivedAt) {
                written.add(e);
            }
        };
    }
    @Test
    void aRepeatedLookupOfTheSameAccountAndWindowIsServedFromTheCache() {
        FakeSource source = new FakeSource();
        ChangeSourceReader r = reader(source, 2000, recordingWriter());
        ChangeSourceReader.Outcome first = r.read(7L, List.of("us-east-1"), FROM, TO, false);
        ChangeSourceReader.Outcome second = r.read(7L, List.of("us-east-1"), FROM, TO, false);
        assertThat(first.changes()).extracting(ChangeEvent::changeId).containsExactly("ev-7");
        assertThat(second).isEqualTo(first);
        assertThat(source.calls).containsExactly(7L);
        assertThat(first.notes()).isEmpty();
    }
    @Test
    void aPeekNeverStartsALookupAndTakesACachedWindowThatReachesFarEnough() {
        FakeSource source = new FakeSource();
        ChangeSourceReader r = reader(source, 2000, recordingWriter());
        assertThat(r.peek(7L, List.of("us-east-1"), FROM, TO)).isEqualTo(ChangeSourceReader.Outcome.NONE);
        assertThat(source.calls).isEmpty();
        ChangeSourceReader.Outcome full = r.read(7L, List.of("us-east-1"), FROM, TO, false);
        assertThat(r.peek(7L, List.of("us-east-1"), FROM, TO)).isEqualTo(full);
        // A shorter window with the same start is covered by the wider answer.
        assertThat(r.peek(7L, List.of("us-east-1"), FROM, TO.minusSeconds(240))).isEqualTo(full);
        // A longer window, another start, other regions or another account are not.
        assertThat(r.peek(7L, List.of("us-east-1"), FROM, TO.plusSeconds(60))).isEqualTo(ChangeSourceReader.Outcome.NONE);
        assertThat(r.peek(7L, List.of("us-east-1"), FROM.plusSeconds(60), TO)).isEqualTo(ChangeSourceReader.Outcome.NONE);
        assertThat(r.peek(7L, List.of("eu-west-1"), FROM, TO)).isEqualTo(ChangeSourceReader.Outcome.NONE);
        assertThat(r.peek(8L, List.of("us-east-1"), FROM, TO)).isEqualTo(ChangeSourceReader.Outcome.NONE);
        assertThat(source.calls).containsExactly(7L);
    }
    @Test
    void theCacheIsKeyedByAccountSoAnotherAccountNeverGetsTheseChanges() {
        FakeSource source = new FakeSource();
        ChangeSourceReader r = reader(source, 2000, recordingWriter());
        assertThat(r.read(7L, List.of("us-east-1"), FROM, TO, false).changes()).extracting(ChangeEvent::accountId).containsOnly(7L);
        assertThat(r.read(8L, List.of("us-east-1"), FROM, TO, false).changes()).extracting(ChangeEvent::changeId).containsExactly("ev-8");
        assertThat(source.calls).containsExactly(7L, 8L);
    }
    @Test
    void aChangeOfAnotherAccountFromASourceIsDropped() throws Exception {
        FakeSource source = new FakeSource();
        source.answer = a -> new ChangeSource.Read(List.of(change("mine", a), change("theirs", 99L)), null);
        ChangeSourceReader.Outcome o = reader(source, 2000, recordingWriter()).read(7L, List.of(), FROM, TO, false);
        assertThat(o.changes()).extracting(ChangeEvent::changeId).containsExactly("mine");
        waitUntil(() -> !written.isEmpty());
        assertThat(written).extracting(ChangeEvent::changeId).containsExactly("mine");
    }
    @Test
    void lookedUpChangesAreStoredOnceSoOtherViewsCanReuseThem() throws Exception {
        FakeSource source = new FakeSource();
        ChangeSourceReader r = reader(source, 2000, recordingWriter());
        r.read(7L, List.of("us-east-1"), FROM, TO, false);
        r.read(7L, List.of("us-east-1"), FROM, TO, false);
        waitUntil(() -> written.size() == 1);
        assertThat(written.getFirst().changeId()).isEqualTo("ev-7");
        assertThat(written.getFirst().accountId()).isEqualTo(7L);
    }
    @Test
    void aFailedStoreChangesNothingForTheCaller() {
        FakeSource source = new FakeSource();
        ChangeWriter failing = new ChangeWriter(null) {
            @Override
            public void write(ChangeEvent e, Instant receivedAt) throws SQLException {
                throw new SQLException("clickhouse down");
            }
        };
        ChangeSourceReader.Outcome o = reader(source, 2000, failing).read(7L, List.of(), FROM, TO, false);
        assertThat(o.changes()).hasSize(1);
        assertThat(o.notes()).isEmpty();
    }
    @Test
    void whatASourceCouldNotReadBecomesANote() {
        FakeSource source = new FakeSource();
        source.answer = a -> new ChangeSource.Read(List.of(), "CloudTrail is rate-limiting lookups for this account right now");
        ChangeSourceReader.Outcome o = reader(source, 2000, recordingWriter()).read(7L, List.of(), FROM, TO, false);
        assertThat(o.changes()).isEmpty();
        assertThat(o.notes()).containsExactly("AWS changes could not be read: CloudTrail is rate-limiting lookups for this account right now");
    }
    @Test
    void aSourceThatThrowsBecomesANoteNeverAFailure() {
        FakeSource source = new FakeSource();
        source.answer = a -> {
            throw new IllegalStateException("secret error text");
        };
        ChangeSourceReader.Outcome o = reader(source, 2000, recordingWriter()).read(7L, List.of(), FROM, TO, false);
        assertThat(o.notes()).containsExactly("AWS changes could not be read: the lookup failed");
        assertThat(String.join(" ", o.notes())).doesNotContain("secret error text");
    }
    @Test
    void aSlowLookupReturnsANoteInTimeAndFillsTheCacheForTheNextCaller() throws Exception {
        FakeSource source = new FakeSource();
        CountDownLatch release = new CountDownLatch(1);
        source.answer = a -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new ChangeSource.Read(List.of(change("slow", a)), null);
        };
        ChangeSourceReader r = reader(source, 100, recordingWriter());
        long started = System.nanoTime();
        ChangeSourceReader.Outcome alert = r.read(7L, List.of(), FROM, TO, true);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(alert.changes()).isEmpty();
        assertThat(alert.notes()).containsExactly("AWS changes could not be read: " + ChangeSourceReader.REASON_SLOW);
        // A second caller while the lookup runs shares it rather than starting another.
        r.read(7L, List.of(), FROM, TO, true);
        release.countDown();
        waitUntil(() -> r.read(7L, List.of(), FROM, TO, false).changes().size() == 1);
        assertThat(source.calls).containsExactly(7L);
    }
    @Test
    void missingDataIsCachedOnlyBriefly() {
        FakeSource source = new FakeSource();
        AtomicInteger n = new AtomicInteger();
        source.answer = a -> n.incrementAndGet() == 1
                ? new ChangeSource.Read(List.of(), "CloudTrail is rate-limiting lookups for this account right now")
                : new ChangeSource.Read(List.of(change("later", a)), null);
        ChangeSourceReader r = reader(source, 2000, recordingWriter());
        assertThat(r.read(7L, List.of(), FROM, TO, false).notes()).hasSize(1);
        // Served from the short-lived cache: no second lookup at once.
        assertThat(r.read(7L, List.of(), FROM, TO, false).notes()).hasSize(1);
        assertThat(source.calls).hasSize(1);
        assertThat(ChangeSourceReader.MISSING_TTL).isLessThan(ChangeSourceReader.FULL_TTL);
    }
    @Test
    void regionsAreASetSoTheirOrderDoesNotMissTheCache() {
        FakeSource source = new FakeSource();
        ChangeSourceReader r = reader(source, 2000, recordingWriter());
        r.read(7L, List.of("us-east-1", "eu-west-1"), FROM, TO, false);
        r.read(7L, List.of("eu-west-1", "us-east-1"), FROM, TO, false);
        assertThat(source.calls).hasSize(1);
        assertThat(source.regions.getFirst()).containsExactly("eu-west-1", "us-east-1");
    }
    @Test
    void withoutSourcesNothingIsLookedUp() {
        ChangeSourceReader r = new ChangeSourceReader(recordingWriter(), 2000, 50);
        readers.add(r);
        assertThat(r.read(7L, List.of(), FROM, TO, false)).isEqualTo(ChangeSourceReader.Outcome.NONE);
    }
}

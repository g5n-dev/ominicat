package io.ominicat.server;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.ominicat.core.Frame;
import io.ominicat.core.WorkerThreads;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ActivitySnapshotTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void sharedDescriptionKeepsTheFlatEventContract() throws Exception {
        var journal = new ActivityJournal();
        var frame = new ActivityJournal.Description("client", "request", "frame", "cause", "text", "hello");
        journal.append("peer", 7, 3, "echo", "enter", frame, "observed");
        var json = new ObjectMapper();
        var event = json.readTree(journal.json(0)).required("events").required(0);
        var expected = json.readTree("""
                {"seq":1,"sessionId":"peer","clientSessionId":"client","correlationId":"request",
                 "runId":"peer:correlation:request","frameId":"frame","causationId":"cause",
                 "invocationId":"peer:invocation:7","stageId":"stage-3","stageIndex":3,
                 "stageType":"echo","phase":"enter","frameType":"text","preview":"hello","outcome":"observed"}
                """);
        assertTrue(event.required("timeNanos").isTextual());
        assertEquals(expected, ((com.fasterxml.jackson.databind.node.ObjectNode) event).without("timeNanos"));
    }

    @Test void pausedEncodingSurvivesOverwriteAndCannotRepublishAnOlderPage() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var encodes = new AtomicInteger();
        var journal = new ActivityJournal(new ObjectMapper() {
            @Override public String writeValueAsString(Object value) throws JsonProcessingException {
                if (encodes.incrementAndGet() == 1) {
                    started.countDown();
                    try { assertTrue(release.await(5, SECONDS)); }
                    catch (InterruptedException failure) { throw new AssertionError(failure); }
                }
                return super.writeValueAsString(value);
            }
        });
        var source = journal.openSession();
        append(source, 0, 1100);
        try (var tasks = WorkerThreads.executor("journal-test-", 2)) {
            var old = tasks.submit(() -> journal.json(1000));
            try {
                assertTrue(started.await(3, SECONDS));
                tasks.submit(() -> append(source, 1100, 2300)).get(2, SECONDS);
                String current = journal.json(1000);
                assertPage(JSON.readTree(current), 1000, 2300);
                release.countDown();
                var frozen = JSON.readTree(old.get(2, SECONDS));
                assertPage(frozen, 1000, 1100);
                var events = frozen.path("events");
                for (int i = 0; i < events.size(); i++) {
                    assertEquals("sample-" + (1000 + i), events.get(i).path("preview").asText());
                }
                assertEquals(current, journal.json(1000));
                assertEquals(2, encodes.get(), "new page must survive the older in-flight encoder");
                append(source, 2300, 2301);
                assertPage(JSON.readTree(journal.json(1000)), 1000, 2301);
                assertEquals(3, encodes.get());
            } finally { release.countDown(); }
        }
    }

    @Test void cursorIdentityMattersEvenWhenTheRingIsUnchanged() throws Exception {
        var journal = new ActivityJournal();
        assertPage(JSON.readTree(journal.json(0)), 0, 0);
        assertPage(JSON.readTree(journal.json(Long.MAX_VALUE)), Long.MAX_VALUE, 0);
        append(journal.openSession(), 0, 1500);
        for (long cursor : List.of(0L, 475L, 476L, 477L, 998L, 1024L, 1499L, 1500L, 1501L, Long.MAX_VALUE)) {
            String page = journal.json(cursor);
            assertPage(JSON.readTree(page), cursor, 1500);
            assertEquals(page, journal.json(cursor));
        }
    }

    @Test void fourSessionsAndTwoReadersSeeConsistentSequenceAndGapFacts() throws Exception {
        var journal = new ActivityJournal();
        var ready = new CountDownLatch(6);
        List<Future<?>> jobs = new ArrayList<>();
        try (var tasks = WorkerThreads.executor("journal-race-", 6)) {
            for (int writer = 0; writer < 4; writer++) {
                var source = journal.openSession();
                jobs.add(tasks.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(3, SECONDS));
                    append(source, 0, 6000);
                    return null;
                }));
            }
            for (int reader = 0; reader < 2; reader++) {
                jobs.add(tasks.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(3, SECONDS));
                    long cursor = 0;
                    do {
                        var page = JSON.readTree(journal.json(cursor));
                        long latest = page.path("latestSeq").asLong();
                        assertTrue(latest >= cursor);
                        assertPage(page, cursor, latest);
                        cursor = page.path("nextCursor").asLong();
                    } while (cursor < 24000 && !Thread.currentThread().isInterrupted());
                    return null;
                }));
            }
            try { for (var job : jobs) job.get(8, SECONDS); }
            finally { for (var job : jobs) job.cancel(true); }
        }
        assertPage(JSON.readTree(journal.json(0)), 0, 24000);
    }

    private static void append(ActivitySession source, int start, int stop) {
        for (int i = start; i < stop; i++) source.record("output", new Frame.Text("sample-" + i), "offered");
    }

    private static void assertPage(JsonNode page, long after, long latest) {
        assertEquals(12, page.size());
        assertEquals(1, page.required("schemaVersion").asInt());
        assertFalse(page.required("streamId").asText().isEmpty());
        assertEquals(1024, page.required("capacity").asInt());
        assertEquals(128, page.required("pageSize").asInt());
        long oldest = latest == 0 ? 0 : Math.max(1, latest - 1023);
        long cursor = after > latest ? 0 : after;
        long lost = Math.max(0, oldest - 1 - cursor);
        long next = Math.min(latest, cursor + lost + 128);
        assertEquals(oldest, page.required("oldestSeq").asLong());
        assertEquals(latest, page.required("latestSeq").asLong());
        assertEquals(next, page.required("nextCursor").asLong());
        assertEquals(lost, page.required("lost").asLong());
        assertEquals(lost > 0, page.required("gap").asBoolean());
        assertEquals(after > latest, page.required("reset").asBoolean());
        assertEquals(after > latest || lost > 0, page.required("incomplete").asBoolean());
        var events = page.required("events");
        assertEquals(next - cursor - lost, events.size());
        for (int i = 0; i < events.size(); i++) {
            var event = events.get(i);
            assertEquals(16, event.size());
            assertEquals(cursor + lost + i + 1, event.required("seq").asLong());
            assertTrue(event.required("timeNanos").isTextual());
            Long.parseLong(event.path("timeNanos").asText());
            assertEquals("output", event.required("phase").asText());
            assertEquals("offered", event.required("outcome").asText());
        }
    }
}

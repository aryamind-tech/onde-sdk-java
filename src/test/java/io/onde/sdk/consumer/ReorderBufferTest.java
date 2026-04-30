package io.onde.sdk.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import io.onde.core.event.EventHash;
import io.onde.core.event.OndeEvent;
import io.onde.sdk.consumer.ReorderBuffer.DeliveryDecision;
import io.onde.sdk.consumer.ReorderBuffer.TimedOutEvent;
import io.onde.sdk.consumer.ReorderBuffer.TimeoutAction;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Acceptance tests for prompt 03.02 — {@link ReorderBuffer}. Drives the five scenarios from the
 * prompt:
 *
 * <ol>
 *   <li>In-order delivery — nothing buffered.
 *   <li>Out-of-order single dependency — B arrives before A, B is buffered, then released after A.
 *   <li>Multi-dependency partial satisfaction — buffered until the last dep arrives.
 *   <li>TTL expiry under {@code FAIL_FAST} — {@link CausalTimeoutException} raised via the sink.
 *   <li>TTL expiry under {@code SKIP_TO_AUDIT} — event surfaced via the audit sink.
 * </ol>
 *
 * Events are constructed directly as {@link OndeEvent} records with synthetic 32-byte fingerprints
 * so the tests run with no producer / chain wiring — the unit under test is the buffer's ordering
 * and TTL logic, not event genesis.
 */
class ReorderBufferTest {

    // -------------------------------------------------------------------------
    // (1) In-order delivery — nothing buffered
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("in-order delivery — events with satisfied predecessors deliver immediately")
    void inOrderDelivery() {
        ReorderBuffer buffer = ReorderBuffer.builder().build();

        OndeEvent a = event("a", List.of());
        OndeEvent b = event("b", List.of(a.hash()));

        DeliveryDecision dA = buffer.consume(a);
        assertThat(dA).isInstanceOf(DeliveryDecision.DeliverNow.class);
        buffer.onDependencyDelivered(a.hash());

        DeliveryDecision dB = buffer.consume(b);
        assertThat(dB)
                .as("b's predecessor a was already delivered, so b can be delivered immediately")
                .isInstanceOf(DeliveryDecision.DeliverNow.class);

        assertThat(buffer.size()).as("nothing should be buffered on the in-order path").isZero();
    }

    // -------------------------------------------------------------------------
    // (2) Out-of-order single dependency
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("out-of-order — B arrives first, B buffered, A arrives, B released")
    void outOfOrderSingleDep() {
        ReorderBuffer buffer = ReorderBuffer.builder().build();

        OndeEvent a = event("a", List.of());
        OndeEvent b = event("b", List.of(a.hash()));

        // B shows up first — its declared predecessor A has not been delivered yet.
        DeliveryDecision dB = buffer.consume(b);
        assertThat(dB).isInstanceOf(DeliveryDecision.Buffered.class);
        assertThat(((DeliveryDecision.Buffered) dB).missingDependencies())
                .containsExactly(a.hash());
        assertThat(buffer.size()).isEqualTo(1L);

        // A arrives next — it has no predecessors itself, so it's delivered immediately.
        DeliveryDecision dA = buffer.consume(a);
        assertThat(dA).isInstanceOf(DeliveryDecision.DeliverNow.class);

        // The caller delivers A and notifies the buffer. B becomes ready.
        List<OndeEvent> released = buffer.onDependencyDelivered(a.hash());
        assertThat(released)
                .as("releasing A's hash must surface B as newly ready")
                .containsExactly(b);
        assertThat(buffer.size()).as("B is gone from the buffer once released").isZero();
    }

    // -------------------------------------------------------------------------
    // (3) Multi-dependency partial satisfaction — still buffered
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("multi-dep — partial satisfaction keeps the event buffered until the last dep")
    void multiDependencyPartialSatisfaction() {
        ReorderBuffer buffer = ReorderBuffer.builder().build();

        OndeEvent a = event("a", List.of());
        OndeEvent b = event("b", List.of());
        OndeEvent c = event("c", List.of(a.hash(), b.hash()));

        DeliveryDecision dC = buffer.consume(c);
        assertThat(dC).isInstanceOf(DeliveryDecision.Buffered.class);
        assertThat(((DeliveryDecision.Buffered) dC).missingDependencies())
                .containsExactlyInAnyOrder(a.hash(), b.hash());

        // First predecessor lands. C still owes a dep — must not surface yet.
        List<OndeEvent> afterA = buffer.onDependencyDelivered(a.hash());
        assertThat(afterA).as("partial satisfaction must NOT release the buffered event").isEmpty();
        assertThat(buffer.size()).as("C remains buffered with one dep outstanding").isEqualTo(1L);

        // Second predecessor lands — C is now ready.
        List<OndeEvent> afterB = buffer.onDependencyDelivered(b.hash());
        assertThat(afterB).containsExactly(c);
        assertThat(buffer.size()).isZero();
    }

    // -------------------------------------------------------------------------
    // (4) TTL expiry under FAIL_FAST
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("TTL expiry FAIL_FAST — surfaces CausalTimeoutException via the failure sink")
    void ttlExpiryFailFast() {
        TestTicker ticker = new TestTicker();
        AtomicReference<CausalTimeoutException> captured = new AtomicReference<>();

        ReorderBuffer buffer =
                ReorderBuffer.builder()
                        .ttl(Duration.ofSeconds(30))
                        .timeoutAction(TimeoutAction.FAIL_FAST)
                        .ticker(ticker)
                        .evictionExecutor(Runnable::run)
                        .failureSink(captured::set)
                        .build();

        OndeEvent a = event("a", List.of());
        OndeEvent b = event("b", List.of(a.hash()));

        // B is buffered awaiting A — A never arrives.
        buffer.consume(b);
        assertThat(buffer.size()).isEqualTo(1L);

        // Walk the ticker past the TTL and force Caffeine to evaluate evictions.
        ticker.advance(Duration.ofSeconds(31));
        buffer.cleanUp();

        assertThat(captured.get())
                .as("FAIL_FAST must raise a CausalTimeoutException via the configured sink")
                .isNotNull();
        assertThat(captured.get().event()).isEqualTo(b);
        assertThat(captured.get().missingDependencies()).containsExactly(a.hash());
        assertThat(captured.get().ttl()).isEqualTo(Duration.ofSeconds(30));
        assertThat(buffer.size()).as("expired entry is gone from the buffer").isZero();
    }

    // -------------------------------------------------------------------------
    // (5) TTL expiry under SKIP_TO_AUDIT
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("TTL expiry SKIP_TO_AUDIT — event surfaced via the audit sink with warning")
    void ttlExpirySkipToAudit() {
        TestTicker ticker = new TestTicker();
        AtomicReference<TimedOutEvent> captured = new AtomicReference<>();

        ReorderBuffer buffer =
                ReorderBuffer.builder()
                        .ttl(Duration.ofMillis(500))
                        .timeoutAction(TimeoutAction.SKIP_TO_AUDIT)
                        .ticker(ticker)
                        .evictionExecutor(Runnable::run)
                        .auditSink(captured::set)
                        .build();

        OndeEvent a = event("a", List.of());
        OndeEvent b = event("b", List.of(a.hash()));

        buffer.consume(b);
        assertThat(buffer.size()).isEqualTo(1L);

        ticker.advance(Duration.ofSeconds(1));
        buffer.cleanUp();

        assertThat(captured.get())
                .as("SKIP_TO_AUDIT must deliver the timed-out event to the audit sink")
                .isNotNull();
        assertThat(captured.get().event()).isEqualTo(b);
        assertThat(captured.get().missingDependencies()).containsExactly(a.hash());
        assertThat(buffer.size()).isZero();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Build an {@link OndeEvent} with a deterministic hash derived from {@code label}, an empty
     * payload, and the supplied {@code intendedAfter}. The event is not chain-valid — parent hash,
     * signature, and HLC are placeholders — but the buffer only ever inspects {@code hash()} and
     * {@code intendedAfter()}, so the test is faithful where it matters.
     */
    private static OndeEvent event(String label, List<EventHash> intendedAfter) {
        return new OndeEvent(
                hashFromLabel(label),
                EventHash.GENESIS,
                /* hlc */ 0L,
                new byte[32],
                new byte[32],
                /* payload */ new byte[0],
                /* producerSignature */ new byte[0],
                List.copyOf(intendedAfter));
    }

    private static EventHash hashFromLabel(String label) {
        byte[] raw = new byte[EventHash.LENGTH];
        byte[] src = label.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        System.arraycopy(src, 0, raw, 0, Math.min(src.length, raw.length));
        return new EventHash(raw);
    }

    /**
     * Caffeine {@link Ticker} backed by an {@link AtomicLong} so tests can advance time
     * deterministically. Caffeine evaluates expirations lazily on the next access — pair {@link
     * #advance} with {@link ReorderBuffer#cleanUp()} to drive eviction synchronously.
     */
    private static final class TestTicker implements Ticker {
        private final AtomicLong nanos = new AtomicLong(0L);

        @Override
        public long read() {
            return nanos.get();
        }

        void advance(Duration d) {
            nanos.addAndGet(d.toNanos());
        }
    }
}

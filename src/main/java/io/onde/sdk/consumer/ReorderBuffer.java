package io.onde.sdk.consumer;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.RemovalCause;
import com.github.benmanes.caffeine.cache.RemovalListener;
import com.github.benmanes.caffeine.cache.Ticker;
import io.onde.core.event.EventHash;
import io.onde.core.event.OndeEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * CAUSAL-mode reorder buffer (T10 §7.3, invariant I6). Holds events whose declared causal
 * predecessors have not yet been delivered to the downstream consumer, and releases them — in
 * causal order — once those predecessors arrive. Enforces I6 by ensuring the consumer never sees
 * event B before event A when {@code B.intendedAfter} references {@code A.hash}.
 *
 * <h2>Lifecycle of an event</h2>
 *
 * <ol>
 *   <li>Caller invokes {@link #consume(OndeEvent)}. The buffer compares {@code event.intendedAfter}
 *       against its delivered-set.
 *   <li>If every declared predecessor is in the delivered-set, the buffer returns {@link
 *       DeliveryDecision.DeliverNow} — caller delivers immediately.
 *   <li>Otherwise the buffer stores the event, returns {@link DeliveryDecision.Buffered}, and
 *       starts the TTL clock.
 *   <li>When the caller successfully delivers any event, it calls {@link
 *       #onDependencyDelivered(EventHash)}. The buffer marks that hash as delivered and unblocks
 *       any buffered events whose remaining missing-dep set just became empty, returning them in
 *       the order they emerged.
 *   <li>If a buffered event's TTL elapses before all its predecessors arrive, the buffer routes it
 *       to the configured {@link TimeoutAction} — {@code FAIL_FAST} (raise {@link
 *       CausalTimeoutException}) or {@code SKIP_TO_AUDIT} (deliver anyway with a warning).
 * </ol>
 *
 * <h2>Concurrency</h2>
 *
 * <p>Caffeine provides per-key segmented locking via {@link Cache#asMap()}'s {@code compute}.
 * Mutations of buffered entries' missing-dep lists go through {@code compute}, which serialises
 * updates to a single key without blocking other keys. {@code consume} and {@code
 * onDependencyDelivered} can be invoked concurrently from different threads. The eviction listener
 * runs on a configurable executor — by default Caffeine's commonPool, which is fine for the default
 * FAIL_FAST log/throw and the SKIP_TO_AUDIT log/deliver paths since both are non-blocking and
 * side-effect-only.
 *
 * <h2>Why no thread-blocking</h2>
 *
 * <p>The buffer does not block on dependencies — that would chain consumer threads behind missing
 * upstream events and starve unrelated work. Instead the consume call is synchronous and
 * non-blocking: it either decides to deliver, or hands the event to the cache and returns. The
 * caller dispatches on the returned decision; cache eviction and dependency arrivals push events
 * back to the caller via return values from {@code onDependencyDelivered} and via the timeout
 * sinks.
 */
public final class ReorderBuffer {

    private static final Logger LOG = Logger.getLogger(ReorderBuffer.class.getName());

    /** Default TTL — 30 seconds, per the prompt and T10 §7.3 default. */
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(30);

    /** Default delivered-set capacity — bounded to keep memory flat under hot streams. */
    public static final int DEFAULT_DELIVERED_CACHE_SIZE = 100_000;

    /** Configurable behaviour when a buffered event's TTL elapses. */
    public enum TimeoutAction {
        /** Raise {@link CausalTimeoutException} via the failure sink. No event is delivered. */
        FAIL_FAST,
        /** Log a warning and deliver the event anyway via the audit sink, with the warning flag. */
        SKIP_TO_AUDIT
    }

    /** Outcome of {@link #consume(OndeEvent)}. */
    public sealed interface DeliveryDecision {
        /** Caller may deliver this event immediately — all predecessors have already arrived. */
        record DeliverNow(OndeEvent event) implements DeliveryDecision {
            public DeliverNow {
                Objects.requireNonNull(event, "event");
            }
        }

        /**
         * Event is parked in the buffer awaiting the listed predecessors. The caller must NOT
         * deliver this event yet; it will surface either via {@link
         * ReorderBuffer#onDependencyDelivered(EventHash)} or via the timeout sinks.
         */
        record Buffered(OndeEvent event, List<EventHash> missingDependencies)
                implements DeliveryDecision {
            public Buffered {
                Objects.requireNonNull(event, "event");
                missingDependencies = List.copyOf(missingDependencies);
            }
        }

        /**
         * The event has already been delivered (its hash is in the delivered-set). Returned to
         * uphold the "don't deliver the same event twice" invariant. The caller must drop the event
         * silently.
         */
        record AlreadyDelivered(OndeEvent event) implements DeliveryDecision {
            public AlreadyDelivered {
                Objects.requireNonNull(event, "event");
            }
        }
    }

    /** A buffered event that exceeded the TTL before its predecessors arrived. */
    public record TimedOutEvent(OndeEvent event, List<EventHash> missingDependencies) {
        public TimedOutEvent {
            Objects.requireNonNull(event, "event");
            missingDependencies = List.copyOf(missingDependencies);
        }
    }

    /** Internal cache value — bundles the event with bookkeeping needed for TTL and unblocking. */
    private record Entry(OndeEvent event, List<EventHash> missingDeps, long insertedAtMillis) {
        Entry {
            Objects.requireNonNull(event, "event");
            missingDeps = List.copyOf(missingDeps);
        }
    }

    private final Cache<EventHash, Entry> cache;
    private final Cache<EventHash, Boolean> delivered;
    private final TimeoutAction timeoutAction;
    private final Consumer<CausalTimeoutException> failureSink;
    private final Consumer<TimedOutEvent> auditSink;
    private final Duration ttl;

    private ReorderBuffer(Builder b) {
        this.ttl = b.ttl;
        this.timeoutAction = b.timeoutAction;
        this.failureSink = b.failureSink != null ? b.failureSink : defaultFailureSink();
        this.auditSink = b.auditSink != null ? b.auditSink : defaultAuditSink();

        RemovalListener<EventHash, Entry> listener = this::onRemoval;
        this.cache =
                Caffeine.newBuilder()
                        .expireAfterWrite(b.ttl)
                        .ticker(b.ticker)
                        .executor(b.evictionExecutor)
                        .removalListener(listener)
                        .build();

        this.delivered =
                Caffeine.newBuilder()
                        .maximumSize(b.deliveredCacheSize)
                        .ticker(b.ticker)
                        .<EventHash, Boolean>build();
    }

    /** Begin configuring a {@link ReorderBuffer}. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Decide whether {@code event} can be delivered now or must be buffered. Returns one of three
     * outcomes — see {@link DeliveryDecision}.
     */
    public DeliveryDecision consume(OndeEvent event) {
        Objects.requireNonNull(event, "event");

        EventHash key = event.hash();
        if (delivered.getIfPresent(key) != null) {
            return new DeliveryDecision.AlreadyDelivered(event);
        }

        // Snapshot the delivered-set against the event's declared predecessors. Dependencies
        // already delivered drop out; what remains is the wait-set.
        List<EventHash> missing = new ArrayList<>();
        for (EventHash dep : event.intendedAfter()) {
            if (delivered.getIfPresent(dep) == null) {
                missing.add(dep);
            }
        }

        if (missing.isEmpty()) {
            return new DeliveryDecision.DeliverNow(event);
        }

        long insertedAt = System.currentTimeMillis();
        cache.put(key, new Entry(event, missing, insertedAt));
        return new DeliveryDecision.Buffered(event, missing);
    }

    /**
     * Notify the buffer that {@code deliveredHash} has been delivered downstream. Records the hash
     * in the delivered-set and unblocks any buffered events whose remaining missing-dep set just
     * became empty. Returned events are the caller's responsibility to deliver in order; the buffer
     * does not retain them.
     */
    public List<OndeEvent> onDependencyDelivered(EventHash deliveredHash) {
        Objects.requireNonNull(deliveredHash, "deliveredHash");
        delivered.put(deliveredHash, Boolean.TRUE);

        ConcurrentMap<EventHash, Entry> map = cache.asMap();
        // Snapshot the keyset before iterating — concurrent eviction or insertion during the
        // walk shouldn't disturb the set we're operating against. We accept the small race
        // where a key vanishes between snapshot and compute; compute() handles a null entry.
        Set<EventHash> snapshot = new LinkedHashSet<>(map.keySet());

        // Insertion order in the cache approximates causal arrival order. Preserving that order
        // when returning newly-ready events keeps the caller's downstream delivery causally
        // consistent with how events arrived.
        List<OndeEvent> ready = new ArrayList<>();
        for (EventHash bufferedKey : snapshot) {
            map.compute(
                    bufferedKey,
                    (k, entry) -> {
                        if (entry == null) {
                            return null;
                        }
                        if (!entry.missingDeps.contains(deliveredHash)) {
                            return entry;
                        }
                        List<EventHash> remaining = new ArrayList<>(entry.missingDeps);
                        remaining.remove(deliveredHash);
                        if (remaining.isEmpty()) {
                            ready.add(entry.event);
                            return null;
                        }
                        return new Entry(entry.event, remaining, entry.insertedAtMillis);
                    });
        }
        return Collections.unmodifiableList(ready);
    }

    /**
     * Current count of buffered events — wire to a metrics gauge as {@code
     * onde.consumer.reorder_buffer.size}.
     */
    public long size() {
        cache.cleanUp();
        return cache.estimatedSize();
    }

    /** The configured timeout action, exposed for diagnostics. */
    public TimeoutAction timeoutAction() {
        return timeoutAction;
    }

    /** The configured TTL. */
    public Duration ttl() {
        return ttl;
    }

    /**
     * Force the cache to evaluate pending evictions. Caffeine evicts lazily — calling this drives
     * the eviction listener for any entry whose TTL has elapsed. Test-visible.
     */
    void cleanUp() {
        cache.cleanUp();
    }

    private void onRemoval(EventHash key, Entry entry, RemovalCause cause) {
        if (entry == null) {
            return;
        }
        if (cause != RemovalCause.EXPIRED) {
            // EXPLICIT (compute returned null when the entry was unblocked) and other causes are
            // not timeouts — they're either successful unblocks or normal cleanup. Skip routing.
            return;
        }
        TimedOutEvent timed = new TimedOutEvent(entry.event, entry.missingDeps);
        switch (timeoutAction) {
            case FAIL_FAST -> {
                CausalTimeoutException ex =
                        new CausalTimeoutException(entry.event, entry.missingDeps, ttl);
                failureSink.accept(ex);
            }
            case SKIP_TO_AUDIT -> {
                LOG.log(
                        Level.WARNING,
                        () ->
                                "reorder buffer SKIP_TO_AUDIT — event "
                                        + entry.event.hash()
                                        + " timed out waiting for "
                                        + entry.missingDeps.size()
                                        + " predecessor(s); delivering with warning flag");
                auditSink.accept(timed);
            }
            default -> throw new IllegalStateException("unknown timeoutAction: " + timeoutAction);
        }
    }

    private static Consumer<CausalTimeoutException> defaultFailureSink() {
        // Default sink rethrows, on Caffeine's eviction thread. Caffeine catches and logs
        // exceptions from removal listeners, so the throw is observable in operator logs but
        // does not crash the JVM. Most callers will install a custom sink that bridges to
        // their consumer-failure path (mark partition failed, alert, etc).
        return ex -> {
            LOG.log(Level.SEVERE, ex, () -> "reorder buffer FAIL_FAST — " + ex.getMessage());
            throw ex;
        };
    }

    private static Consumer<TimedOutEvent> defaultAuditSink() {
        // Default audit sink only logs — production callers must override with a real audit-log
        // writer, otherwise the timed-out event is dropped. Logging at INFO so the default is
        // discoverable without being noisy at WARN.
        return timed ->
                LOG.log(
                        Level.INFO,
                        () ->
                                "reorder buffer SKIP_TO_AUDIT (no audit sink configured) — "
                                        + "dropping event "
                                        + timed.event().hash());
    }

    /** Fluent configuration for {@link ReorderBuffer}. */
    public static final class Builder {

        private Duration ttl = DEFAULT_TTL;
        private TimeoutAction timeoutAction = TimeoutAction.FAIL_FAST;
        private int deliveredCacheSize = DEFAULT_DELIVERED_CACHE_SIZE;
        private Consumer<CausalTimeoutException> failureSink;
        private Consumer<TimedOutEvent> auditSink;
        private Ticker ticker = Ticker.systemTicker();
        private java.util.concurrent.Executor evictionExecutor = Runnable::run;

        private Builder() {}

        /** Buffer TTL — events whose predecessors don't arrive within this window time out. */
        public Builder ttl(Duration ttl) {
            this.ttl = Objects.requireNonNull(ttl, "ttl");
            return this;
        }

        /** What to do when a buffered event's TTL elapses. Defaults to {@code FAIL_FAST}. */
        public Builder timeoutAction(TimeoutAction action) {
            this.timeoutAction = Objects.requireNonNull(action, "action");
            return this;
        }

        /** Bound on the delivered-set — LRU eviction keeps memory flat under hot streams. */
        public Builder deliveredCacheSize(int size) {
            if (size <= 0) {
                throw new IllegalArgumentException("deliveredCacheSize must be > 0");
            }
            this.deliveredCacheSize = size;
            return this;
        }

        /** Sink invoked with the raised exception under {@code FAIL_FAST}. */
        public Builder failureSink(Consumer<CausalTimeoutException> sink) {
            this.failureSink = Objects.requireNonNull(sink, "sink");
            return this;
        }

        /** Sink invoked with the timed-out event under {@code SKIP_TO_AUDIT}. */
        public Builder auditSink(Consumer<TimedOutEvent> sink) {
            this.auditSink = Objects.requireNonNull(sink, "sink");
            return this;
        }

        /** Test hook — supply a deterministic ticker so TTL expiry is reproducible. */
        Builder ticker(Ticker ticker) {
            this.ticker = Objects.requireNonNull(ticker, "ticker");
            return this;
        }

        /** Test hook — run eviction on the calling thread for synchronous test assertions. */
        Builder evictionExecutor(java.util.concurrent.Executor executor) {
            this.evictionExecutor = Objects.requireNonNull(executor, "executor");
            return this;
        }

        public ReorderBuffer build() {
            return new ReorderBuffer(this);
        }
    }
}

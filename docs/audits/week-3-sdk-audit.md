# Week 3 SDK Audit — `onde-sdk-java`

**Audit date:** 2026-05-01
**Audited revision:** working tree (post prompts 03.01 → 03.05)
**Spec source:** `~/projects/onde/docs/onde_technical_spec_v2.1.docx`
**Audited code roots:**
- `src/main/java/io/onde/sdk/{causal,consumer,aggregation,annotations,compound,lifecycle,producer}`
- `src/test/java/io/onde/sdk/{causal,consumer,aggregation,compound}`

> **Note on package locations.** The audit prompt refers to
> `io.onde.sdk.consumer.CausalContext`, but the file actually lives at
> `io.onde.sdk.causal.CausalContext`. Likewise, `LifecycleAcceptanceTest`
> is at `src/test/java/io/onde/sdk/consumer/` (not `lifecycle/`). These
> are package-naming nits, not bugs — the audit follows the actual
> source tree.

---

## Summary table

| # | Dimension                | Critical | High | Medium | Low | Info | Total |
|---|--------------------------|---------:|-----:|-------:|----:|-----:|------:|
| 1 | Spec compliance          |    0     |  1   |   2    |  3  |  1   |   7   |
| 2 | Invariants               |    0     |  1   |   1    |  1  |  0   |   3   |
| 3 | Failure scenarios        |    0     |  3   |   3    |  3  |  0   |   9   |
| 4 | Error handling           |    0     |  0   |   2    |  3  |  1   |   6   |
| 5 | Resource leaks           |    0     |  1   |   1    |  2  |  1   |   5   |
| 6 | Concurrency              |    0     |  2   |   2    |  1  |  0   |   5   |
| 7 | Proto compatibility      |    0     |  0   |   1    |  1  |  1   |   3   |
| 8 | Configuration validation |    0     |  1   |   3    |  2  |  0   |   6   |
| **Total** |              |  **0**   | **9**| **15** |**16**| **4**| **44**|

**No critical findings.** SDK code is overall sound and the test suites
exercise the documented behaviours. The bulk of findings are
SDK-context **medium / low** issues (sharp edges in API surface,
missing validation, race windows that are hard but not impossible to
hit). The single highest-impact theme is **lifecycle-aware
`consume()` returning a misleading `DeliveryDecision.Buffered` when
it has actually dropped the event** (Findings 1.2 / 3.4 / 6.1 — all the
same root cause).

---

## Top 3 highest-priority findings

1. **`ReorderBuffer.consume()` lies about disposition on the
   already-decommissioned path.**
   `ReorderBuffer.java:286-288` returns
   `DeliveryDecision.Buffered` after firing the
   `decommissionedSink`, but the entry is **never** placed in the cache
   or `paused` map. A caller that drives action off the
   `DeliveryDecision` will wait for the event to surface via
   `onDependencyDelivered` or a timeout sink — and it never will. The
   `decommissionedSink` is the only signal, and a caller treating it
   as an out-of-band side effect will silently drop the event.
   *Severity: high.* Fix: introduce
   `DeliveryDecision.DroppedDecommissioned(event, producerId)`, or
   return `AlreadyDelivered`-shaped "terminal, no further action"
   variant. The current
   `LifecycleAcceptanceTest.decommissionFailsFast` (line 224) actually
   asserts the wrong-shaped return — fixing the API requires updating
   that assertion.

2. **`LifecycleApiImpl` writes are not durable per-write and have no
   counter-signature support.**
   `PartialAggregationStore` and `LifecycleApiImpl` both rely on
   `ProducerContext.writeEvent` defaults; lifecycle writes have no
   per-write fsync, and the
   `LifecycleEvent.counter_signature` field documented in T14 §23.2
   ("countersigned_by: ops-team-key — second sig for regulated
   decommission") is not populated by the impl
   (`LifecycleApiImpl.java:74-104`). For regulated workloads (the
   stated use case) this means a single-signature decommission goes
   onto the chain. *Severity: high.* Fix: add a
   `decommission(reason, successorProducerId, byte[] counterSignature)`
   overload (or a builder) and populate
   `LifecycleEvent.counter_signature`.

3. **`PartialAggregationStore` writes the partial-state record without
   `WriteOptions.setSync(true)`.**
   `PartialAggregationStore.java:103-119` calls `db.put(...)` with the
   default `WriteOptions`, so the WAL fsync-frequency is RocksDB's
   default (group-fsync, not per-write). The T12 exactly-once claim
   relies on the partial state being durable across a hard crash. On
   power loss the most recent partial-state write may be lost,
   re-presenting the aggregator with a stale view of inputs. *Severity:
   high.* Fix: construct a `WriteOptions` with `setSync(true)` (or
   `setDisableWAL(false) + setSync` per write), or document the
   weaker-durability behaviour in the class javadoc.

---

# Dimension 1 — Spec compliance

## 1.1 (Informational) `CausalContext` correctly uses `ScopedValue` per JEP-446

`io.onde.sdk.causal.CausalContext.java:53` declares the binding as a
`ScopedValue<List<EventHash>>`, not a `ThreadLocal`. The class javadoc
explicitly explains the JEP-446 / JEP-481 motivation
(`CausalContext.java:25-43`). Verified by
`CausalContextTest.virtualThreadsPropagateContext` covering both
self-bound virtual threads and `StructuredTaskScope.fork()`
inheritance.

## 1.2 (High) `ReorderBuffer.consume()` returns misleading `Buffered`
on the already-decommissioned path

**Location:** `ReorderBuffer.java:282-289`

```java
for (EventHash dep : missing) {
    String producerId = predecessorProducerIds.get(dep);
    if (producerId != null
            && producerStatus.get(producerId) == ProducerStatus.DECOMMISSIONED) {
        decommissionedSink.accept(new DecommissionedDependency(event, producerId, missing));
        return new DeliveryDecision.Buffered(event, missing);   // ← lie
    }
}
```

The cache.put on line 292 is **never executed** in this branch — the
entry is not parked, not in `paused`, not tracked anywhere — yet the
returned `DeliveryDecision.Buffered` advertises that it is waiting for
predecessors. Any caller that branches on `Buffered` to schedule a
follow-up (e.g. "wait for `onDependencyDelivered`") will silently drop
the event when no follow-up ever arrives.

**Why it matters:** SDK callers naturally treat `DeliveryDecision` as
the authoritative outcome. Side-channel sinks are easy to forget to
wire up. The acceptance test
(`LifecycleAcceptanceTest.java:223-229`) asserts
`Buffered.class` here, which canonises the misleading API.

**Fix:** Add a sealed variant
`DeliveryDecision.DroppedDecommissioned(event, producerId)` and return
that. Update the test assertion accordingly. *Severity: high.*

## 1.3 (Medium) `ReorderBuffer` exposes both `FAIL_FAST` and `SKIP_TO_AUDIT` policies but does not bound the `delivered` cache via configuration alongside the `paused` map

**Location:** `ReorderBuffer.java:78-84, 207-211`

The policy enum is correct and matches the spec
(I6 + T10 §7.3). The `delivered` cache is bounded
(`maximumSize(b.deliveredCacheSize)` line 209). The `paused` map
(`ConcurrentHashMap`, line 223) has **no upper bound** — entries stuck
in suspension forever accumulate without eviction. See also resource
leak finding 5.1. *Severity: medium.*

## 1.4 (Low) `@OndeAggregationProducer.correlationKey()` requires a string but no `default` value

**Location:**
`io.onde.sdk.annotations.OndeAggregationProducer.java:42-49`

The annotation requires `correlationKey()` (no `default ""`), so the
compiler enforces it. T11 §12 doesn't explicitly mandate a join key,
but the SDK does — the annotation is stricter than spec. This is fine
in practice but worth noting that compound joins with no correlation
(e.g. last-arrival joins) cannot be expressed via this annotation
today. *Severity: low.*

## 1.5 (Informational) `AggregationProducerProcessor` derives the idempotency token automatically

**Location:** `AggregationProducerProcessor.java:215-231`

`computeIdempotencyToken` sorts hashes via `Arrays::compareUnsigned`
then `MessageDigest.SHA-256`. Order-independence is verified by
`AggregationProducerProcessorTest.outOfOrderInputs` and
`idempotencyTokenMatchesSpec`. T12's *spec* shows `sha256(fraud_hash +
payment_hash)` without a sorting step — the SDK is **stricter** (sort
+ hash) which guarantees same-token-regardless-of-arrival, matching
the spec's intent. Could be argued either way; documenting the
deviation in the spec or in the SDK javadoc would close the loop.

## 1.6 (Medium) `LifecycleApi` covers only suspend / resume / decommission / transfer — counter-signature is not exposed

**Location:** `LifecycleApi.java:24-62`, `LifecycleApiImpl.java:74-104`

T14 §23.2 documents two decommission shapes — single-signature
(producer self-decommission) and counter-signed (regulated
decommission, "countersigned_by: ops-team-key"). The SDK's
`decommission(reason, successorProducerId)` only writes the
single-signature form. The proto carries `counter_signature` (visible
in `LifecycleEvent.COUNTER_SIGNATURE_FIELD_NUMBER`) but the impl never
sets it. *Severity: medium.* Fix: add an overload accepting a
counter-signature and a counter-signer fingerprint, and populate the
proto field.

## 1.7 (Low) `ReorderBuffer` reacts to all four lifecycle events but `transfer` is a status-flip only

**Location:** `ReorderBuffer.java:499-502`

`notifyTransferred` updates `producerStatus` to `TRANSFERRED` but does
nothing else — no entry-level effect. T14 §23.1 documents the
consumer-side response as "Trust store updates automatically.
Consumers continue without re-importing contact card." That is
correctly out of scope for the buffer (it's a trust-store concern), so
the buffer's no-op effect is correct. The status flip allows
downstream code to re-key signature verification at the right
boundary. Worth documenting that no entry-level action fires — current
javadoc (line 493-498) covers it. *Severity: low.*

## 1.8 (Low) `CompoundWriteBuilder` folds in `CausalContext` only when `intendedAfter` was not called explicitly

**Location:** `CompoundWriteBuilder.java:106-107`

```java
List<EventHash> resolved =
        intendedAfterExplicit ? intendedAfter : CausalContext.currentCausalHashes();
```

This matches the documented contract and the equivalent code in
`EventProducer.WriteRequestBuilder.send()` (`EventProducer.java:187-188`).
T22 doesn't explicitly require this, but T33 says causal context
propagation is automatic — so the compound builder is symmetric with
the regular builder. ✅ Compliant. *Severity: low (informational).*

## 1.9 (Low) `CompoundEvent.from(OndeEvent)` magic probe

**Location:** `CompoundEvent.java:43-63`,
`io.onde.core.compound.CompoundEventCodec.tryDecode`

`CompoundEvent.from` delegates to `CompoundEventCodec.tryDecode` which
internally inspects the `MAGIC` prefix
(`CompoundEventCodec.MAGIC_LENGTH`). Verified by
`CompoundEventAcceptanceTest.writeAndIterate` line 85-88. ✅
Compliant. *Severity: low (informational).*

---

# Dimension 2 — Invariants

## 2.1 (Low) **I3** — idempotency token derivation tested with same-inputs-different-order

**Location:** `AggregationProducerProcessorTest.java:236-244`,
`AggregationProducerProcessor.java:215-231`

`outOfOrderInputs` (line 248-263 of the test) and
`idempotencyTokenMatchesSpec` (line 282-307) prove order-independence.
`crashAfterOutputWrite` (line 192-235) proves dedup absorbs the
duplicate. ✅ Enforcement point: `EventProducer.send()` →
`ProducerContext.writeEvent(payload, token, intendedAfter)` →
RocksDB `cf_dedup` (server-side). Positive: out-of-order test.
Negative: double-write test. *Severity: low (good coverage).*

## 2.2 (High) **I6** — `ReorderBuffer` upholds the no-deliver-before-predecessors rule, **but the decommission path can deliver-by-omission**

**Location:** `ReorderBuffer.java:282-289`, again

When a predecessor producer is decommissioned, the buffer drops the
event. If the caller ignores `decommissionedSink` (the default sink
just logs at WARNING — `ReorderBuffer.java:581-595`), the event is
silently dropped. From the consumer's perspective, the dependent
event was never delivered — which is correct under I6 — but no
out-of-band record exists either. T14 §23.1 says "Reorder buffer
FAIL_FAST all pending dependencies", which the implementation does
emit via `decommissionedSink`, but the **default sink is silent log**
which is functionally a silent drop in production deployments where
log-only WARNINGs aren't routed. *Severity: high.* Fix: change the
default `decommissionedSink` to throw (matching the FAIL_FAST default
for `failureSink`), or require the sink to be configured at builder
time.

## 2.3 (Medium) **I6** — `CompoundEvent` participates in causal ordering as a single unit

**Location:** `CompoundWriteBuilder.java:104-118`,
`CompoundEvent.java:71-79`

The compound is one chain entry; its hash is the
intended-after-target. T22 §22.3 supports `compound_hash#N` references
via `SubEventReference.toEventHash()`, which produces a synthetic
32-byte hash that fits the regular `intendedAfter` list. Verified by
`CompoundEventAcceptanceTest.subEventReferenceInIntendedAfter`.
However, the consumer-side **`ReorderBuffer` does not understand the
synthetic sub-event hash** — it tracks `EventHash` opacity and the
`delivered` cache is keyed by the compound's chain hash, not by the
synthetic sub-event hashes. A consumer that calls
`onDependencyDelivered(compound.hash())` does NOT unblock waiters keyed
on `SubEventReference.toEventHash(...)`. *Severity: medium.* The
buffer would need to compute and broadcast the synthetic sub-event
hashes when a compound is delivered, or callers must do so manually.
Document the expectation.

---

# Dimension 3 — Failure scenarios

## 3.1 (Low) `CausalContext.currentCausalHashes()` when no scope is bound

**Location:** `CausalContext.java:64-66`

Returns `List.of()` (immutable empty). ✅ Graceful.
*Severity: low (no-finding-shape, documenting safe behaviour).*

## 3.2 (Medium) `CausalContext` nested scope with conflicting predecessor lists

**Location:** `CausalContext.java:122-141`

`mergeWithCurrent` accumulates outer + inner with dedup via
`List.contains`. The merge is order-preserving (outer first, then
inner-novel hashes). Dedup is by `EventHash.equals`. There is **no
notion of "conflict"** — two scopes that bind hashes pointing to
genuinely independent chains accumulate both. This is correct for
aggregation semantics (T11 join), but a developer might assume "inner
overrides outer" and be surprised when accumulation fires. *Severity:
medium.* Document explicitly that all scopes are accumulating, never
overriding, and that there is no way to "shadow" an outer hash from an
inner scope.

## 3.3 (Low) Virtual thread that doesn't inherit `ScopedValue`

**Location:** `CausalContextTest.java:181-255` (sub-test A vs B)

`Thread.ofVirtual().start()` does NOT inherit. Sub-test A binds inside
the virtual thread (works); sub-test B uses
`StructuredTaskScope.fork()` which does inherit. Both paths verified
in tests. ✅. *Severity: low (informational).*

## 3.4 (High) `ReorderBuffer.consume()` race with concurrent `notifySuspended` / `notifyDecommissioned`

**Location:** `ReorderBuffer.java:282-310`

The hot consume path:
1. (line 282-289) Check decommissioned status — if so, fire sink, return Buffered (see 1.2).
2. (line 292) `cache.put(key, entry)`.
3. (line 300) `entryMeta.put(key, lifecycleMeta)`.
4. (line 305-310) Re-check suspended status; pause if needed.

`notifyDecommissioned` (line 452-491) takes `lifecycleLock`, then
iterates `entryMeta.entrySet()` and `cache.asMap().keySet()`. If
`notifyDecommissioned` runs between step 2 and step 3:
- It iterates `entryMeta`, sees no entry for this key → skips.
- It iterates `cache.asMap()` → sees the entry, but `entryMeta.get(key)`
  returns null (line 462) → skips.
- After `notifyDecommissioned` releases the lock, consume sets
  `entryMeta.put` and the entry is now stranded — in the cache, with a
  decommissioned-producer dependency, but never reported via
  `decommissionedSink`. Will time out later via TTL.

*Severity: high.* The entry isn't lost — it'll TTL-expire eventually
— but the consumer is told via the wrong channel (TTL vs decommission)
and waits an entire TTL longer than necessary. Fix: take
`lifecycleLock` for the entire consume() body, or reorder
cache.put/entryMeta.put + recheck after both.

## 3.5 (Medium) `ReorderBuffer.notifyResumed` before `notifySuspended` (out-of-order lifecycle)

**Location:** `ReorderBuffer.java:420-445`

If `notifyResumed` fires for a producer that was never suspended,
`prior != ProducerStatus.SUSPENDED` (line 424) returns early. ✅
Idempotent / no-op. However, the side effect of putting `LIVE` into
`producerStatus` (line 423) overwrites the implicit-default `LIVE`
state with an explicit one — same value but now the map carries the
producerId. Memory-leak-shaped: every distinct producerId that ever
gets a `notifyResumed` adds a map entry. Bounded by the number of
distinct producers, which is small in practice. *Severity: medium.*

## 3.6 (Low) `ReorderBuffer.notifyDecommissioned` for a producer with no buffered events

**Location:** `ReorderBuffer.java:452-491`

Walks both `cache.asMap().keySet()` and `paused.keySet()`, both empty
in this case. Sets `producerStatus` and exits cleanly. ✅
*Severity: low.*

## 3.7 (High) `AggregationProducerProcessor.recover()` re-invokes the handler for ALL complete partials, but does not parallelise or fail-isolate

**Location:** `AggregationProducerProcessor.java:143-164`

```java
for (PartialState state : partialStore.all()) {
    if (!state.isComplete(inputs.size())) continue;
    synchronized (lockFor(state.correlationKey())) {
        emitOutput(state);  // throws IOException
    }
}
```

If the handler or the producer write throws on partial #1, partial #2
through N are never re-emitted. Worse, the throw propagates from
`recover()` and the caller has no idea which partials succeeded vs
failed. *Severity: high.* Fix: try/catch per partial, accumulate
failures, surface them as a structured `RecoveryReport` instead of
propagating the first exception.

## 3.8 (Medium) `AggregationProducerProcessor` — same correlation key receives same input twice (dedup via input event hash)

**Location:** `AggregationProducerProcessor.java:117-133`

```java
PartialState existing = partialStore.get(key).orElseGet(...);
Map<String, OndeEvent> merged = new LinkedHashMap<>(existing.received());
merged.put(inputLogName, event);   // overwrites prior input from same log
```

Re-receiving the same input event for the same correlation key
overwrites the stored event with itself. No harm, but if a different
event arrives on the same input log for the same correlation key, the
SECOND wins silently. T12's exactly-once promise is per-input-set, not
per-correlation-key — so two different fraud-check events for the
same order would silently overwrite. *Severity: medium.* Document or
reject duplicates explicitly with a configurable policy.

## 3.9 (Medium) `AggregationProducerProcessor` — output write fails after handler invocation

**Location:** `AggregationProducerProcessor.java:184-202`

If `producer.write().send()` throws `IOException`, the partial state
is NOT removed (line 201 unreached). On the next `onInputEvent` for
the same key (or `recover()`), the handler is re-invoked and the write
is re-attempted — dedup absorbs if the prior attempt actually
committed. This is correct under the dedup contract, but the handler
runs twice, which costs CPU and may have logged side-effects. *Severity:
medium.* Document handler-may-run-multiple-times in the
`AggregationHandler` javadoc (it is documented at lines 13-17, ✅), but
add explicit cross-reference in the processor.

## 3.10 (Medium) `LifecycleApiImpl` — suspend when already suspended

**Location:** `LifecycleApiImpl.java:48-61`

No idempotency check. Two consecutive `suspend()` calls write two
`ProducerSuspended` events to the lifecycle chain. Per T14 §23.1, the
status response is "pause polling" — extra suspended events are
benign on the consumer side (the `ReorderBuffer.notifySuspended` is
itself idempotent at line 403-404). But the chain accumulates noise
and the audit story is unclear: was it intentional re-suspension or
operator error? *Severity: medium.* Either reject duplicate
transitions at the API layer or document that the chain is the source
of truth and duplicates are benign.

## 3.11 (Low) `CompoundWriteBuilder.send()` called twice on same builder

**Location:** `CompoundWriteBuilder.java:100-134`

No guard. Second `.send()` re-encodes the same `subs` list and writes
a SECOND chain entry (no idempotency token by default). With token
set, second hits dedup and returns the first compound. *Severity:
low.* The builder javadoc (line 51-52) says "construct one per write"
which mitigates, but a defensive check is cheap.

## 3.12 (Low) `CompoundWriteBuilder.sub()` after `send()`

**Location:** `CompoundWriteBuilder.java:67-70`

Adds to `subs` list without protest. If a subsequent `.send()` is then
called (see 3.11), the new sub-event lands in the SECOND chain entry,
not the first. Surprising. *Severity: low.* Add a `sent` boolean
guard or document.

## 3.13 (Low) Concurrent `sub()` and `send()` on the same builder

**Location:** `CompoundWriteBuilder.java:54-148`

Builder is documented non-thread-safe (line 51-52). Concurrent use
would race on `subs` (an `ArrayList`, not synchronised). No locking.
Acceptable per documented contract. *Severity: low (acceptable).*

---

# Dimension 4 — Error handling

## 4.1 (Medium) Default `decommissionedSink` is silent log only

**Location:** `ReorderBuffer.java:581-595`

Same root cause as Finding 2.2. The default *swallows* the
decommission-drop into a `WARNING` log line. If the deployment doesn't
route WARNING to alerting, dropped events disappear with no
out-of-band record. *Severity: medium.*

## 4.2 (Medium) `LifecycleApiImpl.write()` translates non-`Written` results to `IOException`, losing detail

**Location:** `LifecycleApiImpl.java:119-126`

```java
if (result instanceof WriteResult.Written written) {
    return written.event();
}
throw new IOException(
        "lifecycle write returned unexpected result: " + result.getClass().getSimpleName());
```

No idempotency token is passed to `writeEvent` (line 120 passes
`null`), so `Deduplicated` shouldn't surface — but if a future change
adds a token, the `IOException` here would hide the prior event's
hash. *Severity: medium.* Either explicitly handle `Deduplicated` (and
return its `eventHash` as a normal lookup like
`EventProducer.WriteRequestBuilder.send()` does), or assert that no
token is in play.

## 4.3 (Low) `CompoundEventCodec.tryDecode` of malformed payload

**Location:** `CompoundEvent.java:45-49`,
`io.onde.core.compound.CompoundEventCodec.tryDecode` (external)

`tryDecode` returns `Optional.empty()` for malformed payloads. SDK
treats that as "not a compound" — graceful, but indistinguishable from
"wrong magic". A genuinely corrupted compound (matching magic, broken
proto) silently degrades to "not a compound" rather than surfacing the
corruption. *Severity: low.* Out of SDK scope (lives in onde-core);
note for the spec's chain-verifier story.

## 4.4 (Low) `CausalContext` binding failures

**Location:** `CausalContext.java:83-94, 104-115`

`ScopedValue.where(...).run/call(action)` binds, runs, unbinds — no
recoverable failure mode for the binding itself. If the action throws,
the exception propagates with the scope already unbound. ✅
*Severity: low.*

## 4.5 (Informational) `AggregationProducerProcessor.onInputEvent` uses
`Objects.requireNonNull(key, ...)` to wrap the extractor result

**Location:** `AggregationProducerProcessor.java:113-115`

Catches the most common bug-shape (extractor returns null) and surfaces
the offending event hash in the message. ✅. The extractor can still
throw any unchecked exception, which propagates with no context — a
try/catch wrapping the call would let us add the event hash to the
re-thrown message. *Severity: informational.*

## 4.6 (Low) `PartialAggregationStore` wraps `RocksDBException` in
`UncheckedIOException(IOException(...))`

**Location:** `PartialAggregationStore.java:111-119, 128-137, 149-158`

Three nearly-identical try/catch blocks. The inner `IOException`
preserves the original exception as cause, so context is not lost.
Slightly over-wrapped (`Unchecked → checked → cause`), but no error
is silently swallowed. *Severity: low.*

---

# Dimension 5 — Resource leaks

## 5.1 (High) `ReorderBuffer.paused` map is unbounded

**Location:** `ReorderBuffer.java:223`

```java
private final ConcurrentMap<EventHash, Entry> paused = new ConcurrentHashMap<>();
```

Entries enter via `pauseEntry` (line 514-519) and leave via
`resumeEntry` (line 527-532) or `notifyDecommissioned` (line 474-486).
A producer that suspends and never resumes / never decommissions leaks
parked entries forever. Each entry holds a full `OndeEvent` reference
including its payload. With a ~10MB payload size cap (per
`OndeEvent.MAX_PAYLOAD_BYTES`), a few thousand parked entries can OOM
a typical SDK consumer. *Severity: high (in SDK context, since it's a
user-JVM OOM).* Fix: cap `paused` size with an LRU eviction policy
that surfaces the displaced entry via `decommissionedSink` (or a new
"paused-overflow" sink), or hard-fail with a buffer-overflow
exception.

## 5.2 (Medium) `ReorderBuffer.entryMeta` cleanup not symmetric with cache lifetime under cache-overflow

**Location:** `ReorderBuffer.java:172-173, 547`

`entryMeta` is removed when:
- `onRemoval` fires for `EXPIRED` cause (line 547) ✅
- `onDependencyDelivered` fulfils an entry (line 357) ✅
- `notifyDecommissioned` drains an entry (line 467, 480) ✅

It is NOT removed for `pauseEntry` (intentional, line 540-543) — the
resume needs the metadata. If a paused entry is later evicted from
`paused` *manually* (no path today), `entryMeta` would leak. The cache
itself has no `maximumSize` so cache-overflow eviction can't fire.
Today this is benign; a future addition of a cache size limit would
need to also clean `entryMeta` on the SIZE eviction cause. *Severity:
medium (latent).*

## 5.3 (Low) `EventProducer.lifecycle()` allocates a new `LifecycleApiImpl` on every call

**Location:** `EventProducer.java:105-112`

Each call constructs a fresh impl. Not a leak (GC eligible), but a
small alloc-per-call cost. Marginal. *Severity: low.*

## 5.4 (Low) `SubEvent` defensive copies on every `payload()` read

**Location:** `SubEvent.java:32-35`

Every read clones the payload byte array. For a large payload accessed
many times, this is a real CPU + GC cost. Not a leak per se, but
noteworthy if SDK callers iterate sub-events repeatedly. *Severity:
low.* Document or expose a zero-copy `payloadView()` returning a
`ByteBuffer.asReadOnlyBuffer()`.

## 5.5 (Informational) `PartialAggregationStore` handles RocksDB resources correctly

**Location:** `PartialAggregationStore.java:174-186`

Closes column-family handles before DB before options ✅. Iterators
use try-with-resources (line 165). `closed` flag prevents double-close.
*Severity: informational.*

---

# Dimension 6 — Concurrency

## 6.1 (High) `ReorderBuffer.consume()` ↔ `notifyDecommissioned` race

**Location:** Same as Finding 3.4. Re-listed under concurrency for
completeness. *Severity: high.*

## 6.2 (High) `ReorderBuffer.consume()` may pause an entry whose producer just resumed

**Location:** `ReorderBuffer.java:300-310`

```java
entryMeta.put(key, new EntryLifecycleMeta(producers));   // line 300

for (String producerId : producers) {
    if (producerStatus.get(producerId) == ProducerStatus.SUSPENDED) {
        pauseEntry(key);
        break;
    }
}
```

Step 1: status is SUSPENDED at check time → consume calls
`pauseEntry`, moves entry from cache to `paused`. Step 2: concurrent
`notifyResumed` runs, takes `lifecycleLock`, iterates `entryMeta`
(sees the entry), checks `dependencyProducerIds` (matches), checks
"is another suspended" (no), calls `resumeEntry(key)` →
`paused.remove` returns `null` because `pauseEntry` had not yet
executed (step 1 was *just before* the check).

In short: between consume's status-check and consume's `pauseEntry`,
`notifyResumed` may complete a no-op resume, leaving the entry stranded
in `paused` after consume's `pauseEntry` finally fires. Result: entry
in `paused`, producer LIVE, no further resume in flight. The entry
will only be released by the next `notifySuspended → notifyResumed`
pair on the same producer. *Severity: high.*

Fix: take `lifecycleLock` around the post-put suspension check, or
use a CAS-style `producerStatus.computeIfPresent` to atomically read
and act.

## 6.3 (Medium) `AggregationProducerProcessor.recover()` ↔ concurrent `onInputEvent()`

**Location:** `AggregationProducerProcessor.java:143-164`

`recover()` takes per-key lock for each complete partial it finds, so
concurrent `onInputEvent` for the SAME key serialises correctly. But:
recover walks `partialStore.all()` *first*, then locks per key. Between
the walk and the per-key lock, a concurrent `onInputEvent` could
update or remove the partial. The lock-and-re-read inside `emitOutput`
is **missing** — `emitOutput` consumes the snapshot from the walk, not
a fresh read. *Severity: medium.* Fix: re-read inside the lock and
skip if the snapshot is now stale.

## 6.4 (Medium) `AggregationProducerProcessor` — striped lock collisions

**Location:** `AggregationProducerProcessor.java:69-74, 205-207`

`Math.floorMod(key.hashCode(), stripes.length)` with
`stripes.length = availableProcessors() * 4`. For a 16-core machine =
64 stripes. Birthday-paradox collisions appear at √64 ≈ 8 keys, so
contention with as few as ten unrelated correlation keys is plausible.
For the SDK-scale workloads documented in the spec, this is fine.
*Severity: medium (informational for high-concurrency users).*

## 6.5 (Low) `CompoundWriteBuilder` thread-safety

**Location:** `CompoundWriteBuilder.java:51-52` (javadoc)

Documented as not thread-safe ✅. Concurrent use would race on the
`ArrayList<SubEventInput>`. Acceptable. *Severity: low.*

---

# Dimension 7 — Proto compatibility

## 7.1 (Medium) `LifecycleApiImpl` uses generated builder names — robust to field-number changes

**Location:** `LifecycleApiImpl.java:51-103`

All proto interactions use `setProducerId(...)`, `setReason(...)`,
`setLastEventHash(...)` (generated names), not field-number constants.
Adding a new field to `ProducerSuspended` would not break the SDK.
However, the impl uses
`LifecycleEvent.parseFrom(events.get(0).payload())` in
`LifecycleAcceptanceTest` (line 263-265) — this is a strict parser that
will throw `InvalidProtocolBufferException` if the payload is later
extended with required fields. proto3 has no required fields, so
adding optional fields is safe. *Severity: medium (latent).*

## 7.2 (Low) `CompoundEvent.from(OndeEvent)` reads `getMerkleRoot()`,
`getSubEvents(i)`, `getSubEventsCount()` — generated names

**Location:** `CompoundEvent.java:50-60`

Stable across proto field-number changes. ✅. *Severity: low
(informational).*

## 7.3 (Informational) `PartialAggregationStore` value codec is hand-rolled, not proto

**Location:** `PartialAggregationStore.java:52-53, 188-235`

Uses a `VALUE_FORMAT_VERSION = 1` byte + DataOutputStream layout, not
protobuf. Forward-compat is via the version byte: a new SDK version
bumping to `VALUE_FORMAT_VERSION = 2` would refuse to load v1
on-disk records (line 197-203 throws). For partial-state records
written by an older SDK and read by a newer SDK, this means a forced
re-aggregation. Acceptable for in-flight join state (it's transient by
construction), but document the upgrade path. *Severity: informational.*

---

# Dimension 8 — Configuration validation

## 8.1 (High) `ReorderBuffer.Builder.ttl(Duration)` does not validate that TTL > 0

**Location:** `ReorderBuffer.java:625-628`

```java
public Builder ttl(Duration ttl) {
    this.ttl = Objects.requireNonNull(ttl, "ttl");
    return this;
}
```

`Duration.ZERO`, negative durations, and absurd values
(`Duration.ofNanos(1)`) all pass through. A zero TTL causes immediate
eviction on any insert; a tiny TTL behaves the same. Caffeine itself
may throw on negative durations (varies by version), but the message
will reference Caffeine internals, not the SDK. *Severity: high.* Fix:
reject `ttl.isNegative() || ttl.isZero()` with a clear SDK-flavoured
message.

## 8.2 (Medium) `LifecycleApiImpl` direct construction allows a mismatched lifecycle/data context pair

**Location:** `LifecycleApiImpl.java:37-46`

`EventProducer.wrap(data, lifecycle)` validates the producerId
relationship (`EventProducer.java:82-93`). The
`LifecycleApiImpl(lifecycleContext, dataContext)` and
`LifecycleApiImpl(lifecycleContext, dataContext, clock)`
constructors are public and do **not** repeat that validation.
A caller bypassing `EventProducer.wrap` could wire a lifecycle context
to the wrong data context, causing lifecycle events to land on a chain
not signed for that producer. *Severity: medium.* Fix: replicate the
validation in the LifecycleApiImpl constructor, or make the
constructors package-private.

## 8.3 (Medium) `CompoundWriteBuilder` enforces no max sub-event count or max compound size

**Location:** `CompoundWriteBuilder.java:67-70, 100-118`

The empty-compound rejection is in place
(`CompoundWriteBuilder.java:101-104`). No max — a 10K-sub-event
compound encodes into one massive payload bounded only by
`OndeEvent.MAX_PAYLOAD_BYTES = 10MB` at the codec layer. The codec
will throw a low-level `IllegalArgumentException` from the
`OndeEvent` constructor (at the producer write path). The error
message will reference payload bytes, not "you have too many
sub-events", which is harder to action. *Severity: medium.* Fix: add a
configurable `maxSubEvents()` builder option (default e.g. 1024) and
reject in `sub()` itself.

## 8.4 (Medium) `AggregationProducerProcessor` does not validate that the partial-state RocksDB path is writable

**Location:** `PartialAggregationStore.java:72-95`,
`AggregationProducerProcessor.Builder.build`

`PartialAggregationStore` constructor calls `Files.createDirectories`
which only fails if the path can't be created. A read-only path that
already exists passes the constructor and fails later at
`db.put(...)`. *Severity: medium.* Fix: probe-write a sentinel byte at
construction time, or document the failure mode.

## 8.5 (Low) `ReorderBuffer.Builder.deliveredCacheSize` is bounded but the TTL is not

**Location:** `ReorderBuffer.java:637-643`

`deliveredCacheSize > 0` is validated ✅. The TTL is not (Finding
8.1). The asymmetry suggests the validation was added selectively —
worth applying the same pattern to TTL. *Severity: low (consistency).*

## 8.6 (Low) `CompoundWriteBuilder` does not validate sub-event payload size at builder time

**Location:** `CompoundWriteBuilder.java:67-70`

Sub-event payload is accepted without a size check. The
`OndeEvent.MAX_PAYLOAD_BYTES` cap is enforced at write time. As with
8.3, the failure surfaces with low-level diagnostics. *Severity: low.*

---

## Methodology notes

- All findings cite specific file:line locations in the working tree.
- Severity uses the SDK convention from the audit prompt: SDK-context
  resource leaks are weighted lower than equivalent server-side leaks
  because user JVMs restart more frequently. Conversely, **silent
  data-loss-by-omission paths** (default sinks that drop events) are
  rated *high* because user code typically cannot retrofit a safer
  default once shipped.
- The audit did **not** modify code or apply fixes.
- Where a finding represents the same root cause from multiple angles
  (e.g. 1.2 + 3.4 + 6.1 — the consume / lifecycle race), each angle is
  listed separately for traceability but the count of distinct *root
  causes* is lower than the total finding count.
- The package-naming inconsistencies between the audit prompt and the
  source tree (CausalContext under `causal` not `consumer`,
  LifecycleAcceptanceTest under `consumer/` not `lifecycle/`) are
  noted at the top but not raised as audit findings — they are
  organisational nits, not behavioural issues.

**End of report.**

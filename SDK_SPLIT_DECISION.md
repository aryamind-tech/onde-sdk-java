# SDK_SPLIT_DECISION

Authoritative record of the **onde-sdk-java → onde-sdk-java-core / onde-sdk-java-pro** split.
Produced for prompt **07.06**. The locked strategy is described in the prompt itself; this
document captures the per-symbol decisions and the rationale used to apply that strategy to the
existing source tree.

> Cross-reference: SPEC_DECISIONS.md (root of the workspace) currently does **not** carry a
> dedicated SDK split decision. Until a future remediation lifts this record into a numbered
> SPEC_DECISIONS entry, **this file is the authoritative split record**.

## Categorization rule (from the prompt)

> "Does this reduce operational pain in production?" → **pro**
>
> "Is this required to produce a valid Onde event?" → **core**
>
> When in doubt, default to **pro**. The public surface should be small and stable; the pro
> surface can grow over time without breaking public API contracts.

## Apache 2.0 core (`io.onde:onde-sdk-java-core`, public, ships at MVP)

| Symbol                                               | Verdict | Rationale                                                                                                                                                       |
|------------------------------------------------------|---------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `io.onde.sdk.annotations.OndeProducer`               | core    | Marker annotation. Pure declarative surface, zero runtime. Lets user code compile against a stable symbol while the framework that interprets it ships in pro.  |
| `io.onde.sdk.annotations.OndeConsumer`               | core    | Same — marker only.                                                                                                                                             |
| `io.onde.sdk.annotations.OndeAggregationProducer`    | core    | Same — declarative T11 surface; runtime processor is pro.                                                                                                       |
| `io.onde.sdk.compound.CompoundEvent` (read-side)     | core    | T22 compound events are part of the OndeEvent protocol — receiving code MUST decode them to interpret a payload that carries the compound magic prefix.        |
| `io.onde.sdk.compound.SubEvent`                      | core    | Plain immutable record describing one sub-event. Required to read T22 compounds.                                                                                |
| `io.onde.sdk.EventSigner`                            | core    | **Moved to core in 07.06.2 (2026-05-08)** — see "Decision log" below. Reference ECDSA-P256 signer over the canonical preimage; required for any third-party producer. |

### Primitives the prompt's "Core" taxonomy lists but the SDK does not own

The prompt names the following Core deliverables: *event builder · signer · serializer ·
self-verifier · hash chain helpers · HLC helpers*. These primitives already exist in the
sibling Apache 2.0 module **`io.onde:onde-protocol`** (transitive dependency of core) and in
**`io.onde:onde-verify`**. Maven Central consumers of `onde-sdk-java-core` get them for free:

| Prompt taxonomy   | Where it lives today                                                                          |
|-------------------|-----------------------------------------------------------------------------------------------|
| Event record      | `io.onde.protocol.event.OndeEvent`                                                            |
| Serializer        | `io.onde.protocol.codec.OndeEventCodec` (canonical preimage encoding — **not CBOR**, see note below) |
| Hash chain helper | `io.onde.protocol.chain.HashComputer` (`preimage(...)`, `hash(...)`)                          |
| HLC helper        | `io.onde.protocol.time.HybridLogicalClock`                                                    |
| Key fingerprint   | `io.onde.protocol.crypto.KeyFingerprint`                                                      |
| Compound codec    | `io.onde.protocol.compound.CompoundEventCodec`                                                |
| Self-verifier     | `io.onde.verify.chain.ChainVerifier` (Apache 2.0 sibling module)                              |
| **Signer**        | **`io.onde.sdk.EventSigner`** (this module, since 07.06.2 / 2026-05-08)                       |

**Spec/code mismatch — canonical encoding**: the prompt's Core taxonomy names "canonical CBOR
bytes per protocol spec." The actual canonical preimage on the chain today is the length-prefixed
binary form produced by `HashComputer.preimage(...)` — not CBOR. This is the de facto wire format
that every existing chain entry uses; switching to CBOR would be a protocol break, not an SDK
split. Recorded here so the next prompt that revisits "canonical bytes" wording does not assume
CBOR is already in place.

**Signer gap closed (07.06.2, 2026-05-08)**: `EventSigner` was originally categorized as
proprietary and lived at `io.onde.store.crypto.EventSigner` under BUSL `onde-store/store-server`.
The 07.06.2 prompt revisited that decision and moved it to **`io.onde.sdk.EventSigner`** in this
Apache 2.0 module. See the decision log entry below for rationale; the smoke test in
`src/test/java/io/onde/sdk/EventSignerSmokeTest.java` proves end-to-end producibility on the
open layer (generate keypair → build OndeEvent → sign preimage → serialise → verify) using only
`io.onde.sdk.*`, `io.onde.protocol.*`, and `java.security.*`.

## Proprietary pro (`io.onde:onde-sdk-java-pro`, private, deferred to post-MVP)

| Symbol                                                 | Verdict | Rationale                                                                                                                                                              |
|--------------------------------------------------------|---------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `io.onde.sdk.causal.CausalContext`                     | pro     | "Causal ordering enforcement (intended-after handling at producer side)" is on the prompt's explicit Pro list. ScopedValue-backed propagation across virtual threads.  |
| `io.onde.sdk.compound.CompoundWriteBuilder`            | pro     | Production write path — wraps `EventProducer` (Pro) and the BUSL `ProducerContext`. Decode side stays in core; encode side ships with the producer.                    |
| `io.onde.sdk.consumer.ReorderBuffer`                   | pro     | Consumer-side causal ordering enforcement: TTL-bound buffer, lifecycle-aware (suspend/resume/decommission), producer-status tracking. Pure production complexity.      |
| `io.onde.sdk.consumer.CausalTimeoutException`          | pro     | Companion to `ReorderBuffer`; only meaningful when the buffer is in use.                                                                                               |
| `io.onde.sdk.lifecycle.LifecycleApi`                   | pro     | Production lifecycle integration (suspend / resume / decommission / transfer). Not required to produce a single valid event; needed only for fleet-scale operations.   |
| `io.onde.sdk.lifecycle.LifecycleApiImpl`               | pro     | Same — implementation against BUSL `ProducerContext`.                                                                                                                  |
| `io.onde.sdk.producer.EventProducer`                   | pro     | Maps to "producer with batching and backpressure" on the prompt's Pro list. Wraps the BUSL `ProducerContext`, adds dedup-aware fluent write surface.                   |
| `io.onde.sdk.aggregation.AggregationHandler`           | pro     | User-implementable functional interface; only useful when paired with the pro `AggregationProducerProcessor` runtime.                                                  |
| `io.onde.sdk.aggregation.CorrelationKeyExtractor`      | pro     | Same.                                                                                                                                                                  |
| `io.onde.sdk.aggregation.PartialState`                 | pro     | Internal join-state record consumed by the pro processor + store.                                                                                                      |
| `io.onde.sdk.aggregation.PartialAggregationStore`      | pro     | RocksDB-backed durable per-window join state. Production complexity (column families, crash recovery walk).                                                            |
| `io.onde.sdk.aggregation.AggregationProducerProcessor` | pro     | The aggregation runtime — striped locks, exactly-once via deterministic idempotency tokens, recover loop. Prompt explicitly categorizes "aggregation runtime" as Pro.  |

### Out-of-scope (placeholder pro repo, not feature-complete at MVP)

The pro repository ships as a **scaffold** for these prompt-listed Pro features. None of them are
implemented today; each is filled in post-MVP when a paying customer drives the requirement:

- Retry policies with exponential backoff and idempotency tokens
- Schema registry client integration
- Migration helpers for schema evolution
- Observability hooks (Micrometer metrics, OpenTelemetry traces)
- Connection pool management for Onde Store gRPC clients
- Health check endpoints

## Deletions

| Symbol                                  | Reason                                                                                                                                                                                                   |
|-----------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `io.onde.sdk.event.OndeEvent` (interface) | Empty placeholder marker interface. The actual event record is `io.onde.protocol.event.OndeEvent` — keeping the empty SDK-side type confused users into thinking the SDK had its own competing surface. |
| `io.onde.sdk.event` package + `package-info.java` | Trivially follows from the deletion above.                                                                                                                                                          |

## Test re-categorization (27 tests across 5 files)

| Test file                              | Tests | Destination | Notes                                                                                                                                                                        |
|----------------------------------------|-------|-------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `AggregationProducerProcessorTest`     | 6     | pro         | Wires `AggregationProducerProcessor` against `EventProducer` and `PartialAggregationStore`. Pure pro path.                                                                   |
| `CausalContextTest`                    | 4     | pro         | Tests `CausalContext` propagation through `EventProducer.write().send()`. Pure pro path.                                                                                     |
| `CompoundEventAcceptanceTest`          | 4     | pro         | All four tests use `EventProducer.writeCompound()` (pro) to produce the compound under test, then exercise core decode helpers as part of the assertions. Stays whole in pro. |
| `LifecycleAcceptanceTest`              | 4     | pro         | Tests `LifecycleApiImpl` against BUSL `ProducerContext`. Pure pro path.                                                                                                      |
| `ReorderBufferTest`                    | 9     | pro         | Tests pro `ReorderBuffer` directly. Pure pro path.                                                                                                                           |
| **NEW** `CompoundEventCoreTest`        | 3     | core        | Newly-written core test exercising decode-only paths against `CompoundEventCodec` (`onde-protocol`) so the public artifact has end-to-end test coverage on its own surface.  |

**Splitting note**: `CompoundEventAcceptanceTest` covers both the core decode side (`CompoundEvent.from`,
`isCompound`, `verifyMerkleRoot`) and the pro encode/write side (`CompoundWriteBuilder`). All four
existing tests use `EventProducer` to construct the compound under test, so the existing tests
cannot run without pro; rather than splitting an existing test mid-arrange, I added a fresh
`CompoundEventCoreTest` that synthesizes a `CompoundPayload` via `onde-protocol`'s
`CompoundEventCodec.encode(...)` directly and asserts the core decode contract end-to-end. The
prompt's "split into two" language is honored in spirit: the core decode contract is independently
tested by a core-resident test.

Resulting per-repo test counts:

- **onde-sdk-java-core**: 3 tests (1 file: `CompoundEventCoreTest`)
- **onde-sdk-java-pro**: 27 tests (5 files: existing tests, repackaged into `io.onde.sdk.pro.*`)

## Out of scope (per the prompt)

- **onde-adapters** has three poms (`adapters-s3-sink`, `adapters-postgres-cdc`, parent) that
  declare a dependency on `<artifactId>onde-sdk-java</artifactId>`. After this split the artifact
  no longer exists under that name — adapter builds will break. Per the prompt's explicit
  Out-of-scope clause ("Updating downstream consumers of the SDK ... handled in next prompts as
  needed"), **fix-up of `onde-adapters` is deferred**. The `onde-adapters` module is post-v1
  parking per the project layout, so no v1 launch path is impacted.
- Building out the pro features (post-MVP, customer-driven).
- Publishing pro anywhere — proprietary, private distribution bundled with commercial license.

## How to use this document

When in future work you encounter a class in `io.onde.sdk.*` and need to know whether it is
public-Apache or proprietary-Pro, search this file first. If a new class is added that is not
listed here, update this file in the same commit so the split stays auditable.

## Decision log

### 2026-05-08 — `EventSigner` moved from proprietary to Apache 2.0 (prompt 07.06.2)

**Decision.** The ECDSA-P256 signing primitive `EventSigner` moved from
`io.onde.store.crypto.EventSigner` (BUSL, in `onde-store/store-server`) to
`io.onde.sdk.EventSigner` (Apache 2.0, in this module). The proprietary copy was deleted.

**Rationale.**

- Open SDK must be sufficient to produce verifiable Onde events. If signing is closed,
  third-party producers cannot be written without the proprietary stack — that contradicts the
  "no trust required" / "verify independently" pitch.
- `EventSigner` is mechanical application of a published algorithm (DER-ECDSA over the canonical
  preimage produced by `HashComputer.preimage(...)`); there is no commercial differentiation in
  the primitive itself.
- The Python cross-implementation verifier (deferred to prompt 09.06) needs a reference to
  cross-check signature generation against — not just signature verification. A closed reference
  forces every alternate-language implementation to reimplement signing from scratch with higher
  bug risk.
- The earlier "Signer gap" note in this document explicitly flagged this as deferred — the
  follow-up prompt 07.06.2 closed it.

**Implementation notes.**

- The moved class drops its dependency on `io.onde.store.crypto.KeyManager.BC_PROVIDER` (a
  String constant naming the BouncyCastle provider) and uses the **default JCA provider**
  (`Signature.getInstance("SHA256withECDSA")` — typically SunEC on a stock JDK). Output is still
  DER-encoded ECDSA signatures, byte-format-compatible with what BC produces. No proprietary
  helper had to move with `EventSigner`.
- The class exposes a static `algorithm()` accessor returning `"SHA256withECDSA"`, so verifiers
  pin the same algorithm name without duplicating the literal.
- Callers (4 files in `onde-store/store-server`) had their imports updated:
  `ProducerContext`, `NodeIdentity`, `SingleNodeProducerIntegrationTest`, `CryptoTest`.
  `NodeIdentity` and `CryptoTest` were same-package as the old class — they gained explicit
  `import io.onde.sdk.EventSigner;` lines.
- `onde-store/store-server` now declares a compile dep on `io.onde:onde-sdk-java-core`. This is
  one-way: BUSL → Apache. No reverse direction (the Apache core has zero dependency on
  `store-server`).

**What stays in pro.**

The proprietary `onde-sdk-java-pro` retains (or will gain, post-MVP) the *operational*
sophistication on top of this primitive:

- Batching producers with backpressure
- Retry-aware signing clients with exponential backoff and idempotency tokens
- Identity rotation across producer-key transfers
- Hardware key integration (PKCS#11, KMS, HSM)
- Schema-registry-aware signing wrappers

These all *compose with* `io.onde.sdk.EventSigner` rather than reimplementing the signing
algorithm. None exist in pro today (pro is still a placeholder per 07.06); the categorization
is documented here so the right boundary is preserved when those features land.

**Acceptance test.**

`src/test/java/io/onde/sdk/EventSignerSmokeTest.java#thirdPartyProducerEndToEnd` is the
self-sufficiency assertion. It generates a P-256 keypair, builds an `OndeEvent`, signs the
preimage, serialises via `OndeEventCodec`, and verifies the signature — using only
`io.onde.sdk.*`, `io.onde.protocol.*`, and `java.security.*`. If a future change leaks a
proprietary import into the smoke test's transitive closure, this contract breaks loudly.

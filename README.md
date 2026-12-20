> ⚠️ **DECOMMISSIONED 2026-05-15.** Onde was retired as a product line; its
> architectural ideas and byte-identity cross-implementation harness were
> carried forward into [CarveTrace](https://github.com/aryamind-tech/carvetrace).
> This repo is preserved read-only for git-archaeology. No new work.

# onde-sdk-java-core

The open-source core of the Onde Java SDK. The minimal public surface a Java application
needs to compile against [Onde](https://onde.io)'s developer contract.

Licensed under [Apache 2.0](LICENSE.txt) — the SDK is the integration surface every consumer of
Onde will pull in, so it must be usable without licensing friction. Production-grade extensions
live in a separate, proprietary `onde-sdk-java-pro` module bundled with commercial Onde licenses
(see *Production integration* below).

## Status

`0.1.0-SNAPSHOT` — v1 launch artifact. Apache 2.0 (open). Java SDK core.

The split into Apache `onde-sdk-java-core` + proprietary `onde-sdk-java-pro` was done in prompt
**07.06**; see [`SDK_SPLIT_DECISION.md`](SDK_SPLIT_DECISION.md) for the per-symbol categorization
and rationale.

## Coordinates

```xml
<dependency>
    <groupId>ma.aryamind.onde</groupId>
    <artifactId>onde-sdk-java-core</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

The artifact publishes to **Maven Central** as `ma.aryamind.onde:onde-sdk-java-core:0.1.0`
after the validation gate per
[`STRATEGY_DECISIONS.md`](https://github.com/aryamind-tech/onde/blob/main/STRATEGY_DECISIONS.md).
Until then, build locally with `mvn -DskipTests install` from this repo.

## What's in the core

This artifact ships the public, Apache 2.0 surface of the SDK:

```
io.onde.sdk
├── EventSigner           — ECDSA-P256 reference signer (07.06.2)
├── annotations           — @OndeProducer, @OndeConsumer, @OndeAggregationProducer (T33)
├── aggregation           — DeduplicationIndex interface (D44.4 cycle-break)
├── persistence           — ChainHeadStore, ConsumerCheckpointer, ChainHead (D47.3)
└── compound              — CompoundEvent, SubEvent (T22 read-side decode)
```

The `persistence` package houses the two interfaces the annotation runtime depends on
(D47.3, prompt 09.11). Two implementations of each ship at v0.1.0: Store-backed in
`onde-store`, Embedded RocksDB in `onde-sdk-java-pro`. Apps using the SDK without Onde Store
pick the embedded ones; apps with Onde Store pick the Store-backed ones.

Primitives for **creating, serialising, and verifying** events live in the sibling Apache 2.0
modules — Maven Central consumers of this artifact get them transitively:

| Capability        | Module                | Class                                                 |
|-------------------|-----------------------|-------------------------------------------------------|
| Event record      | `onde-protocol`       | `io.onde.protocol.event.OndeEvent`                    |
| Canonical bytes   | `onde-protocol`       | `io.onde.protocol.codec.OndeEventCodec`               |
| Hash chain        | `onde-protocol`       | `io.onde.protocol.chain.HashComputer`                 |
| HLC               | `onde-protocol`       | `io.onde.protocol.time.HybridLogicalClock`            |
| Key fingerprint   | `onde-protocol`       | `io.onde.protocol.crypto.KeyFingerprint`              |
| Compound codec    | `onde-protocol`       | `io.onde.protocol.compound.CompoundEventCodec`        |
| **Signer**        | **`onde-sdk-java-core`** | **`io.onde.sdk.EventSigner`**                       |
| Self-verifier     | `onde-verify`         | `io.onde.verify.chain.ChainVerifier`                  |

## Producing a signed Onde event

End-to-end example using only Apache 2.0 dependencies. The full integration test that exercises
this code path lives at
[`EventSignerSmokeTest`](src/test/java/io/onde/sdk/EventSignerSmokeTest.java).

```java
import io.onde.sdk.EventSigner;
import io.onde.protocol.chain.HashComputer;
import io.onde.protocol.codec.OndeEventCodec;
import io.onde.protocol.crypto.KeyFingerprint;
import io.onde.protocol.event.EventHash;
import io.onde.protocol.event.OndeEvent;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.List;

// 1. ECDSA P-256 keypair (any compliant JDK provider; SunEC ships in the standard JDK).
KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
gen.initialize(new ECGenParameterSpec("secp256r1"));
KeyPair keyPair = gen.generateKeyPair();

// 2. Producer's key fingerprint (SHA-256 of DER SubjectPublicKeyInfo).
byte[] fingerprint = KeyFingerprint.fingerprint(keyPair.getPublic());

// 3. Build event fields. Use EventHash.GENESIS as parent for a fresh chain.
EventHash parent = EventHash.GENESIS;
long hlc = ...;                                     // your HLC tick
byte[] schemaHash = ...;                            // 32-byte schema id
byte[] payload = ...;                               // your application bytes
List<EventHash> intendedAfter = List.of();          // causal predecessors, if any

// 4. Canonical preimage and event hash.
byte[] preimage = HashComputer.preimage(parent, hlc, schemaHash, fingerprint, payload, intendedAfter);
EventHash hash = HashComputer.computeHash(parent, hlc, schemaHash, fingerprint, payload, intendedAfter);

// 5. Sign the preimage. EventSigner is the Apache 2.0 reference primitive — third-party
//    implementations in other languages should produce DER-ECDSA bytes byte-compatible with this.
byte[] signature = new EventSigner(keyPair.getPrivate()).sign(preimage);

// 6. Build the immutable OndeEvent record.
OndeEvent event = new OndeEvent(
        hash, parent, hlc, schemaHash, fingerprint, payload, signature, intendedAfter);

// 7. Serialise to canonical bytes for transmission / storage.
byte[] wire = OndeEventCodec.encode(event);
```

Verification by anyone with the producer's public key:

```java
import java.security.Signature;

Signature verifier = Signature.getInstance(EventSigner.algorithm()); // "SHA256withECDSA"
verifier.initVerify(producerPublicKey);
verifier.update(preimage);                                            // recompute via HashComputer
boolean valid = verifier.verify(signature);
```

The `onde-verify` sibling module ships `io.onde.verify.chain.ChainVerifier` for batch chain
verification (signatures + parent links + schema constraints) — use it when verifying many
events; use the JDK `Signature` directly for one-off checks.

## Production integration

For production-grade integration — a fluent producer with idempotency-aware writes, causal
context propagation, consumer-side reorder buffering, lifecycle integration, aggregation
runtime, retry policies, schema-registry client, observability, connection pooling, and health
endpoints — see the **commercial Onde offering** at <https://onde.io>. These features ship in
the proprietary `onde-sdk-java-pro` module bundled with commercial licenses.

## Build

```
mvn clean verify
```

Requires JDK 21 and Maven 3.9+. Build is self-contained: the only Maven dependency is the
sibling Apache 2.0 `ma.aryamind.onde:onde-protocol`. No proprietary dependencies, no
preview-API flags, no native libraries.

**Test count:** 3 tests in 1 file (`CompoundEventCoreTest`) covering the read-side compound
decode contract. The remaining production-grade tests (27, across 5 files) ship with
`onde-sdk-java-pro`.

## Releases

Releases are signed and published to Maven Central via OSSRH (`s01.oss.sonatype.org`). The
`release` Maven profile attaches sources and javadoc, signs all artifacts with GPG, and stages
them for promotion.

```
mvn -Prelease -DskipTests deploy
```

Requires a configured `~/.m2/settings.xml` with the `ossrh` server credentials and a GPG key
trusted by Sonatype. The actual publishing is driven by prompt 07.01.

## Spec

The authoritative reference for the SDK contract is the Onde technical specification. Key
sections:

- **T11** — Aggregation Producer (declarative annotation in core; runtime in pro)
- **T22** — CompoundEvent atomic multi-output (decode in core; encode/write in pro)
- **T33** — Developer Experience (`@OndeProducer`, `@OndeConsumer`)

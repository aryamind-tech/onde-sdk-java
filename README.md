# onde-sdk-java

The Java client library for [Onde](https://onde.io). Use it from any
Java application that needs to produce or consume Onde events.

Licensed under [Apache 2.0](LICENSE.txt) — the SDK is the integration
surface every consumer of Onde will pull in, so it must be usable
without licensing friction. The commercial Onde server is BUSL-licensed
and lives in a separate repository; this repo is intentionally
permissive.

## Status

v1 launch. Apache 2.0 (open). Java SDK.

`0.1.0-SNAPSHOT`. Surface API only — the annotations, event types, and
package layout described in section T33 of the Onde technical
specification. Network protocol, runtime wiring, and gRPC transport
will land in subsequent releases.

## Build

```
mvn clean verify
```

Requires JDK 21 and Maven 3.9+.

## Coordinates

```xml
<dependency>
    <groupId>io.onde</groupId>
    <artifactId>onde-sdk-java</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

The SDK has no Spring or framework dependency. A separate Spring Boot
starter module will be published alongside it for users who want
auto-configuration; everything in this repository stays
framework-agnostic.

## Package layout

```
io.onde.sdk
├── annotations   — @OndeProducer, @OndeConsumer, @OndeAggregationProducer, @OndeContract
├── producer      — producer-side contract: serialisation, idempotency, delivery modes
├── consumer      — consumer-side contract: position checkpoints, ordering modes
├── causal        — intended_after / causal context propagation (T33)
└── event         — OndeEvent, CompoundEvent, SubEvent (T22)
```

## Usage (placeholder — these examples track section T33 of the spec)

Producing an event:

```java
@OndeProducer(log = "payments")
public OndeEvent paymentProcessed(Payment p) {
    return OndeEvent.of("payment.processed", p);
    // framework handles: shard routing, durability, schema_hash, causal context
}
```

Consuming an event:

```java
@OndeConsumer(from = "order-service/orders")
public void processOrder(OndeEvent e) {
    Order order = e.payload(Order.class);
    // framework handles: position checkpoint, schema resolution, causal buffering
}
```

Aggregation producer (T11):

```java
@OndeAggregationProducer(
    inputs = {"fraud-service/checks", "payment-service/starts"},
    output = "risk-scores")
public OndeEvent computeRisk(FraudCheck fraud, PaymentStart payment) {
    return OndeEvent.of("risk.computed", riskEngine.compute(fraud, payment));
}
```

Atomic multi-output (T22):

```java
@OndeProducer(log = "orders")
public CompoundEvent approveOrder(Order order) {
    return OndeEvent.compound()
        .add(OndeEvent.of("order.approved",    order))
        .add(OndeEvent.of("email.queued",      new EmailSpec(order)))
        .add(OndeEvent.of("inventory.reserved", new ReservationSpec(order)));
}
```

The above are illustrative; the runtime that interprets these
annotations is not yet wired in.

## Spec

The authoritative reference for the SDK contract is the Onde technical
specification. Key sections:

- **T11** — Aggregation Producer
- **T22** — CompoundEvent atomic multi-output
- **T33** — Developer Experience (`@OndeProducer`, `@OndeConsumer`)

## Releases

Releases are signed and published to Maven Central via OSSRH
(`s01.oss.sonatype.org`). The `release` Maven profile attaches sources
and javadoc, signs all artifacts with GPG, and stages them for
promotion.

```
mvn -Prelease -DskipTests deploy
```

Requires a configured `~/.m2/settings.xml` with the `ossrh` server
credentials and a GPG key trusted by Sonatype.

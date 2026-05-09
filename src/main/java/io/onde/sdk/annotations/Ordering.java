/*
 * Copyright (c) 2026 Aryamind SARL
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.onde.sdk.annotations;

/**
 * Ordering mode for {@link OndeConsumer}-annotated methods (D44.7, prompt 09.08). Maps to the three
 * guarantees Onde's protocol provides per D44.1:
 *
 * <ul>
 *   <li>{@link #CHAIN} — Default. Events delivered in chain order (HARD per-producer ordering via
 *       parent_hash chain). Consumer is responsible for any cross-log reordering. Bypasses the
 *       reorder buffer entirely.
 *   <li>{@link #CAUSAL} — Events buffered until every {@code intended_after} predecessor has been
 *       seen, then released in causal order. Driven by the SDK's {@code ReorderBuffer} (with
 *       30-second TTL by default per D44.2 / v3.0 §9.6). On TTL expiry, the configured eviction
 *       policy fires — default is anomaly + delivery (D44.2 anti-pattern: dropping is silent data
 *       loss).
 *   <li>{@link #AGGREGATION} — Multi-input join semantics. Shares the
 *       {@code @OndeAggregationProducer} machinery (D44.6) for read-side aggregation.
 * </ul>
 *
 * <p>The dispatch runtime that interprets these modes lives in {@code onde-sdk-java-pro}
 * (proprietary); the enum itself ships with the annotation in {@code onde-sdk-java-core} (Apache
 * 2.0) so any consumer can declare an ordering preference.
 */
public enum Ordering {
    /** Default — events delivered in chain order; no buffering. */
    CHAIN,

    /** Events buffered until causal predecessors arrive; released in causal order. */
    CAUSAL,

    /** Multi-input join; shares the aggregation runtime's machinery. */
    AGGREGATION
}

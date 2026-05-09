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
package io.onde.sdk.aggregation;

import io.onde.protocol.event.OndeEvent;

/**
 * Persistent index from {@code idempotencyToken} (32-byte SHA-256 of an aggregator's sorted input
 * hashes per D44.3) to the resulting output event's {@code event_hash}. Backs the exactly-once
 * delivery guarantee of {@code @OndeAggregationProducer} (D44.6): when two aggregator instances are
 * fed the same set of inputs (e.g. due to upstream replay or restart), only one produces a fresh
 * output; the second reads the existing token → hash mapping and skips the write.
 *
 * <h2>Two implementations ship in v0.1.0 (D44.4)</h2>
 *
 * <ul>
 *   <li>{@code StoreBackedDeduplicationIndex} (in {@code onde-store/store-server}) — backed by the
 *       existing RocksDB {@code cf_dedup} column family on a CasStore instance. Used when the
 *       producer is connected to Onde Store. Atomicity comes from RocksDB {@code
 *       OptimisticTransactionDB} primitives.
 *   <li>{@code EmbeddedDeduplicationIndex} (in {@code onde-sdk-java-pro}) — backed by a standalone
 *       embedded RocksDB instance the SDK manages itself. Used in SDK-only deployments where no
 *       Onde Store is available.
 * </ul>
 *
 * <p>Both implementations rebuild from chain replay if the local index is missing or corrupted. The
 * {@code aggregation.partial} events plus the output events contain full information to reconstruct
 * deterministically; see {@link #rebuildFromChain}.
 *
 * <h2>Threading</h2>
 *
 * <p>Implementations MUST be safe for concurrent access from multiple threads — multiple aggregator
 * instances on the same JVM may race on {@link #lookupOrInsert}. The contract is atomic
 * check-and-insert: at most one caller observes "I inserted"; every other caller racing on the same
 * token observes "the existing hash is X".
 *
 * <h2>Module placement</h2>
 *
 * <p>The interface lives in {@code onde-sdk-java-core} (Apache 2.0) so both proprietary
 * implementations — and {@code ProducerContext} in {@code onde-store} — can reference it without
 * creating a circular dependency between {@code onde-sdk-java-pro} and {@code onde-store}. D44.4
 * lists the interface under {@code onde-sdk-java-pro}; the move to {@code -core} is a cycle-break
 * implementation detail with no semantic change to the contract.
 */
public interface DeduplicationIndex {

    /**
     * Atomic check-and-insert. If {@code idempotencyToken} is already present, returns the existing
     * event hash. Otherwise inserts the {@code (token → outputHash)} mapping and returns the same
     * {@code outputHash} unchanged.
     *
     * <p>Callers compare the returned hash to the {@code outputHash} they computed. A mismatch
     * means another aggregator already produced a different output event for these same inputs —
     * the caller MUST skip its own write and emit the returned hash to downstream consumers. A
     * match (returned == outputHash byte-equal) means this caller is the writer.
     *
     * @param idempotencyToken 32-byte SHA-256 of sorted input hashes (D44.3); must be non-empty
     * @param outputHash 32-byte chain hash of the freshly-built output event
     * @return the canonical output hash for this token — either the just-inserted {@code
     *     outputHash}, or the previously-recorded hash if the token was already present
     */
    byte[] lookupOrInsert(byte[] idempotencyToken, byte[] outputHash);

    /**
     * Recovery from chain replay. Used at startup if the local index is missing or corrupted: the
     * caller streams every aggregation-output event from the producer's chain through this method,
     * and the implementation re-inserts the {@code (idempotencyToken → output_hash)} mappings.
     * Idempotent — re-inserting the same token with the same hash is a no-op.
     *
     * <p>The token is derived from each output event's {@code intended_after} list (lex-sorted,
     * concatenated, SHA-256 — D44.3). Implementations MAY skip events whose payload schema is not
     * an aggregation output; the contract is "feed in the aggregator's full output history and the
     * index is consistent afterwards".
     */
    void rebuildFromChain(Iterable<OndeEvent> aggregationOutputs);
}

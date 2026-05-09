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
package io.onde.sdk.persistence;

import java.util.Optional;

/**
 * Persistent per-producer chain-head store (D47.3, prompt 09.11). Backs the annotation runtime's
 * {@code @OndeProducer} invocation path: each call reads the current head, builds the new event
 * with that head as the {@code parent_hash}, then atomically swaps the head from the prior value to
 * the new event's hash.
 *
 * <h2>Two implementations ship in v0.1.0 (D47.3)</h2>
 *
 * <ul>
 *   <li>{@code StoreBackedChainHeadStore} (in {@code onde-store/store-server}) — adapts the
 *       existing {@code CasStore.getHead} / {@code compareAndSwap} on the {@code cf_heads} column
 *       family. Used when the producer is connected to Onde Store.
 *   <li>{@code EmbeddedChainHeadStore} (in {@code onde-sdk-java-pro}) — backed by a standalone
 *       embedded RocksDB instance the SDK manages itself. Used in SDK-only deployments where no
 *       Onde Store is available.
 * </ul>
 *
 * <h2>Threading</h2>
 *
 * <p>Implementations MUST be safe for concurrent access from multiple threads. The contract on
 * {@link #compareAndSwap} is atomic: at most one caller observes {@code true} for a given (prior
 * head, next head) tuple; concurrent racers see {@code false} and retry with the now-current head.
 *
 * <h2>Module placement</h2>
 *
 * <p>The interface lives in {@code onde-sdk-java-core} (Apache 2.0) so both proprietary
 * implementations can reference it without creating a circular dependency between {@code
 * onde-sdk-java-pro} and {@code onde-store}. Mirrors the 09.08 {@link
 * io.onde.sdk.aggregation.DeduplicationIndex} cycle-break (D44.4).
 */
public interface ChainHeadStore {

    /**
     * Read the current head for {@code producerId / shardId}. Returns {@link Optional#empty} if the
     * producer has never written.
     */
    Optional<ChainHead> getHead(String producerId, int shardId);

    /**
     * Atomically swap the head from {@code expected} to {@code next}. Returns {@code true} iff the
     * swap succeeded (i.e. the on-disk head was equal to {@code expected} at the moment of the
     * write).
     *
     * <p>Callers building a new event from the current head:
     *
     * <pre>{@code
     * ChainHead prev = store.getHead(p, s).orElse(ChainHead.GENESIS);
     * // ... build event with prev.hash() as parent_hash, sign, persist payload bytes ...
     * if (!store.compareAndSwap(p, s, prev, newHead)) {
     *     // concurrent writer beat us; restart from the new head
     * }
     * }</pre>
     *
     * @param producerId producer id (non-null, non-empty)
     * @param shardId 0-based shard within the producer
     * @param expected the head value the caller observed via {@link #getHead}; must match the
     *     on-disk head for the swap to succeed. Pass {@link ChainHead#GENESIS} for the first-write
     *     case.
     * @param next the new head value to install
     * @return {@code true} on success, {@code false} if the on-disk head differs from {@code
     *     expected}
     */
    boolean compareAndSwap(String producerId, int shardId, ChainHead expected, ChainHead next);
}

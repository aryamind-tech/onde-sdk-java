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
 * Persistent per-consumer position store (D47.3, prompt 09.11). Tracks where each consumer
 * (identified by {@code consumerId}) has reached on each producer chain it follows. After restart
 * the runtime resumes from the recorded checkpoint instead of replaying from genesis.
 *
 * <h2>Two implementations ship in v0.1.0 (D47.3)</h2>
 *
 * <ul>
 *   <li>{@code StoreBackedConsumerCheckpointer} (in {@code onde-store/store-server}) — backed by a
 *       new {@code cf_consumer_state} column family on a CasStore instance.
 *   <li>{@code EmbeddedConsumerCheckpointer} (in {@code onde-sdk-java-pro}) — RocksDB-backed,
 *       sharing the same embedded DB as {@code EmbeddedChainHeadStore}.
 * </ul>
 *
 * <h2>Threading</h2>
 *
 * <p>Implementations MUST be safe for concurrent access. {@link #recordCheckpoint} is the only
 * mutating method; it MUST be idempotent — recording the same {@code (consumerId, producerId,
 * position)} tuple twice is a no-op.
 *
 * <h2>Checkpoint cadence</h2>
 *
 * <p>The contract does not mandate a checkpoint cadence — implementations call {@link
 * #recordCheckpoint} as often as makes sense for their durability vs throughput trade-off. The
 * default annotation runtime (D47.2) checkpoints after each successful consumer-method invocation.
 */
public interface ConsumerCheckpointer {

    /**
     * Read the last-recorded checkpoint for {@code consumerId} on {@code producerId}. Returns
     * {@link Optional#empty} if this consumer has never been checkpointed against this producer
     * (i.e. fresh start — replay from genesis or from a configured tail policy).
     */
    Optional<ChainHead> getCheckpoint(String consumerId, String producerId);

    /**
     * Record that {@code consumerId} has successfully processed every event up to and including
     * {@code position} on {@code producerId}. Idempotent — re-recording the same tuple is a no-op.
     *
     * @param consumerId logical consumer id (non-null, non-empty)
     * @param producerId producer chain id (non-null, non-empty)
     * @param position the chain head reached
     */
    void recordCheckpoint(String consumerId, String producerId, ChainHead position);
}

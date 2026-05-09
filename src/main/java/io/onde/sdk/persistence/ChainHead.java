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

import io.onde.protocol.event.EventHash;
import java.util.Objects;

/**
 * Position on a producer chain (D47.3, prompt 09.11). Carries the chain hash plus the producer-seq
 * and HLC at that hash so consumers and runtimes can reason about position without re-reading the
 * underlying event.
 *
 * <p>Used by both {@link ChainHeadStore} (producer-side write head) and {@link
 * ConsumerCheckpointer} (consumer-side read position).
 *
 * @param hash 32-byte SHA-256 chain hash; never null
 * @param producerSeq 0-based monotonic per-producer sequence; non-negative
 * @param hlc HLC at the event referenced by {@code hash}
 */
public record ChainHead(EventHash hash, long producerSeq, long hlc) {

    /** Sentinel head before any event has been written — hash is {@link EventHash#GENESIS}. */
    public static final ChainHead GENESIS = new ChainHead(EventHash.GENESIS, 0L, 0L);

    public ChainHead {
        Objects.requireNonNull(hash, "hash");
        if (producerSeq < 0) {
            throw new IllegalArgumentException("producerSeq must be non-negative: " + producerSeq);
        }
    }
}

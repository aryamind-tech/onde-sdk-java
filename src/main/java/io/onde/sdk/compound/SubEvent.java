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
package io.onde.sdk.compound;

import io.onde.protocol.event.EventHash;
import java.util.Objects;

/**
 * One unit of work inside a {@link CompoundEvent} (T22, prompt 03.05). Each sub-event has a stable
 * type tag (the application's own naming convention — e.g. {@code "order.approved"}), an opaque
 * payload, and a sub-hash that the encoder set deterministically from {@code SHA-256(eventType_utf8
 * || 0x00 || payload)}.
 *
 * <p>The {@code subIndex} is the position the sub-event held inside the compound at write time.
 * Together with the compound's own {@link io.onde.protocol.event.EventHash} it forms a sub-event
 * reference: {@code <compoundHash>#<subIndex>} (see {@link
 * io.onde.protocol.compound.SubEventReference}).
 */
public record SubEvent(int subIndex, String eventType, byte[] payload, EventHash subHash) {

    public SubEvent {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(subHash, "subHash");
        if (subIndex < 0) {
            throw new IllegalArgumentException("subIndex must be non-negative: " + subIndex);
        }
        // Defensive copy so the caller cannot mutate a sub-event after the framework has
        // dispatched it to the consumer.
        payload = payload.clone();
    }

    /** Defensive copy on read — sub-events are immutable from the consumer's perspective. */
    @Override
    public byte[] payload() {
        return payload.clone();
    }
}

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

import io.onde.protocol.compound.CompoundEventCodec;
import io.onde.protocol.compound.proto.CompoundPayload;
import io.onde.protocol.compound.proto.SubEvent.Builder;
import io.onde.protocol.event.EventHash;
import io.onde.protocol.event.OndeEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Consumer-side view of a compound event (T22, prompt 03.05). A compound is just a regular {@link
 * OndeEvent} whose {@code payload} bytes carry a magic-prefixed {@code CompoundPayload} protobuf.
 * {@link #from(OndeEvent)} probes the magic and decodes; if the event is not a compound, the method
 * returns {@link Optional#empty()}.
 *
 * <p>The compound itself remains the chain entry — its hash, signature, and CAS commit are those of
 * the wrapped {@link OndeEvent}. The sub-events live inside the payload bytes; the {@code
 * merkleRoot} field of the proto integrity-protects them, but in fact the chain hash already
 * protects them too: any byte change in any sub-event changes the proto-encoded payload, which
 * changes the OndeEvent's preimage, which the {@code io.onde.verify.chain.ChainVerifier} (in the
 * sibling Apache 2.0 {@code onde-verify} module) catches.
 */
public final class CompoundEvent {

    private final OndeEvent envelope;
    private final EventHash merkleRoot;
    private final List<SubEvent> subEvents;

    private CompoundEvent(OndeEvent envelope, EventHash merkleRoot, List<SubEvent> subEvents) {
        this.envelope = envelope;
        this.merkleRoot = merkleRoot;
        this.subEvents = subEvents;
    }

    /**
     * Probe {@code event}'s payload for the compound magic prefix and decode if present. Empty
     * {@link Optional} means {@code event} is a regular single-payload event.
     */
    public static Optional<CompoundEvent> from(OndeEvent event) {
        Objects.requireNonNull(event, "event");
        Optional<CompoundPayload> decoded = CompoundEventCodec.tryDecode(event.payload());
        if (decoded.isEmpty()) {
            return Optional.empty();
        }
        CompoundPayload payload = decoded.get();
        EventHash merkleRoot = new EventHash(payload.getMerkleRoot().toByteArray());
        List<SubEvent> subs = new ArrayList<>(payload.getSubEventsCount());
        for (int i = 0; i < payload.getSubEventsCount(); i++) {
            io.onde.protocol.compound.proto.SubEvent proto = payload.getSubEvents(i);
            subs.add(
                    new SubEvent(
                            i,
                            proto.getEventType(),
                            proto.getPayload().toByteArray(),
                            new EventHash(proto.getSubHash().toByteArray())));
        }
        return Optional.of(
                new CompoundEvent(event, merkleRoot, Collections.unmodifiableList(subs)));
    }

    /** Convenience — true iff {@code event}'s payload is a compound (no decode). */
    public static boolean isCompound(OndeEvent event) {
        Objects.requireNonNull(event, "event");
        return CompoundEventCodec.isCompoundPayload(event.payload());
    }

    /** The wrapped chain event. {@code envelope.hash()} is the compound's hash. */
    public OndeEvent envelope() {
        return envelope;
    }

    /** Convenience — same as {@code envelope().hash()}. */
    public EventHash hash() {
        return envelope.hash();
    }

    /** Root of the merkle tree over the sub-events' sub-hashes. */
    public EventHash merkleRoot() {
        return merkleRoot;
    }

    /** Sub-events in insertion order. The list is immutable. */
    public List<SubEvent> subEvents() {
        return subEvents;
    }

    /** Convenience — number of sub-events. */
    public int size() {
        return subEvents.size();
    }

    /**
     * Recompute the merkle root from the contained sub-events' sub-hashes and confirm it matches
     * the stored {@link #merkleRoot()}. Should always return {@code true} for a compound that has
     * not been tampered with.
     */
    public boolean verifyMerkleRoot() {
        Optional<CompoundPayload> decoded = CompoundEventCodec.tryDecode(envelope.payload());
        return decoded.isPresent() && CompoundEventCodec.merkleRootMatches(decoded.get());
    }

    // Imported for symmetry with the encoder API; not used internally.
    @SuppressWarnings("unused")
    private static final Class<?> PROTO_BUILDER_DOC = Builder.class;
}

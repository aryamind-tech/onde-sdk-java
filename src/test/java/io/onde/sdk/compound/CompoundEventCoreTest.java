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

import static org.assertj.core.api.Assertions.assertThat;

import io.onde.protocol.compound.CompoundEventCodec;
import io.onde.protocol.compound.CompoundEventCodec.SubEventInput;
import io.onde.protocol.event.EventHash;
import io.onde.protocol.event.OndeEvent;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Core-only acceptance for the read-side compound surface (T22). Exercises {@link
 * CompoundEvent#from(OndeEvent)} and {@link CompoundEvent#isCompound(OndeEvent)} against payloads
 * built directly via {@link CompoundEventCodec} from {@code onde-protocol} — no producer, no BUSL
 * store wiring. The pro repo carries the end-to-end producer/decoder integration test.
 */
class CompoundEventCoreTest {

    private static final byte[] DUMMY_SCHEMA = new byte[EventHash.LENGTH];
    private static final byte[] DUMMY_FINGERPRINT = new byte[32];
    private static final byte[] DUMMY_SIGNATURE = new byte[] {0x30, 0x06, 0x02, 0x01, 0x00};

    @Test
    @DisplayName("CompoundEvent.from decodes sub-events in insertion order")
    void decodesInOrder() {
        byte[] payload =
                CompoundEventCodec.encode(
                        List.of(
                                new SubEventInput("order.approved", "ord-1".getBytes()),
                                new SubEventInput("email.queued", "mail-1".getBytes()),
                                new SubEventInput("inventory.reserved", "inv-1".getBytes())));

        OndeEvent envelope = syntheticEvent(payload);
        Optional<CompoundEvent> decoded = CompoundEvent.from(envelope);

        assertThat(decoded).isPresent();
        CompoundEvent c = decoded.get();
        assertThat(c.size()).isEqualTo(3);
        assertThat(c.subEvents().get(0).eventType()).isEqualTo("order.approved");
        assertThat(c.subEvents().get(1).eventType()).isEqualTo("email.queued");
        assertThat(c.subEvents().get(2).eventType()).isEqualTo("inventory.reserved");
        assertThat(c.subEvents().get(0).payload()).isEqualTo("ord-1".getBytes());
        assertThat(c.subEvents().get(0).subIndex()).isZero();
        assertThat(c.subEvents().get(1).subIndex()).isEqualTo(1);
        assertThat(c.subEvents().get(2).subIndex()).isEqualTo(2);
    }

    @Test
    @DisplayName("CompoundEvent.isCompound returns false for non-compound payloads")
    void rejectsNonCompoundPayload() {
        OndeEvent regular = syntheticEvent("not-a-compound".getBytes());
        assertThat(CompoundEvent.isCompound(regular)).isFalse();
        assertThat(CompoundEvent.from(regular)).isEmpty();
    }

    @Test
    @DisplayName("CompoundEvent.verifyMerkleRoot recomputes the stored root from sub-hashes")
    void verifiesMerkleRoot() {
        byte[] payload =
                CompoundEventCodec.encode(
                        List.of(
                                new SubEventInput("a", "alpha".getBytes()),
                                new SubEventInput("b", "bravo".getBytes())));

        CompoundEvent c = CompoundEvent.from(syntheticEvent(payload)).orElseThrow();
        assertThat(c.verifyMerkleRoot()).isTrue();
        assertThat(c.merkleRoot()).isNotNull();
    }

    private static OndeEvent syntheticEvent(byte[] payload) {
        return new OndeEvent(
                EventHash.GENESIS,
                EventHash.GENESIS,
                /* hlc */ 0L,
                DUMMY_SCHEMA,
                DUMMY_FINGERPRINT,
                payload,
                DUMMY_SIGNATURE,
                List.of());
    }
}

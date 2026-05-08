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
package io.onde.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.onde.protocol.chain.HashComputer;
import io.onde.protocol.codec.OndeEventCodec;
import io.onde.protocol.crypto.KeyFingerprint;
import io.onde.protocol.event.EventHash;
import io.onde.protocol.event.OndeEvent;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Acceptance smoke test for prompt 07.06.2 — the open SDK must be sufficient on its own to produce
 * a signed, verifiable Onde event. This test deliberately uses ONLY:
 *
 * <ul>
 *   <li>{@code io.onde.sdk.*} (this Apache 2.0 module)
 *   <li>{@code io.onde.protocol.*} (Apache 2.0 sibling)
 *   <li>{@code java.security.*} stdlib
 * </ul>
 *
 * <p>If a future change accidentally introduces a dependency on proprietary code (e.g. by importing
 * {@code io.onde.store.*} or {@code io.onde.sdk.pro.*}), this test moves to a different module and
 * the open-SDK self-sufficiency claim breaks. Keep that boundary intact.
 */
class EventSignerSmokeTest {

    @Test
    @DisplayName(
            "third-party producer can build, sign, serialise, and verify an Onde event "
                    + "using only the open SDK")
    void thirdPartyProducerEndToEnd() throws Exception {
        // 1. ECDSA P-256 keypair via the JDK stdlib — no BouncyCastle, no proprietary code.
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keyPair = gen.generateKeyPair();

        // 2. Producer's key fingerprint — onde-protocol primitive.
        byte[] fingerprint = KeyFingerprint.fingerprint(keyPair.getPublic());
        assertEquals(HashComputer.PRODUCER_KEY_FINGERPRINT_LENGTH, fingerprint.length);

        // 3. Event fields. Using EventHash.GENESIS as parent so this is a chain-head event.
        EventHash parent = EventHash.GENESIS;
        long hlc = 1_234_567_890L;
        byte[] schemaHash = new byte[EventHash.LENGTH];
        byte[] payload = "third-party event".getBytes(StandardCharsets.UTF_8);
        List<EventHash> intendedAfter = List.of();

        // 4. Canonical preimage + event hash via onde-protocol.
        byte[] preimage =
                HashComputer.preimage(parent, hlc, schemaHash, fingerprint, payload, intendedAfter);
        EventHash hash =
                HashComputer.computeHash(
                        parent, hlc, schemaHash, fingerprint, payload, intendedAfter);

        // 5. Sign the preimage with EventSigner — the symbol moved here in 07.06.2.
        EventSigner signer = new EventSigner(keyPair.getPrivate());
        byte[] signature = signer.sign(preimage);
        assertThat(signature).as("signature must be non-empty DER bytes").isNotEmpty();

        // 6. Build the OndeEvent record.
        OndeEvent event =
                new OndeEvent(
                        hash,
                        parent,
                        hlc,
                        schemaHash,
                        fingerprint,
                        payload,
                        signature,
                        intendedAfter);

        // 7. Independent verification using JDK Signature.verify against the matching public key.
        //    Uses EventSigner.algorithm() so the algorithm string is owned by one place.
        Signature verifier = Signature.getInstance(EventSigner.algorithm());
        verifier.initVerify(keyPair.getPublic());
        verifier.update(preimage);
        assertTrue(
                verifier.verify(signature),
                "signature must verify against the producer's own public key");

        // 8. Canonical round-trip via OndeEventCodec.
        byte[] serialised = OndeEventCodec.encode(event);
        OndeEvent decoded = OndeEventCodec.decode(serialised);
        assertEquals(event, decoded, "encode → decode must be lossless");
        assertArrayEquals(signature, decoded.producerSignature());

        // 9. Tamper resistance: a single byte flip in the payload produces a preimage whose
        //    signature no longer verifies — the open primitives detect tampering on their own.
        byte[] tamperedPayload = payload.clone();
        tamperedPayload[0] ^= 0x01;
        byte[] tamperedPreimage =
                HashComputer.preimage(
                        parent, hlc, schemaHash, fingerprint, tamperedPayload, intendedAfter);
        Signature reverify = Signature.getInstance(EventSigner.algorithm());
        reverify.initVerify(keyPair.getPublic());
        reverify.update(tamperedPreimage);
        assertFalse(
                reverify.verify(signature),
                "signature over original preimage must not verify against tampered preimage");
    }

    @Test
    @DisplayName("EventSigner.algorithm() returns the JCA name expected by verifiers")
    void algorithmName() {
        assertEquals("SHA256withECDSA", EventSigner.algorithm());
    }

    @Test
    @DisplayName("two distinct keys produce mutually-incompatible signatures")
    void crossKeyVerificationFails() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair a = gen.generateKeyPair();
        KeyPair b = gen.generateKeyPair();

        byte[] preimage = "cross-key sanity".getBytes(StandardCharsets.UTF_8);
        byte[] signedByA = new EventSigner(a.getPrivate()).sign(preimage);

        Signature verifyAsB = Signature.getInstance(EventSigner.algorithm());
        verifyAsB.initVerify(b.getPublic());
        verifyAsB.update(preimage);
        assertFalse(
                verifyAsB.verify(signedByA),
                "signature minted by key A must not verify under key B");

        // Sanity: A still verifies its own signature.
        Signature verifyAsA = Signature.getInstance(EventSigner.algorithm());
        verifyAsA.initVerify(a.getPublic());
        verifyAsA.update(preimage);
        assertTrue(
                verifyAsA.verify(signedByA), "signature minted by key A must verify under key A");
    }
}

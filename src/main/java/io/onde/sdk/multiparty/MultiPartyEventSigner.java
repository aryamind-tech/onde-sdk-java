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
package io.onde.sdk.multiparty;

import io.onde.sdk.EventSigner;
import java.security.PrivateKey;
import java.util.Objects;

/**
 * Signing primitive for one signer in a multi-party event (D49.6). Implementations are simply
 * "produce this signer's signature over the canonical preimage" — coordination across signers is
 * the caller's responsibility (see {@link MultiPartySignedEvent#aggregate}).
 *
 * <p>The default implementation, {@link DefaultMultiPartyEventSigner}, wraps a JCA {@link
 * PrivateKey} and reuses the Apache 2.0 reference {@link EventSigner} primitive — every signer
 * produces a DER-encoded ECDSA-P256 signature byte-compatible with the single-party reference.
 *
 * <p>Sing-party callers should continue to use {@link EventSigner} directly. Use {@link
 * MultiPartyEventSigner} only when an event genuinely needs more than one signature.
 */
public interface MultiPartyEventSigner {

    /**
     * Sign a preimage as one of N signers. Caller is responsible for coordinating with other
     * signers; this method only produces this signer's signature.
     *
     * @param preimage the canonical event preimage produced by {@code
     *     io.onde.protocol.chain.HashComputer#preimageMultiParty} (or {@code preimage} for the
     *     single-party path). Every signer of the SAME event signs the SAME preimage bytes.
     * @return DER-encoded ECDSA-P256 signature bytes
     */
    byte[] signAsSigner(byte[] preimage);

    /**
     * The 32-byte SHA-256 fingerprint of this signer's public key (per {@code
     * io.onde.protocol.crypto.KeyFingerprint#fingerprint}). Used by {@link MultiPartySignedEvent}
     * to map signatures to the correct slot in the canonical signer list.
     */
    byte[] signerFingerprint();

    /** A defensive-copying default signer wrapping a JCA {@link PrivateKey} and a fingerprint. */
    final class DefaultMultiPartyEventSigner implements MultiPartyEventSigner {
        private final EventSigner delegate;
        private final byte[] fingerprint;

        public DefaultMultiPartyEventSigner(PrivateKey privateKey, byte[] fingerprint) {
            Objects.requireNonNull(privateKey, "privateKey");
            Objects.requireNonNull(fingerprint, "fingerprint");
            this.delegate = new EventSigner(privateKey);
            this.fingerprint = fingerprint.clone();
        }

        @Override
        public byte[] signAsSigner(byte[] preimage) {
            return delegate.sign(preimage);
        }

        @Override
        public byte[] signerFingerprint() {
            return fingerprint.clone();
        }
    }
}

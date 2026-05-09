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

import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Objects;

/**
 * Signs an event preimage with a producer's ECDSA P-256 private key. The underlying JCA algorithm
 * is {@code SHA256withECDSA}, so the bytes passed to {@link #sign(byte[])} are the preimage itself
 * — the SHA-256 step happens inside the {@link Signature} object. The returned signature is
 * DER-encoded per RFC 5480 / RFC 3279, ready to be stored on {@code
 * io.onde.protocol.event.OndeEvent#producerSignature()}.
 *
 * <p>This is the reference signing primitive for the open Onde SDK. Third parties implementing the
 * protocol in other languages should produce signatures byte-compatible with the output of this
 * class — i.e. DER-encoded ECDSA over the canonical preimage produced by {@code
 * io.onde.protocol.chain.HashComputer#preimage}.
 *
 * <p>The signer uses the default JCA provider (typically SunEC on the standard JDK), which is
 * sufficient for SHA256withECDSA over the P-256 curve. Callers requiring a specific provider can
 * construct the {@link Signature} themselves using {@link #algorithm()} as the algorithm name;
 * advanced production-grade variants (batching, retry-aware, hardware-key-backed, identity
 * rotation) live in the proprietary {@code onde-sdk-java-pro} module.
 *
 * <h2>Multi-party signing (D49)</h2>
 *
 * <p>For events that need multiple signers (board approvals, dual-control workflows, M-of-N
 * threshold signing), see {@code io.onde.sdk.multiparty.MultiPartyEventSigner} and {@code
 * io.onde.sdk.multiparty.MultiPartySignedEvent#aggregate}. Multi-party events use a different
 * preimage extension (per D49.3) and a list-of-signatures wire format (per D49.4); the single-party
 * {@link EventSigner} surface is unchanged and continues to be the reference for single-signed
 * events.
 *
 * <p>Stateless after construction — no JCA state is retained between calls; each {@link #sign}
 * obtains a fresh {@link Signature} instance, so concurrent invocations from multiple threads are
 * safe.
 */
public final class EventSigner {

    /** JCA algorithm name used for both signing and verification. */
    private static final String SIG_ALGORITHM = "SHA256withECDSA";

    private final PrivateKey privateKey;

    /**
     * Construct a signer bound to {@code privateKey}. The key must be an EC P-256 (a.k.a. {@code
     * secp256r1} / {@code prime256v1}) private key.
     *
     * @param privateKey the producer's ECDSA P-256 private key.
     */
    public EventSigner(PrivateKey privateKey) {
        this.privateKey = Objects.requireNonNull(privateKey, "privateKey");
    }

    /**
     * Compute a DER-encoded ECDSA signature over {@code SHA-256(hashPreimage)}.
     *
     * <p>The preimage is the same byte sequence consumed by {@code
     * io.onde.protocol.chain.HashComputer} when it derives the event's own hash. Signing the
     * preimage rather than the post-SHA hash means a verifier that recomputes the preimage gets
     * full coverage of every field in one operation.
     *
     * @param hashPreimage the canonical event preimage — see {@code
     *     io.onde.protocol.chain.HashComputer#preimage}.
     * @return DER-encoded ECDSA signature bytes, suitable for {@code
     *     OndeEvent#producerSignature()}.
     */
    public byte[] sign(byte[] hashPreimage) {
        Objects.requireNonNull(hashPreimage, "hashPreimage");
        try {
            Signature signature = Signature.getInstance(SIG_ALGORITHM);
            signature.initSign(privateKey);
            signature.update(hashPreimage);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("ECDSA sign failed", e);
        }
    }

    /**
     * The JCA algorithm name used by this signer. Callers that want to verify a signature with a
     * specific provider can pass this string to {@code Signature.getInstance(algorithm(), ...)}.
     *
     * @return {@code "SHA256withECDSA"}.
     */
    public static String algorithm() {
        return SIG_ALGORITHM;
    }
}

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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Aggregator for multi-party event signatures (D49.6). Produces a canonical, parallel-indexed list
 * of signatures from a {@link Map} of {@code fingerprint -> signature} entries, suitable for
 * passing into {@code OndeEvent}'s multi-party constructor (D49.4).
 *
 * <p>Validation is structural — this class verifies that fingerprints match the declared signer set
 * and that signatures are present in the right cardinality. Cryptographic verification (does the
 * signature actually decrypt under the signer's public key?) is the verifier's job — see {@code
 * io.onde.verify.chain.MultiPartySignatureVerifier}.
 */
public final class MultiPartySignedEvent {

    /** REQUIRED_ALL or THRESHOLD aggregation mode. */
    public enum Mode {
        /** D49.1 — all signers must contribute a signature. */
        REQUIRED_ALL,
        /** D49.2 — at least M-of-N signers must contribute. */
        THRESHOLD
    }

    private final Mode mode;
    private final byte[] primaryFingerprint;
    private final List<byte[]> additionalSigners;
    private final int thresholdRequired;
    private final List<byte[]> orderedSignatures;

    private MultiPartySignedEvent(
            Mode mode,
            byte[] primaryFingerprint,
            List<byte[]> additionalSigners,
            int thresholdRequired,
            List<byte[]> orderedSignatures) {
        this.mode = mode;
        this.primaryFingerprint = primaryFingerprint.clone();
        this.additionalSigners = deepUnmodifiable(additionalSigners);
        this.thresholdRequired = thresholdRequired;
        this.orderedSignatures = deepUnmodifiable(orderedSignatures);
    }

    /**
     * Aggregate signatures into the canonical OWP-compatible list.
     *
     * @param mode REQUIRED_ALL or THRESHOLD per D49.6
     * @param primaryFingerprint the primary signer's 32-byte fingerprint (the
     *     producer_key_fingerprint of the resulting event)
     * @param additionalSigners ordered list of additional signer fingerprints (each 32 bytes)
     * @param thresholdRequired M-of-N value when mode == THRESHOLD; pass {@code 0} for REQUIRED_ALL
     * @param signatureBySignerFingerprint map from signer fingerprint (32 bytes) to that signer's
     *     DER-encoded ECDSA-P256 signature over the canonical preimage. Map keys MUST be byte
     *     arrays of length 32 (the SHA-256 fingerprint).
     */
    public static MultiPartySignedEvent aggregate(
            Mode mode,
            byte[] primaryFingerprint,
            List<byte[]> additionalSigners,
            int thresholdRequired,
            Map<byte[], byte[]> signatureBySignerFingerprint) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(primaryFingerprint, "primaryFingerprint");
        Objects.requireNonNull(additionalSigners, "additionalSigners");
        Objects.requireNonNull(signatureBySignerFingerprint, "signatureBySignerFingerprint");

        // Re-key the input map by hex string so byte[] equality works.
        Map<String, byte[]> byHex = new HashMap<>();
        for (Map.Entry<byte[], byte[]> e : signatureBySignerFingerprint.entrySet()) {
            byte[] fp = e.getKey();
            byte[] sig = e.getValue();
            Objects.requireNonNull(fp, "signature key (fingerprint)");
            Objects.requireNonNull(sig, "signature value");
            if (fp.length != 32) {
                throw new IllegalArgumentException(
                        "signature key fingerprint must be 32 bytes; got " + fp.length);
            }
            String hex = HexFormat.of().formatHex(fp);
            byHex.put(hex, sig.clone());
        }

        // Build the canonical signer order: primary, then additionalSigners in order.
        List<byte[]> canonicalOrder = new ArrayList<>(1 + additionalSigners.size());
        canonicalOrder.add(primaryFingerprint.clone());
        for (byte[] s : additionalSigners) {
            Objects.requireNonNull(s, "additionalSigners entry");
            if (s.length != 32) {
                throw new IllegalArgumentException(
                        "additionalSigners entry must be 32 bytes; got " + s.length);
            }
            canonicalOrder.add(s.clone());
        }
        int totalSigners = canonicalOrder.size();

        switch (mode) {
            case REQUIRED_ALL -> {
                if (thresholdRequired != 0) {
                    throw new IllegalArgumentException(
                            "REQUIRED_ALL aggregation requires thresholdRequired = 0; got "
                                    + thresholdRequired);
                }
                List<byte[]> ordered = new ArrayList<>(totalSigners);
                for (byte[] fp : canonicalOrder) {
                    String hex = HexFormat.of().formatHex(fp);
                    byte[] sig = byHex.get(hex);
                    if (sig == null) {
                        throw new IllegalArgumentException(
                                "REQUIRED_ALL aggregation missing signature for signer " + hex);
                    }
                    ordered.add(sig);
                }
                if (ordered.size() != byHex.size()) {
                    throw new IllegalArgumentException(
                            "REQUIRED_ALL aggregation has unexpected extra signatures (got "
                                    + byHex.size()
                                    + ", expected "
                                    + ordered.size()
                                    + ")");
                }
                return new MultiPartySignedEvent(
                        mode, primaryFingerprint, additionalSigners, 0, ordered);
            }
            case THRESHOLD -> {
                if (thresholdRequired < 1 || thresholdRequired > totalSigners) {
                    throw new IllegalArgumentException(
                            "THRESHOLD thresholdRequired must be in [1, "
                                    + totalSigners
                                    + "]; got "
                                    + thresholdRequired);
                }
                if (byHex.size() < thresholdRequired) {
                    throw new IllegalArgumentException(
                            "THRESHOLD aggregation has "
                                    + byHex.size()
                                    + " signature(s) but "
                                    + thresholdRequired
                                    + " required");
                }
                if (byHex.size() > totalSigners) {
                    throw new IllegalArgumentException(
                            "THRESHOLD aggregation has more signatures ("
                                    + byHex.size()
                                    + ") than signers ("
                                    + totalSigners
                                    + ")");
                }
                List<byte[]> ordered = new ArrayList<>(byHex.size());
                for (byte[] fp : canonicalOrder) {
                    String hex = HexFormat.of().formatHex(fp);
                    if (byHex.containsKey(hex)) {
                        ordered.add(byHex.get(hex));
                    }
                }
                if (ordered.size() != byHex.size()) {
                    throw new IllegalArgumentException(
                            "THRESHOLD aggregation contains signatures from unlisted signers");
                }
                return new MultiPartySignedEvent(
                        mode, primaryFingerprint, additionalSigners, thresholdRequired, ordered);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    public Mode mode() {
        return mode;
    }

    public byte[] primaryFingerprint() {
        return primaryFingerprint.clone();
    }

    public List<byte[]> additionalSigners() {
        List<byte[]> out = new ArrayList<>(additionalSigners.size());
        for (byte[] s : additionalSigners) {
            out.add(s.clone());
        }
        return Collections.unmodifiableList(out);
    }

    public int thresholdRequired() {
        return thresholdRequired;
    }

    /**
     * The signatures in canonical order (primary first, then additionalSigners). For THRESHOLD mode
     * the list contains only the actually-signing subset, in canonical order (entries for
     * non-signing members are absent).
     */
    public List<byte[]> orderedSignatures() {
        List<byte[]> out = new ArrayList<>(orderedSignatures.size());
        for (byte[] s : orderedSignatures) {
            out.add(s.clone());
        }
        return Collections.unmodifiableList(out);
    }

    /** The on-wire indicator byte for the chosen mode (0x01 or 0x02). */
    public byte multiPartyIndicator() {
        return mode == Mode.REQUIRED_ALL ? (byte) 0x01 : (byte) 0x02;
    }

    private static List<byte[]> deepUnmodifiable(List<byte[]> in) {
        if (in.isEmpty()) {
            return List.of();
        }
        List<byte[]> out = new ArrayList<>(in.size());
        for (byte[] e : in) {
            out.add(e.clone());
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public String toString() {
        return "MultiPartySignedEvent[mode="
                + mode
                + ", signers="
                + (1 + additionalSigners.size())
                + ", signatures="
                + orderedSignatures.size()
                + (mode == Mode.THRESHOLD ? ", required=" + thresholdRequired : "")
                + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MultiPartySignedEvent other)) return false;
        if (mode != other.mode) return false;
        if (thresholdRequired != other.thresholdRequired) return false;
        if (!Arrays.equals(primaryFingerprint, other.primaryFingerprint)) return false;
        if (additionalSigners.size() != other.additionalSigners.size()) return false;
        for (int i = 0; i < additionalSigners.size(); i++) {
            if (!Arrays.equals(additionalSigners.get(i), other.additionalSigners.get(i)))
                return false;
        }
        if (orderedSignatures.size() != other.orderedSignatures.size()) return false;
        for (int i = 0; i < orderedSignatures.size(); i++) {
            if (!Arrays.equals(orderedSignatures.get(i), other.orderedSignatures.get(i)))
                return false;
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = mode.hashCode();
        h = 31 * h + thresholdRequired;
        h = 31 * h + Arrays.hashCode(primaryFingerprint);
        for (byte[] s : additionalSigners) h = 31 * h + Arrays.hashCode(s);
        for (byte[] s : orderedSignatures) h = 31 * h + Arrays.hashCode(s);
        return h;
    }
}

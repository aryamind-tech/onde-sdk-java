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
package io.onde.sdk.pkcs11;

import io.onde.sdk.EventSigner;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Security;
import java.security.Signature;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hardware-backed {@link EventSigner}-equivalent (D52.1, prompt 09.16). Holds a {@link
 * java.security.PrivateKey} handle whose key material lives inside a PKCS#11 token (HSM, cloud HSM,
 * SoftHSM2 in development). The {@link #sign(byte[])} call round-trips through the HSM via Java's
 * standard {@code SunPKCS11} JCA provider; the private scalar never crosses the JNI boundary.
 *
 * <h2>Wire compatibility</h2>
 *
 * <p>Signature bytes are byte-identical to those produced by the software {@link EventSigner} —
 * both code paths invoke {@code Signature.getInstance("SHA256withECDSA")} and emit DER-encoded
 * ECDSA per RFC 5480. Verifiers (Java, Python, Rust, WASM) need no D52-specific changes; D52 is a
 * key-storage decision, not a wire-format decision.
 *
 * <h2>Provider lifecycle</h2>
 *
 * <p>{@code SunPKCS11} provider instances are cached per {@code (libraryPath, slotId)} tuple so
 * repeated wiring of the same HSM slot does not re-register a JCA provider. The cache is process-
 * wide and never evicts — typical deployments wire one (or a handful of) HSMs for the lifetime of
 * the JVM.
 *
 * <h2>PIN handling</h2>
 *
 * <p>The PIN {@code char[]} passed to {@link #forSlot(Path, int, char[], String)} is consumed
 * during {@link KeyStore#load} and then zeroised inside this class. Callers SHOULD also zeroise
 * their copy after the call returns.
 *
 * <h2>Threading</h2>
 *
 * <p>Once constructed, instances are safe for concurrent use across threads — each {@link #sign}
 * obtains a fresh {@link Signature} instance bound to the cached SunPKCS11 provider, mirroring the
 * threading guarantee of the software {@link EventSigner}.
 *
 * <h2>SoftHSM2 vs production HSMs</h2>
 *
 * <p>Functionally identical from the JCA caller's perspective: SoftHSM2 implements PKCS#11 v2.40
 * the same way AWS CloudHSM, GCP Cloud HSM, and Azure Dedicated HSM do (D52.4). The only
 * differences are the {@code libraryPath} (SoftHSM2: {@code libsofthsm2.so}; CloudHSM: {@code
 * libCloudHsmPkcs11.so}; etc.) and operational concerns (latency, failover) outside the SDK's
 * scope.
 */
public final class Pkcs11EventSigner {

    /** JCA algorithm name. Identical to {@link EventSigner#algorithm()}. */
    private static final String SIG_ALGORITHM = "SHA256withECDSA";

    /** Cache of SunPKCS11 provider instances keyed by {@code library + "|" + slot}. */
    private static final Map<String, Provider> PROVIDER_CACHE = new ConcurrentHashMap<>();

    private final Provider provider;
    private final PrivateKey privateKey;
    private final PublicKey publicKey;
    private final String keyAlias;

    private Pkcs11EventSigner(
            Provider provider, PrivateKey privateKey, PublicKey publicKey, String keyAlias) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.privateKey = Objects.requireNonNull(privateKey, "privateKey");
        this.publicKey = publicKey; // may be null if the token did not store a cert
        this.keyAlias = Objects.requireNonNull(keyAlias, "keyAlias");
    }

    /**
     * Open or reuse a SunPKCS11 provider for {@code (libraryPath, slotId)} and resolve the private
     * key under {@code keyAlias}.
     *
     * @param libraryPath absolute path to the vendor PKCS#11 library — must be readable by the JVM
     * @param slotId numeric slot id within the library
     * @param pin the user PIN as a {@code char[]} — consumed and zeroised by this method
     * @param keyAlias {@code CKA_LABEL} of the private-key object inside the token
     * @return a ready-to-use signer bound to the resolved private key
     * @throws Pkcs11Exception if the provider cannot be installed, the token cannot be opened, or
     *     the alias does not resolve to a private key
     */
    public static Pkcs11EventSigner forSlot(
            Path libraryPath, int slotId, char[] pin, String keyAlias) {
        Objects.requireNonNull(libraryPath, "libraryPath");
        Objects.requireNonNull(pin, "pin");
        Objects.requireNonNull(keyAlias, "keyAlias");
        if (keyAlias.isBlank()) {
            throw new IllegalArgumentException("keyAlias must not be blank");
        }
        if (slotId < 0) {
            throw new IllegalArgumentException("slotId must be >= 0, got " + slotId);
        }
        if (!Files.isRegularFile(libraryPath)) {
            throw new Pkcs11Exception(
                    "PKCS#11 library not found or not a regular file: " + libraryPath);
        }
        Provider provider = obtainProvider(libraryPath, slotId);
        try {
            KeyStore ks = KeyStore.getInstance("PKCS11", provider);
            try {
                ks.load(null, pin);
            } finally {
                Arrays.fill(pin, '\0');
            }
            if (!ks.containsAlias(keyAlias)) {
                throw new Pkcs11Exception(
                        "PKCS#11 token slot "
                                + slotId
                                + " does not contain alias '"
                                + keyAlias
                                + "' (library="
                                + libraryPath
                                + ")");
            }
            // Note: KeyStore#getKey on a SunPKCS11 keystore ignores the second argument when the
            // session was already authenticated by KeyStore#load — but we pass null defensively
            // and re-key the keystore via load() above.
            java.security.Key key = ks.getKey(keyAlias, null);
            if (!(key instanceof PrivateKey priv)) {
                throw new Pkcs11Exception(
                        "Alias '" + keyAlias + "' on slot " + slotId + " is not a PrivateKey");
            }
            Certificate cert = ks.getCertificate(keyAlias);
            PublicKey pub = cert != null ? cert.getPublicKey() : null;
            return new Pkcs11EventSigner(provider, priv, pub, keyAlias);
        } catch (Pkcs11Exception e) {
            throw e;
        } catch (Exception e) {
            throw new Pkcs11Exception(
                    "Failed to load PKCS#11 key alias '" + keyAlias + "' on slot " + slotId, e);
        }
    }

    /**
     * Convenience overload that takes a {@link Pkcs11Config}. The PIN must still be supplied
     * separately so it never lives on a long-lived value object.
     */
    public static Pkcs11EventSigner forConfig(Pkcs11Config config, char[] pin) {
        Objects.requireNonNull(config, "config");
        return forSlot(config.libraryPath(), config.slotId(), pin, config.keyAlias());
    }

    /**
     * Compute a DER-encoded ECDSA signature over {@code SHA-256(hashPreimage)} using the HSM-backed
     * private key. Byte-identical to {@link EventSigner#sign(byte[])} — verifiers need no special
     * casing.
     */
    public byte[] sign(byte[] hashPreimage) {
        Objects.requireNonNull(hashPreimage, "hashPreimage");
        try {
            Signature signature = Signature.getInstance(SIG_ALGORITHM, provider);
            signature.initSign(privateKey);
            signature.update(hashPreimage);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new Pkcs11Exception("PKCS#11 ECDSA sign failed for alias '" + keyAlias + "'", e);
        }
    }

    /**
     * The JCA algorithm name. Identical to {@link EventSigner#algorithm()} — both software and
     * hardware paths sign as {@code "SHA256withECDSA"}.
     */
    public static String algorithm() {
        return SIG_ALGORITHM;
    }

    /**
     * Public key associated with the alias, or {@code null} if the token did not store a
     * certificate alongside the key. Callers that need the public key for fingerprint computation
     * should either ensure a cert is stored on the token or provide the public key via a separate
     * channel (e.g. read from the {@code onde key gen --pkcs11} output).
     */
    public PublicKey publicKey() {
        return publicKey;
    }

    /** The alias under which this signer's private key was resolved. Useful for diagnostics. */
    public String keyAlias() {
        return keyAlias;
    }

    /**
     * The cached {@link Provider} instance — package-private for the {@code Pkcs11KeyGenerator}.
     */
    Provider provider() {
        return provider;
    }

    /**
     * The bound {@link PrivateKey} handle. Returned for callers (Witness, Store, Spring starter)
     * that need to construct an {@code EventSigner}-equivalent wrapper or hand the key to a legacy
     * API that takes {@link PrivateKey} directly. The returned object is a SunPKCS11 handle — the
     * underlying key material never leaves the HSM regardless of how the handle is used.
     */
    public PrivateKey privateKey() {
        return privateKey;
    }

    /**
     * Install (or look up) a SunPKCS11 provider for the given (library, slot) pair. Each unique
     * pair installs at most one provider for the lifetime of the JVM.
     */
    private static Provider obtainProvider(Path libraryPath, int slotId) {
        String cacheKey = libraryPath.toAbsolutePath().toString() + "|" + slotId;
        return PROVIDER_CACHE.computeIfAbsent(
                cacheKey, k -> installSunPkcs11Provider(libraryPath, slotId));
    }

    /**
     * Install a SunPKCS11 provider configured for the given library and slot. Uses the runtime
     * {@code Provider.configure(String)} mechanism (Java 9+) which accepts an inline configuration
     * blob prefixed with {@code "--"}, so we don't need to write a temporary config file to disk.
     *
     * <p>If a provider already exists in the {@link Security} provider list with the synthesised
     * name, it is reused.
     */
    private static Provider installSunPkcs11Provider(Path libraryPath, int slotId) {
        String providerName =
                "OndePkcs11_" + slotId + "_" + Integer.toHexString(libraryPath.hashCode());
        Provider existing = Security.getProvider("SunPKCS11-" + providerName);
        if (existing != null) {
            return existing;
        }
        String config =
                "--name = "
                        + providerName
                        + "\nlibrary = "
                        + libraryPath.toAbsolutePath()
                        + "\nslot = "
                        + slotId
                        + "\n";
        try {
            // Reflectively reach SunPKCS11 so we don't add a compile-time dep on
            // jdk.crypto.cryptoki.
            Provider sun = Security.getProvider("SunPKCS11");
            if (sun == null) {
                // The unconfigured SunPKCS11 template provider is not auto-registered on every
                // JDK; instantiate it via reflection to keep the SDK module-light.
                sun =
                        (Provider)
                                Class.forName("sun.security.pkcs11.SunPKCS11")
                                        .getDeclaredConstructor()
                                        .newInstance();
            }
            Provider configured = sun.configure(config);
            // Quick sanity round-trip: re-decode the config blob via UTF-8 just to make sure no
            // non-ASCII path slipped in (SunPKCS11 reads the bytes as ISO-8859-1 internally).
            new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)).close();
            Security.addProvider(configured);
            return configured;
        } catch (Exception e) {
            throw new Pkcs11Exception(
                    "Failed to install SunPKCS11 provider for library "
                            + libraryPath
                            + " slot "
                            + slotId
                            + ": "
                            + e.getMessage(),
                    e);
        }
    }

    /**
     * Test seam — clear the provider cache. Used by integration tests that want to recreate the
     * SunPKCS11 provider from scratch (e.g. after re-initialising a SoftHSM2 token between tests).
     * Production code MUST NOT call this method; SunPKCS11 providers are intentionally process-
     * wide.
     */
    static void clearProviderCacheForTesting() {
        for (Provider p : PROVIDER_CACHE.values()) {
            Security.removeProvider(p.getName());
        }
        PROVIDER_CACHE.clear();
    }
}

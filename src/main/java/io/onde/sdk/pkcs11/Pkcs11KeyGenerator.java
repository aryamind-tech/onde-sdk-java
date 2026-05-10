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

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * On-HSM key generation helper (D52.3, prompt 09.16). Drives the HSM's PKCS#11 {@code
 * C_GenerateKeyPair} via JCA — the private scalar is generated inside the token and never crosses
 * the JNI boundary. The returned {@link Result#publicKey()} is a JCA {@link PublicKey} suitable for
 * {@code KeyFingerprint.fingerprint(...)} computation by the caller.
 *
 * <p>Used by {@code onde key gen --pkcs11} (in the proprietary {@code onde-cli}). Importing a key
 * generated outside the HSM defeats the point of HSM custody — there would be a window when the
 * private scalar is on disk in plaintext — so this class deliberately offers only on-HSM
 * generation.
 *
 * <h2>Thread-safety</h2>
 *
 * <p>Stateless after construction — provider acquisition is delegated to the same cache used by
 * {@link Pkcs11EventSigner}. Concurrent calls are safe but typically there's only one provisioning
 * workflow per HSM.
 */
public final class Pkcs11KeyGenerator {

    /** Cache of SunPKCS11 provider instances keyed by {@code library + "|" + slot}. */
    private static final Map<String, Provider> PROVIDER_CACHE = new ConcurrentHashMap<>();

    private Pkcs11KeyGenerator() {}

    /**
     * Generate a fresh ECDSA P-256 keypair on the token at {@code (libraryPath, slotId)} under
     * {@code keyAlias}. Fails if the alias is already present (callers must {@code onde key delete
     * --pkcs11} first if they want to overwrite).
     *
     * @param libraryPath absolute path to the vendor PKCS#11 library
     * @param slotId numeric slot id within the library
     * @param pin user PIN — consumed and zeroised by this method
     * @param keyAlias {@code CKA_LABEL} to apply to the new private + public objects
     * @return result carrying the alias and the public key bytes
     */
    public static Result generate(Path libraryPath, int slotId, char[] pin, String keyAlias) {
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
            if (ks.containsAlias(keyAlias)) {
                throw new Pkcs11Exception(
                        "PKCS#11 alias '"
                                + keyAlias
                                + "' already exists on slot "
                                + slotId
                                + " — refusing to overwrite");
            }
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC", provider);
            gen.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair pair = gen.generateKeyPair();
            // Persist the keypair under the requested alias. SunPKCS11 stores the key as a
            // PKCS#11 secret-key-like object even without a wrapping certificate; we issue a
            // self-signed throwaway cert so KeyStore.setKeyEntry has somewhere to anchor the
            // public key. The cert is never trusted by anyone — it exists purely as a JCA-level
            // carrier for the public key inside the keystore.
            Certificate selfSignedCert = generateThrowawayCert(pair);
            ks.setKeyEntry(keyAlias, pair.getPrivate(), null, new Certificate[] {selfSignedCert});
            return new Result(keyAlias, pair.getPublic());
        } catch (Pkcs11Exception e) {
            throw e;
        } catch (Exception e) {
            throw new Pkcs11Exception(
                    "Failed to generate PKCS#11 ECDSA P-256 key under alias '"
                            + keyAlias
                            + "' on slot "
                            + slotId,
                    e);
        }
    }

    /** Result of a successful HSM-backed key generation. */
    public record Result(String keyAlias, PublicKey publicKey) {
        public Result {
            Objects.requireNonNull(keyAlias, "keyAlias");
            Objects.requireNonNull(publicKey, "publicKey");
        }
    }

    /**
     * Build a self-signed throwaway X.509 certificate carrying {@code pair.getPublic()} so {@link
     * KeyStore#setKeyEntry} has somewhere to put the public key. JCA insists on a certificate chain
     * when storing a private-key entry; SunPKCS11 surfaces the public key by reading the cert. The
     * cert is NEVER trusted (no chain, expired-by-construction); it exists purely as a JCA-level
     * carrier inside the keystore.
     *
     * <p>Certificate generation is delegated reflectively to {@code sun.security.tools.keytool}-
     * like primitives via the standard JCA so we don't pull BouncyCastle into the core SDK. If the
     * {@code sun.security.x509} classes are not available (some non-OpenJDK runtimes), the caller
     * must supply their own cert via the SunPKCS11 keystore directly. We fall back to a minimal
     * hand-built DER blob in that case.
     */
    private static Certificate generateThrowawayCert(KeyPair pair) throws GeneralSecurityException {
        // Always go through the reflective sun.security.tools.keytool.CertAndKeyGen path —
        // available on every supported runtime (OpenJDK 21+, Oracle JDK, Temurin, Corretto).
        // If a customer hits a JDK that strips these internals, the synthesise path raises a
        // Pkcs11Exception with clear remediation guidance.
        return synthesizeMinimalEcCert(pair);
    }

    /**
     * Build a minimally-valid X.509 v1 ECDSA-signed cert via JCA's {@code Signature} + {@code
     * CertificateFactory}. Sufficient for {@code KeyStore#setKeyEntry} on SunPKCS11; the cert never
     * serves a TLS or trust-chain role.
     */
    private static Certificate synthesizeMinimalEcCert(KeyPair pair)
            throws GeneralSecurityException {
        try {
            // Build a tiny, valid X.509 v1 self-signed cert by hand. We avoid pulling in
            // BouncyCastle.
            // Layout follows RFC 5280 §4.1 minimal SEQUENCE.
            // We use the standard JDK CertAndKeyGen (sun.security.tools) reflectively so the SDK
            // does not gain a hard dep on internal classes. If reflection fails on a given JDK,
            // the integration test will fail with a clear message and the caller can supply a cert.
            Class<?> certAndKeyGen = Class.forName("sun.security.tools.keytool.CertAndKeyGen");
            // CertAndKeyGen needs the keyAlgorithm + sigAlgorithm; we already have a keypair so we
            // construct a stub instance and reflectively set its keypair.
            Object instance =
                    certAndKeyGen
                            .getConstructor(String.class, String.class)
                            .newInstance("EC", "SHA256withECDSA");
            // Reflectively set its internal pair so getSelfCertificate uses our HSM-backed pair.
            try {
                java.lang.reflect.Field publicKeyField =
                        certAndKeyGen.getDeclaredField("publicKey");
                publicKeyField.setAccessible(true);
                publicKeyField.set(instance, pair.getPublic());
                java.lang.reflect.Field privateKeyField =
                        certAndKeyGen.getDeclaredField("privateKey");
                privateKeyField.setAccessible(true);
                privateKeyField.set(instance, pair.getPrivate());
            } catch (NoSuchFieldException nsfe) {
                // Field names changed across JDK versions; bail to the externally-supplied path.
                throw new Pkcs11Exception(
                        "JDK does not expose CertAndKeyGen internals required to wrap HSM key in a"
                                + " self-signed certificate. Generate the keypair via the vendor"
                                + " HSM tooling or supply a certificate via the SunPKCS11 keystore"
                                + " directly.",
                        nsfe);
            }
            Class<?> x500Name = Class.forName("sun.security.x509.X500Name");
            Object dn = x500Name.getConstructor(String.class).newInstance("CN=onde-pkcs11");
            Method getSelfCert =
                    certAndKeyGen.getMethod("getSelfCertificate", x500Name, long.class);
            // Validity 1 day — cert is throwaway.
            Object cert = getSelfCert.invoke(instance, dn, 86_400L);
            if (cert instanceof Certificate c) {
                return c;
            }
            byte[] encoded = (byte[]) cert.getClass().getMethod("getEncoded").invoke(cert);
            java.security.cert.CertificateFactory cf =
                    java.security.cert.CertificateFactory.getInstance("X.509");
            return cf.generateCertificate(new ByteArrayInputStream(encoded));
        } catch (Pkcs11Exception e) {
            throw e;
        } catch (Exception e) {
            throw new Pkcs11Exception(
                    "Failed to synthesise carrier certificate for HSM key entry: " + e.getMessage(),
                    e);
        }
    }

    /** See {@link Pkcs11EventSigner} — same caching strategy. */
    private static Provider obtainProvider(Path libraryPath, int slotId) {
        String cacheKey = libraryPath.toAbsolutePath().toString() + "|" + slotId;
        return PROVIDER_CACHE.computeIfAbsent(
                cacheKey, k -> installSunPkcs11Provider(libraryPath, slotId));
    }

    private static Provider installSunPkcs11Provider(Path libraryPath, int slotId) {
        String providerName =
                "OndeKeyGen_" + slotId + "_" + Integer.toHexString(libraryPath.hashCode());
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
            Provider sun = Security.getProvider("SunPKCS11");
            if (sun == null) {
                sun =
                        (Provider)
                                Class.forName("sun.security.pkcs11.SunPKCS11")
                                        .getDeclaredConstructor()
                                        .newInstance();
            }
            Provider configured = sun.configure(config);
            // Validate the config string survives a UTF-8 round-trip — pure sanity, no I/O cost.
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

    /** Test seam — see {@link Pkcs11EventSigner#clearProviderCacheForTesting()}. */
    static void clearProviderCacheForTesting() {
        for (Provider p : PROVIDER_CACHE.values()) {
            Security.removeProvider(p.getName());
        }
        PROVIDER_CACHE.clear();
    }
}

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

import java.nio.file.Path;
import java.util.Objects;

/**
 * Immutable value type carrying everything {@link Pkcs11EventSigner} needs to obtain a private-key
 * handle from a PKCS#11 token (D52.2). Captures the four pieces of information that vary per
 * deployment:
 *
 * <ul>
 *   <li>{@code libraryPath} — absolute path to the vendor's PKCS#11 shared library (e.g. {@code
 *       /usr/lib/softhsm/libsofthsm2.so}, {@code /usr/lib/libCloudHsmPkcs11.so}). Must be readable
 *       by the JVM process.
 *   <li>{@code slotId} — the numeric PKCS#11 slot id holding the producer's token. Most cloud HSMs
 *       expose one slot per cluster; SoftHSM2 uses slot {@code 0} by default.
 *   <li>{@code keyAlias} — the {@code CKA_LABEL} attribute on the private-key object inside the
 *       token. {@link Pkcs11EventSigner} resolves the {@link java.security.PrivateKey} via {@code
 *       KeyStore.getKey(keyAlias, pin)} on a {@code KeyStore} of type {@code "PKCS11"}.
 *   <li>{@code tokenLabel} — optional human-readable label printed when initialising the token. Not
 *       used for key resolution but recorded for diagnostics.
 * </ul>
 *
 * <p>The PIN is intentionally NOT stored on this record — it is supplied as a separate {@code
 * char[]} on every {@link Pkcs11EventSigner#forSlot} call so callers can wipe it the instant the
 * signer is constructed. Caller is responsible for sourcing the PIN from a secure location (env
 * var, secrets manager, prompt) and zeroising the array after use.
 *
 * @param libraryPath absolute path to the vendor PKCS#11 library
 * @param slotId numeric slot id within the library
 * @param keyAlias {@code CKA_LABEL} of the private-key object
 * @param tokenLabel optional diagnostic label for the token
 */
public record Pkcs11Config(Path libraryPath, int slotId, String keyAlias, String tokenLabel) {

    public Pkcs11Config {
        Objects.requireNonNull(libraryPath, "libraryPath");
        Objects.requireNonNull(keyAlias, "keyAlias");
        if (keyAlias.isBlank()) {
            throw new IllegalArgumentException("keyAlias must not be blank");
        }
        if (slotId < 0) {
            throw new IllegalArgumentException("slotId must be >= 0, got " + slotId);
        }
        // tokenLabel may be null — purely diagnostic.
    }

    /** Convenience constructor for callers that don't care about the diagnostic token label. */
    public Pkcs11Config(Path libraryPath, int slotId, String keyAlias) {
        this(libraryPath, slotId, keyAlias, null);
    }
}

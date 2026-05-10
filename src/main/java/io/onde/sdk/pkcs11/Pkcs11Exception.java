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

/**
 * Unchecked failure surfacing PKCS#11 wiring problems (D52, prompt 09.16). Thrown by {@link
 * Pkcs11EventSigner#forSlot} and the related factories when:
 *
 * <ul>
 *   <li>The vendor PKCS#11 library cannot be loaded (missing file, wrong arch, missing native
 *       deps).
 *   <li>The slot cannot be opened (wrong slot id, token uninitialised).
 *   <li>The PIN is rejected.
 *   <li>The requested key alias does not exist on the token, or resolves to a non-private-key.
 *   <li>The HSM rejects a sign operation at runtime (handled inside {@link
 *       Pkcs11EventSigner#sign}).
 * </ul>
 *
 * <p>Unchecked because every PKCS#11 failure surfaces at startup or in the fast path of the
 * producer; wrapping them in checked exceptions would force every caller to catch-and-rethrow with
 * no recovery possible. The error messages embed the slot id and library path (never the PIN or any
 * key bytes) so operators can troubleshoot without leaking secrets into logs.
 */
public final class Pkcs11Exception extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public Pkcs11Exception(String message) {
        super(message);
    }

    public Pkcs11Exception(String message, Throwable cause) {
        super(message, cause);
    }
}

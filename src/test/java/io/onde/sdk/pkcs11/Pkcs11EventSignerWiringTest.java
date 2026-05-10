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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.onde.sdk.EventSigner;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Wiring + error-path unit tests for {@link Pkcs11EventSigner}. None of these tests instantiate a
 * SunPKCS11 provider — they exercise input validation, the error message surface, and the
 * algorithm-name contract. Run unconditionally on every build (D52.6).
 */
class Pkcs11EventSignerWiringTest {

    @Test
    void algorithmMatchesSoftwareSigner() {
        // D52.1 invariant: HSM-signed bytes must be byte-identical to software-signed bytes
        // because verifiers do not know which signer minted them. Both must report the same JCA
        // algorithm name.
        assertThat(Pkcs11EventSigner.algorithm()).isEqualTo(EventSigner.algorithm());
        assertThat(Pkcs11EventSigner.algorithm()).isEqualTo("SHA256withECDSA");
    }

    @Test
    void rejectsMissingLibraryFile() {
        Path nope = Path.of("/this/file/should/not/exist/libpkcs11.so");
        assertThatThrownBy(
                        () ->
                                Pkcs11EventSigner.forSlot(
                                        nope, 0, new char[] {'1', '2', '3', '4'}, "alias"))
                .isInstanceOf(Pkcs11Exception.class)
                .hasMessageContaining("PKCS#11 library not found");
    }

    @Test
    void rejectsBlankAlias() {
        Path nope = Path.of("/this/file/should/not/exist/libpkcs11.so");
        assertThatThrownBy(
                        () ->
                                Pkcs11EventSigner.forSlot(
                                        nope, 0, new char[] {'1', '2', '3', '4'}, "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void rejectsNegativeSlot() {
        Path nope = Path.of("/this/file/should/not/exist/libpkcs11.so");
        assertThatThrownBy(
                        () ->
                                Pkcs11EventSigner.forSlot(
                                        nope, -1, new char[] {'1', '2', '3', '4'}, "alias"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("slotId");
    }

    @Test
    void rejectsNullPin() {
        Path nope = Path.of("/this/file/should/not/exist/libpkcs11.so");
        assertThatThrownBy(() -> Pkcs11EventSigner.forSlot(nope, 0, null, "alias"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("pin");
    }

    @Test
    void forConfigDelegatesToForSlot() {
        Pkcs11Config cfg = new Pkcs11Config(Path.of("/nope"), 0, "alias-x");
        // Just verify it routes the validation: missing library => Pkcs11Exception via forSlot.
        assertThatThrownBy(() -> Pkcs11EventSigner.forConfig(cfg, new char[] {'1', '2', '3', '4'}))
                .isInstanceOf(Pkcs11Exception.class)
                .hasMessageContaining("not found");
    }

    @Test
    void exceptionMessageNeverContainsPin() {
        char[] secretPin = "P@ssw0rd-very-secret".toCharArray();
        Path nope = Path.of("/this/file/should/not/exist/libpkcs11.so");
        try {
            Pkcs11EventSigner.forSlot(nope, 0, secretPin, "alias");
        } catch (Pkcs11Exception e) {
            // The exception message MUST NOT echo the PIN. We deliberately use a recognisable
            // string and assert it does not appear anywhere in the cause chain message text.
            String fullMessage = collectMessages(e);
            assertThat(fullMessage)
                    .as("PKCS#11 error must not leak the PIN value into log/exception text")
                    .doesNotContain("P@ssw0rd-very-secret");
        }
    }

    private static String collectMessages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur.getMessage() != null) {
                sb.append(cur.getMessage()).append('\n');
            }
        }
        return sb.toString();
    }
}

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

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link Pkcs11Config} — pure value-type assertions, no PKCS#11 library needed. Run
 * unconditionally on every build (D52.6).
 */
class Pkcs11ConfigTest {

    @Test
    void capturesAllFourFields() {
        Pkcs11Config cfg =
                new Pkcs11Config(
                        Path.of("/usr/lib/softhsm/libsofthsm2.so"), 0, "alias-1", "token-1");
        assertThat(cfg.libraryPath()).isEqualTo(Path.of("/usr/lib/softhsm/libsofthsm2.so"));
        assertThat(cfg.slotId()).isZero();
        assertThat(cfg.keyAlias()).isEqualTo("alias-1");
        assertThat(cfg.tokenLabel()).isEqualTo("token-1");
    }

    @Test
    void shorterConstructorAcceptsNullTokenLabel() {
        Pkcs11Config cfg = new Pkcs11Config(Path.of("/foo/bar"), 5, "alias-2");
        assertThat(cfg.tokenLabel()).isNull();
        assertThat(cfg.slotId()).isEqualTo(5);
    }

    @Test
    void rejectsNullLibraryPath() {
        assertThatThrownBy(() -> new Pkcs11Config(null, 0, "alias"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("libraryPath");
    }

    @Test
    void rejectsNullKeyAlias() {
        assertThatThrownBy(() -> new Pkcs11Config(Path.of("/foo"), 0, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("keyAlias");
    }

    @Test
    void rejectsBlankKeyAlias() {
        assertThatThrownBy(() -> new Pkcs11Config(Path.of("/foo"), 0, "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void rejectsNegativeSlotId() {
        assertThatThrownBy(() -> new Pkcs11Config(Path.of("/foo"), -1, "alias"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("slotId");
    }
}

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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.security.Signature;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real PKCS#11 round-trip against SoftHSM2 (D52.6). Skipped when SoftHSM2 is not installed —
 * neither {@code softhsm2-util} on PATH nor {@code libsofthsm2.so} at any of the standard paths.
 *
 * <p>Each test provisions a fresh SoftHSM2 token in a per-test temp dir (via {@code SOFTHSM2_CONF}
 * pointing at a generated config) so tests are independent and the host SoftHSM2 token store is
 * untouched.
 *
 * <p><b>If you are reading this because the test is being skipped on your machine:</b> install
 * SoftHSM2 with your package manager:
 *
 * <pre>
 *   apt-get install softhsm2          # Debian/Ubuntu
 *   dnf install softhsm               # Fedora
 *   brew install softhsm              # macOS
 * </pre>
 *
 * Then re-run the build. Production CI images for {@code onde-sdk-java} install SoftHSM2 so this
 * test runs in CI even though it skips on stock developer laptops.
 */
@EnabledIfSoftHsmAvailable
class Pkcs11EventSignerSoftHsmTest {

    private static final String PIN = "1234";
    private static final String SO_PIN = "12345678";
    private static final String TOKEN_LABEL = "onde-test";
    private static final int SLOT_ID = 0;

    private Path softhsmConfig;
    private Path softhsmTokens;

    @BeforeEach
    void initSoftHsmToken(@TempDir Path tmp) throws Exception {
        // Each test gets its own SOFTHSM2_CONF pointing at a fresh tokens directory.
        softhsmTokens = tmp.resolve("tokens");
        Files.createDirectories(softhsmTokens);
        softhsmConfig = tmp.resolve("softhsm2.conf");
        String configBody =
                "directories.tokendir = "
                        + softhsmTokens.toAbsolutePath()
                        + "\n"
                        + "objectstore.backend = file\n"
                        + "log.level = ERROR\n";
        Files.writeString(softhsmConfig, configBody, StandardCharsets.UTF_8);

        // Init the token. Slot 0 is the next free slot until a token is assigned, after which
        // SoftHSM re-numbers the slot. We use --free to let SoftHSM pick, then re-resolve the
        // assigned slot id below.
        runSoftHsmUtil(
                "--init-token",
                "--free",
                "--label",
                TOKEN_LABEL + "-" + UUID.randomUUID(),
                "--so-pin",
                SO_PIN,
                "--pin",
                PIN);

        // Reset the SDK provider cache so new SunPKCS11 providers are created for the new tokens
        // dir (the old provider, if any, is bound to the previous tokens dir).
        Pkcs11EventSigner.clearProviderCacheForTesting();
        Pkcs11KeyGenerator.clearProviderCacheForTesting();
    }

    @AfterEach
    void clearCache() {
        Pkcs11EventSigner.clearProviderCacheForTesting();
        Pkcs11KeyGenerator.clearProviderCacheForTesting();
    }

    @Test
    @DisplayName("generate key on SoftHSM2 then sign a preimage and verify against the public key")
    void generateAndSignAndVerify() throws Exception {
        Path lib = SoftHsmAvailabilityCondition.locateSoftHsmLibrary().orElseThrow();
        String alias = "test-key-" + UUID.randomUUID();

        Pkcs11KeyGenerator.Result genResult =
                Pkcs11KeyGenerator.generate(lib, resolveAssignedSlot(), PIN.toCharArray(), alias);
        PublicKey pub = genResult.publicKey();
        assertThat(pub).isNotNull();
        assertThat(pub.getAlgorithm()).isEqualTo("EC");

        Pkcs11EventSigner signer =
                Pkcs11EventSigner.forSlot(lib, resolveAssignedSlot(), PIN.toCharArray(), alias);
        byte[] preimage =
                "the quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8);
        byte[] signature = signer.sign(preimage);
        assertThat(signature).isNotEmpty();

        Signature verifier = Signature.getInstance(Pkcs11EventSigner.algorithm());
        verifier.initVerify(pub);
        verifier.update(preimage);
        assertThat(verifier.verify(signature))
                .as("HSM-minted signature must verify against the matching public key")
                .isTrue();
    }

    @Test
    @DisplayName("two distinct preimages produce mutually-incompatible signatures")
    void differentPreimagesDoNotCrossVerify() throws Exception {
        Path lib = SoftHsmAvailabilityCondition.locateSoftHsmLibrary().orElseThrow();
        String alias = "test-key-" + UUID.randomUUID();
        int slot = resolveAssignedSlot();

        Pkcs11KeyGenerator.Result genResult =
                Pkcs11KeyGenerator.generate(lib, slot, PIN.toCharArray(), alias);
        Pkcs11EventSigner signer = Pkcs11EventSigner.forSlot(lib, slot, PIN.toCharArray(), alias);

        byte[] sigA = signer.sign("payload A".getBytes(StandardCharsets.UTF_8));

        Signature verifier = Signature.getInstance(Pkcs11EventSigner.algorithm());
        verifier.initVerify(genResult.publicKey());
        verifier.update("payload B".getBytes(StandardCharsets.UTF_8));
        assertThat(verifier.verify(sigA))
                .as("signature over A must not verify against B")
                .isFalse();
    }

    @Test
    @DisplayName("missing alias fails fast with a clear error")
    void missingAliasIsClearError() throws Exception {
        Path lib = SoftHsmAvailabilityCondition.locateSoftHsmLibrary().orElseThrow();
        try {
            Pkcs11EventSigner.forSlot(
                    lib, resolveAssignedSlot(), PIN.toCharArray(), "no-such-alias-here");
            assertThat(false).as("expected Pkcs11Exception").isTrue();
        } catch (Pkcs11Exception e) {
            assertThat(e).hasMessageContaining("no-such-alias-here");
        }
    }

    private void runSoftHsmUtil(String... args) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder();
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("softhsm2-util");
        for (String a : args) {
            cmd.add(a);
        }
        pb.command(cmd);
        pb.environment().put("SOFTHSM2_CONF", softhsmConfig.toAbsolutePath().toString());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        byte[] output = p.getInputStream().readAllBytes();
        int exit = p.waitFor();
        if (exit != 0) {
            throw new IOException(
                    "softhsm2-util "
                            + String.join(" ", args)
                            + " failed (exit "
                            + exit
                            + "): "
                            + new String(output, StandardCharsets.UTF_8));
        }
    }

    /**
     * After {@code --init-token --free}, SoftHSM2 reassigns the token from "next free slot" to a
     * stable slot id. Parse {@code softhsm2-util --show-slots} to find the slot for our token.
     */
    private int resolveAssignedSlot() throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder("softhsm2-util", "--show-slots");
        pb.environment().put("SOFTHSM2_CONF", softhsmConfig.toAbsolutePath().toString());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IOException("softhsm2-util --show-slots failed:\n" + output);
        }
        // Output shape: "Slot N\n  Description: ...\n  ...\n  Token present: yes" — we want the
        // first slot whose Token-present says yes (initialised tokens).
        Integer assigned = null;
        Integer current = null;
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("Slot ")) {
                try {
                    current = Integer.parseInt(trimmed.substring("Slot ".length()).trim());
                } catch (NumberFormatException nfe) {
                    current = null;
                }
            } else if (current != null
                    && trimmed.startsWith("Initialized:")
                    && trimmed.toLowerCase().contains("yes")) {
                assigned = current;
                break;
            }
        }
        if (assigned == null) {
            // Fall back to slot 0 — most distros list the active token there once initialised.
            return SLOT_ID;
        }
        return assigned;
    }
}

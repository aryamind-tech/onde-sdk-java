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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * JUnit 5 {@link ExecutionCondition} backing {@link EnabledIfSoftHsmAvailable}. Probes for {@code
 * softhsm2-util} on {@code PATH} and for one of the standard {@code libsofthsm2.so} locations.
 *
 * <p>Lookup order for the library (matches the order most distros use):
 *
 * <ol>
 *   <li>{@code SOFTHSM_LIB} env var (override hook for tests in unusual locations)
 *   <li>{@code /usr/lib/softhsm/libsofthsm2.so}
 *   <li>{@code /usr/lib/x86_64-linux-gnu/softhsm/libsofthsm2.so}
 *   <li>{@code /usr/local/lib/softhsm/libsofthsm2.so}
 *   <li>{@code /opt/homebrew/lib/softhsm/libsofthsm2.so}
 *   <li>{@code /usr/local/Cellar/softhsm/*}/lib/softhsm/libsofthsm2.so} — common Homebrew shape
 * </ol>
 */
public final class SoftHsmAvailabilityCondition implements ExecutionCondition {

    private static final List<String> CANDIDATE_PATHS =
            List.of(
                    "/usr/lib/softhsm/libsofthsm2.so",
                    "/usr/lib/x86_64-linux-gnu/softhsm/libsofthsm2.so",
                    "/usr/local/lib/softhsm/libsofthsm2.so",
                    "/opt/homebrew/lib/softhsm/libsofthsm2.so");

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (!hasSoftHsm2Util()) {
            return ConditionEvaluationResult.disabled(
                    "softhsm2-util not on PATH — install SoftHSM2 to enable PKCS#11 tests");
        }
        Optional<Path> lib = locateSoftHsmLibrary();
        if (lib.isEmpty()) {
            return ConditionEvaluationResult.disabled(
                    "libsofthsm2.so not found in standard locations — install SoftHSM2 or set"
                            + " SOFTHSM_LIB to enable PKCS#11 tests");
        }
        return ConditionEvaluationResult.enabled("SoftHSM2 available at " + lib.get());
    }

    /**
     * Returns the resolved {@code libsofthsm2.so} path on the current host, or empty if SoftHSM2 is
     * not installed. Public so test classes can read the path for token wiring without duplicating
     * the search logic.
     */
    public static Optional<Path> locateSoftHsmLibrary() {
        String override = System.getenv("SOFTHSM_LIB");
        if (override != null && !override.isBlank()) {
            Path p = Path.of(override);
            if (Files.isRegularFile(p)) {
                return Optional.of(p);
            }
        }
        for (String candidate : CANDIDATE_PATHS) {
            Path p = Path.of(candidate);
            if (Files.isRegularFile(p)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    /**
     * Returns {@code true} iff {@code softhsm2-util --version} runs successfully (exit code 0). The
     * tool is needed for token init / teardown in tests.
     */
    public static boolean hasSoftHsm2Util() {
        ProcessBuilder pb = new ProcessBuilder("softhsm2-util", "--version");
        pb.redirectErrorStream(true);
        try {
            Process p = pb.start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }
}

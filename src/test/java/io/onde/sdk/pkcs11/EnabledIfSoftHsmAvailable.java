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

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Skip the annotated test class or method when SoftHSM2 is not available on the host (D52.6).
 *
 * <p>"Available" is the AND of:
 *
 * <ul>
 *   <li>{@code softhsm2-util} is on {@code PATH} (we shell out to it for token init / teardown).
 *   <li>The {@code libsofthsm2.so} library is locatable at one of the standard paths (Linux: {@code
 *       /usr/lib/softhsm/libsofthsm2.so} or {@code /usr/lib/x86_64-linux-gnu/softhsm/
 *       libsofthsm2.so}; macOS Homebrew: {@code /opt/homebrew/lib/softhsm/libsofthsm2.so}).
 * </ul>
 *
 * <p>When unavailable, the test is reported as SKIPPED with a clear reason — the build still
 * passes. CI environments that install SoftHSM2 (the SDK repo's CI image does) get the real-
 * PKCS#11 coverage automatically.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(SoftHsmAvailabilityCondition.class)
public @interface EnabledIfSoftHsmAvailable {}

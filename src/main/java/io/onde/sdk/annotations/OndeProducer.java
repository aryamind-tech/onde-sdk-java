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
package io.onde.sdk.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method as an Onde event producer (T33).
 *
 * <h2>Multi-party signing (D49.7)</h2>
 *
 * <p>{@link #coSigners()} and {@link #thresholdSigners()} are mutually exclusive multi-party
 * variants:
 *
 * <ul>
 *   <li>{@code coSigners} — names additional signers (string aliases) whose signatures MUST all be
 *       collected before the event is appended (D49.1, REQUIRED_ALL mode).
 *   <li>{@code thresholdSigners} + {@link #thresholdRequired()} — names a set of allowed signers
 *       and the M-of-N quorum required for a valid event (D49.2, THRESHOLD mode).
 * </ul>
 *
 * <p>Both lists carry string aliases that the runtime resolves to {@code MultiPartyEventSigner}
 * instances supplied by the application (typically as Spring beans or via explicit registration
 * with {@code OndeRuntime}). When {@code coSigners} and {@code thresholdSigners} are both empty
 * (the default), the method behaves as a single-party producer — the v0.1.0 surface, byte-
 * identical to v3.0.7. See {@code SPEC_DECISIONS.md} D49.7 for the full annotation contract.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OndeProducer {

    /**
     * String aliases of additional signers whose signatures MUST all be collected before the event
     * is appended (D49.1 REQUIRED_ALL mode). MUST be empty when {@link #thresholdSigners()} is
     * non-empty.
     */
    String[] coSigners() default {};

    /**
     * String aliases of allowed threshold signers (D49.2 THRESHOLD mode). MUST be empty when {@link
     * #coSigners()} is non-empty. When this list is non-empty, {@link #thresholdRequired()} MUST be
     * in {@code [1, thresholdSigners.length + 1]} (the +1 accounts for the primary signer which is
     * always implicitly part of the threshold set).
     */
    String[] thresholdSigners() default {};

    /**
     * The {@code M} in M-of-N for {@link #thresholdSigners()}. Ignored when {@code
     * thresholdSigners} is empty.
     */
    int thresholdRequired() default 0;
}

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
 * Marks a method as an Onde Aggregation Producer (T11/T12). The framework reads from each {@link
 * #inputs}, joins on {@link #correlationKey}, and writes the user method's result to {@link
 * #output} once every input for a window has arrived. The framework auto-derives the output's
 * idempotency token from the input hashes and auto-populates {@code intendedAfter} with those same
 * hashes — the developer never sees either.
 *
 * <p>This is the declarative surface only. The runtime that scans annotated methods and wires input
 * consumers / output producer lives in {@code io.onde.sdk.aggregation}; framework integrations
 * (Spring, Quarkus, etc.) bridge from this annotation to {@code
 * AggregationProducerProcessor.builder()}.
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * @OndeAggregationProducer(
 *     inputs = {"fraud-service/checks", "payment-service/starts"},
 *     output = "risk-scores",
 *     correlationKey = "orderId")
 * public byte[] computeRisk(FraudCheck fraud, PaymentStart payment) {
 *     return riskEngine.compute(fraud, payment).serialize();
 * }
 * }</pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OndeAggregationProducer {

    /** Input log names — the framework subscribes to each and feeds events to the join. */
    String[] inputs();

    /** Output log name — the target chain the joined output is written to. */
    String output();

    /**
     * Logical name of the field to extract from each input event for join correlation (e.g., {@code
     * "orderId"}). The framework integration is responsible for resolving the name to an actual
     * extractor function — either a JSON path against the payload, a custom function registered for
     * this aggregation, or another mechanism. The annotation is intentionally agnostic about the
     * encoding.
     */
    String correlationKey();
}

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
 * Marks a method as an Onde event consumer (T33 / D44.7).
 *
 * <p>The annotated method receives events from the named log in the configured ordering mode. The
 * dispatch runtime — which actually interprets these elements — lives in {@code onde-sdk-java-pro}
 * (proprietary). The annotation surface is Apache 2.0 so consumers can declare their preferences
 * without taking a proprietary dependency.
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * @OndeConsumer(from = "payments", ordering = Ordering.CAUSAL)
 * public void onPayment(OndeEvent event) { ... }
 * }</pre>
 *
 * <h2>Ordering modes</h2>
 *
 * <ul>
 *   <li>{@link Ordering#CHAIN} (default) bypasses the reorder buffer and delivers events in chain
 *       order from the source log.
 *   <li>{@link Ordering#CAUSAL} routes events through {@code ReorderBuffer} so causal predecessors
 *       arrive before dependents (D44.7).
 *   <li>{@link Ordering#AGGREGATION} shares the multi-input join machinery from
 *       {@code @OndeAggregationProducer}.
 * </ul>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OndeConsumer {

    /** Source log name — the framework subscribes to this log and feeds events to the method. */
    String from() default "";

    /**
     * Ordering mode. Default {@link Ordering#CHAIN} matches the protocol's HARD per-producer
     * guarantee.
     */
    Ordering ordering() default Ordering.CHAIN;
}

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
 * Type-level annotation for a Spring bean (or any framework-managed object) that implements
 * {@code io.onde.sdk.multiparty.MultiPartyEventSigner} and should be auto-registered against the
 * {@code MultiPartySignerRegistry} under {@link #alias()}.
 *
 * <p>The annotation is consumed by the Spring auto-config in {@code
 * onde-sdk-java-pro-spring-boot-starter}: every bean annotated with {@code @MultiPartySigner} is
 * registered under its declared alias. The aliases declared by an {@code @OndeProducer.coSigners}
 * or {@code @OndeProducer.thresholdSigners} array MUST match these registered aliases; missing
 * matches fail fast at startup with a descriptive error.
 *
 * <p>F-STORE-QUERY-ERGONOMICS item 15. Lives in the Apache 2.0 core module alongside
 * {@code @OndeProducer} and {@code @OndeConsumer} so the annotation surface a developer reads
 * stays in one place; the auto-discovery runtime lives in the proprietary starter.
 *
 * <p>Example:
 *
 * <pre>{@code
 * @Component
 * @MultiPartySigner(alias = "auditor")
 * public class AuditorSigner implements MultiPartyEventSigner { ... }
 *
 * @Component
 * public class PaymentProducer {
 *     @OndeProducer(coSigners = {"auditor"})
 *     public void onPayment(...) { ... }
 * }
 * }</pre>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface MultiPartySigner {

    /**
     * The alias under which this signer is registered. Must match a value declared in some
     * {@code @OndeProducer.coSigners()} or {@code @OndeProducer.thresholdSigners()} array on a
     * producer that needs this signer; otherwise the signer is registered but never invoked.
     * Non-empty.
     */
    String alias();
}

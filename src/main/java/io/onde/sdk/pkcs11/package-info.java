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

/**
 * Hardware-backed key management via PKCS#11 (D52, prompt 09.16).
 *
 * <p>Optional companion to {@link io.onde.sdk.EventSigner}. {@link
 * io.onde.sdk.pkcs11.Pkcs11EventSigner} produces signatures that are byte-identical to the software
 * signer; verifiers (Java, Python, Rust, WASM) need no special handling. Customers integrate
 * hardware-backed signing through configuration (Spring starter / Witness YAML / Store YAML / CLI
 * flags), never by calling these classes directly from application code.
 *
 * <p>Validated PKCS#11 targets at v0.1.0: AWS CloudHSM, Google Cloud HSM, Azure Dedicated HSM, and
 * SoftHSM2 for development. On-premises HSMs (Thales / nShield, Utimaco, Yubico HSM) work via
 * vendor libraries but are not validated in v0.1.0 testing.
 */
package io.onde.sdk.pkcs11;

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
 * Read-side decode types for T22 atomic multi-output events. {@link
 * io.onde.sdk.compound.CompoundEvent#from(io.onde.protocol.event.OndeEvent)} probes a payload for
 * the compound magic prefix and returns the decoded sub-events; {@link
 * io.onde.sdk.compound.SubEvent} is the per-sub-event record. The encode side (write builder,
 * producer wiring) lives in the proprietary {@code onde-sdk-java-pro} module.
 */
package io.onde.sdk.compound;

/**
 * Read-side decode types for T22 atomic multi-output events. {@link
 * io.onde.sdk.compound.CompoundEvent#from(io.onde.protocol.event.OndeEvent)} probes a payload for
 * the compound magic prefix and returns the decoded sub-events; {@link
 * io.onde.sdk.compound.SubEvent} is the per-sub-event record. The encode side (write builder,
 * producer wiring) lives in the proprietary {@code onde-sdk-java-pro} module.
 */
package io.onde.sdk.compound;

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
package io.onde.sdk.multiparty;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MultiPartySignedEventTest {

    private static byte[] filled(int len, int v) {
        byte[] b = new byte[len];
        Arrays.fill(b, (byte) v);
        return b;
    }

    @Test
    void requiredAllAggregatesInCanonicalOrder() {
        byte[] primary = filled(32, 0x33);
        byte[] co1 = filled(32, 0x44);
        byte[] co2 = filled(32, 0x55);
        byte[] sigPrimary = "sig-primary".getBytes();
        byte[] sigCo1 = "sig-co1".getBytes();
        byte[] sigCo2 = "sig-co2".getBytes();

        Map<byte[], byte[]> sigMap = new LinkedHashMap<>();
        // Insertion order is INTENTIONALLY scrambled — aggregate must re-order to canonical.
        sigMap.put(co2, sigCo2);
        sigMap.put(primary, sigPrimary);
        sigMap.put(co1, sigCo1);

        MultiPartySignedEvent agg =
                MultiPartySignedEvent.aggregate(
                        MultiPartySignedEvent.Mode.REQUIRED_ALL,
                        primary,
                        List.of(co1, co2),
                        0,
                        sigMap);
        List<byte[]> ordered = agg.orderedSignatures();
        assertEquals(3, ordered.size());
        assertArrayEquals(sigPrimary, ordered.get(0), "primary first");
        assertArrayEquals(sigCo1, ordered.get(1), "co1 second");
        assertArrayEquals(sigCo2, ordered.get(2), "co2 third");
    }

    @Test
    void requiredAllRejectsMissingSignature() {
        byte[] primary = filled(32, 0x33);
        byte[] co1 = filled(32, 0x44);
        byte[] co2 = filled(32, 0x55);
        Map<byte[], byte[]> sigMap = new LinkedHashMap<>();
        sigMap.put(primary, "p".getBytes());
        sigMap.put(co1, "c1".getBytes());
        // co2 missing
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MultiPartySignedEvent.aggregate(
                                MultiPartySignedEvent.Mode.REQUIRED_ALL,
                                primary,
                                List.of(co1, co2),
                                0,
                                sigMap));
    }

    @Test
    void thresholdWithExactlyMValidPasses() {
        byte[] p = filled(32, 0x33);
        byte[] s2 = filled(32, 0x44);
        byte[] s3 = filled(32, 0x55);
        byte[] s4 = filled(32, 0x66);
        byte[] s5 = filled(32, 0x77);
        Map<byte[], byte[]> sigMap = new LinkedHashMap<>();
        // Submit 3 of 5 — primary, s2, s4. Aggregate must order them as [primary, s2, s4].
        sigMap.put(p, "P".getBytes());
        sigMap.put(s4, "S4".getBytes());
        sigMap.put(s2, "S2".getBytes());

        MultiPartySignedEvent agg =
                MultiPartySignedEvent.aggregate(
                        MultiPartySignedEvent.Mode.THRESHOLD,
                        p,
                        List.of(s2, s3, s4, s5),
                        3,
                        sigMap);
        assertEquals(3, agg.orderedSignatures().size());
        assertArrayEquals("P".getBytes(), agg.orderedSignatures().get(0));
        assertArrayEquals("S2".getBytes(), agg.orderedSignatures().get(1));
        assertArrayEquals("S4".getBytes(), agg.orderedSignatures().get(2));
        assertEquals(3, agg.thresholdRequired());
        assertEquals((byte) 0x02, agg.multiPartyIndicator());
    }

    @Test
    void thresholdRejectsUnderQuorum() {
        byte[] p = filled(32, 0x33);
        byte[] s2 = filled(32, 0x44);
        byte[] s3 = filled(32, 0x55);
        Map<byte[], byte[]> sigMap = new LinkedHashMap<>();
        sigMap.put(p, "P".getBytes());
        sigMap.put(s2, "S2".getBytes()); // only 2, need 3
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MultiPartySignedEvent.aggregate(
                                MultiPartySignedEvent.Mode.THRESHOLD,
                                p,
                                List.of(s2, s3),
                                3,
                                sigMap));
    }

    @Test
    void thresholdRejectsUnlistedSigner() {
        byte[] p = filled(32, 0x33);
        byte[] s2 = filled(32, 0x44);
        byte[] outsider = filled(32, 0xCC);
        Map<byte[], byte[]> sigMap = new LinkedHashMap<>();
        sigMap.put(p, "P".getBytes());
        sigMap.put(outsider, "X".getBytes());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MultiPartySignedEvent.aggregate(
                                MultiPartySignedEvent.Mode.THRESHOLD, p, List.of(s2), 2, sigMap));
    }

    @Test
    void rejectsBadFingerprintLength() {
        byte[] p = filled(32, 0x33);
        Map<byte[], byte[]> sigMap = new LinkedHashMap<>();
        sigMap.put(filled(31, 0x44), "X".getBytes()); // wrong length
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        MultiPartySignedEvent.aggregate(
                                MultiPartySignedEvent.Mode.REQUIRED_ALL,
                                p,
                                List.of(filled(32, 0x44)),
                                0,
                                sigMap));
    }
}

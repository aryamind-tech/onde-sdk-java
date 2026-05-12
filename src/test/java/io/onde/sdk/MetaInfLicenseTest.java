/*
 * Copyright 2026 Aryamind SARL
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 */
package io.onde.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * LAUNCH.07 meta-audit Gap 13.1: Apache 2.0 §4 redistribution requires bundling LICENSE + NOTICE
 * inside the jar. Asserts that the build's resources block (pom.xml) is wiring them into META-INF/.
 * Failure here means the produced artifact will be rejected by Maven Central / Sonatype validations
 * or flagged by enterprise open-source-license scanners.
 */
final class MetaInfLicenseTest {

    @Test
    void metaInfLicenseIsBundled() throws Exception {
        URL url = MetaInfLicenseTest.class.getClassLoader().getResource("META-INF/LICENSE.txt");
        assertThat(url).as("META-INF/LICENSE.txt must be present in the jar").isNotNull();
        try (InputStream in = url.openStream()) {
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(content).contains("Apache License");
        }
    }

    @Test
    void metaInfNoticeIsBundled() throws Exception {
        URL url = MetaInfLicenseTest.class.getClassLoader().getResource("META-INF/NOTICE");
        assertThat(url).as("META-INF/NOTICE must be present in the jar").isNotNull();
        try (InputStream in = url.openStream()) {
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(content).isNotBlank();
        }
    }
}

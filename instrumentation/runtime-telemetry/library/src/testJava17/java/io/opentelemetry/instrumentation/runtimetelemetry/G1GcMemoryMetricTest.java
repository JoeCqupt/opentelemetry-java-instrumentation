/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.instrumentation.runtimetelemetry;

import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.ATTR_G1_EDEN_SPACE;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.ATTR_G1_SURVIVOR_SPACE;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.BYTES;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.END_OF_MAJOR_GC;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.END_OF_MINOR_GC;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_DESCRIPTION_COMMITTED;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_DESCRIPTION_GC_DURATION;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_DESCRIPTION_MEMORY;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_DESCRIPTION_MEMORY_AFTER;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_DESCRIPTION_MEMORY_LIMIT;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_NAME_COMMITTED;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_NAME_GC_DURATION;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_NAME_MEMORY;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_NAME_MEMORY_AFTER;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.METRIC_NAME_MEMORY_LIMIT;
import static io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants.SECONDS;
import static io.opentelemetry.semconv.JvmAttributes.JVM_GC_ACTION;
import static io.opentelemetry.semconv.JvmAttributes.JVM_GC_NAME;
import static io.opentelemetry.semconv.JvmAttributes.JVM_MEMORY_POOL_NAME;
import static io.opentelemetry.semconv.JvmAttributes.JVM_MEMORY_TYPE;
import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.testing.assertj.LongSumAssert;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class G1GcMemoryMetricTest {

  @RegisterExtension
  final JfrExtension jfrExtension = new JfrExtension("jvm.gc.duration", "jvm.memory.*");

  @Test
  void shouldHavePeriodicHeapMetrics() {
    Assumptions.assumeTrue(JfrExtension.hasEvent("jdk.GCHeapMemoryPoolUsage"));
    Attributes oldGen = Attributes.of(JVM_MEMORY_TYPE, "heap", JVM_MEMORY_POOL_NAME, "G1 Old Gen");
    jfrExtension.waitAndAssertMetrics(
        metric ->
            metric
                .hasName(METRIC_NAME_MEMORY)
                .hasUnit(BYTES)
                .hasDescription(METRIC_DESCRIPTION_MEMORY)
                .hasLongSumSatisfying(G1GcMemoryMetricTest::hasGcAttributes),
        metric ->
            metric
                .hasName(METRIC_NAME_COMMITTED)
                .hasUnit(BYTES)
                .hasDescription(METRIC_DESCRIPTION_COMMITTED)
                .hasLongSumSatisfying(G1GcMemoryMetricTest::hasGcAttributes),
        metric ->
            metric
                .hasName(METRIC_NAME_MEMORY_LIMIT)
                .hasUnit(BYTES)
                .hasDescription(METRIC_DESCRIPTION_MEMORY_LIMIT)
                .hasLongSumSatisfying(
                    sum -> sum.containsPointsSatisfying(point -> point.hasAttributes(oldGen))));
  }

  @Test
  void shouldHaveUsageAfterLastGc() {
    System.gc();
    jfrExtension.waitAndAssertMetrics(metric ->
        metric
            .hasName(METRIC_NAME_MEMORY_AFTER)
            .hasUnit(BYTES)
            .hasDescription(METRIC_DESCRIPTION_MEMORY_AFTER)
            .hasLongSumSatisfying(G1GcMemoryMetricTest::hasGcAttributes));
  }

  private static void hasGcAttributes(LongSumAssert sum) {
    sum.containsPointsSatisfying(
        point -> point.hasAttributes(ATTR_G1_EDEN_SPACE),
        point -> point.hasAttributes(ATTR_G1_SURVIVOR_SPACE));
  }

  @Test
  void shouldHaveGcDurationMetrics() {
    // TODO: Need a reliable way to test old and young gen GC in isolation.
    System.gc();
    Attributes minorGcAttributes =
        Attributes.of(JVM_GC_NAME, "G1 Young Generation", JVM_GC_ACTION, END_OF_MINOR_GC);
    Attributes majorGcAttributes =
        Attributes.of(JVM_GC_NAME, "G1 Old Generation", JVM_GC_ACTION, END_OF_MAJOR_GC);
    jfrExtension.waitAndAssertMetrics(metric ->
        metric
            .hasName(METRIC_NAME_GC_DURATION)
            .hasUnit(SECONDS)
            .hasDescription(METRIC_DESCRIPTION_GC_DURATION)
            .satisfies(data ->
                assertThat(data.getHistogramData().getPoints())
                    .anyMatch(p ->
                        p.getSum() > 0
                            && (p.getAttributes().equals(minorGcAttributes)
                                || p.getAttributes().equals(majorGcAttributes)))));
  }
}

/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.instrumentation.runtimetelemetry.internal;

import static io.opentelemetry.semconv.JvmAttributes.JVM_MEMORY_POOL_NAME;
import static java.util.Collections.emptySet;
import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.garbagecollection.G1GarbageCollectionHandler;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.garbagecollection.GarbageCollectionHandler;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jdk.jfr.consumer.RecordedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HandlerRegistryTest {

  @Test
  void doesNotCreateInstrumentsForUnavailableEvents() {
    Meter meter = mock(Meter.class);

    assertThat(
            HandlerRegistry.getHandlers(
                meter, "jvm.class.count"::equals, false, false, emptySet(), List.of()))
        .isEmpty();
    verifyNoInteractions(meter);
  }

  @ParameterizedTest
  @CsvSource({"G1 Young Generation,jdk.G1HeapSummary", "PS Scavenge,jdk.PSHeapSummary"})
  void gcSummariesOnlyProvidePostGcUsage(String collector, String event) {
    try (SdkMeterProvider provider = SdkMeterProvider.builder().build()) {
      List<RecordedEventHandler> handlers =
          HandlerRegistry.getHandlers(
              provider.get("test"),
              name -> name.startsWith("jvm.memory.used"),
              false,
              false,
              Set.of(event),
              List.of(collector));
      assertThat(handlers).hasSize(1);
      try (RecordedEventHandler handler = handlers.get(0)) {
        assertThat(handler.getMetricNames()).containsExactly("jvm.memory.used_after_last_gc");
      }
    }
  }

  @Test
  void periodicSamplesReplaceOnlyTheSampledHeapPool() {
    List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans();
    String heapPool =
        pools.stream()
            .filter(pool -> pool.getType() == MemoryType.HEAP)
            .map(MemoryPoolMXBean::getName)
            .findFirst()
            .orElseThrow();
    List<String> names = pools.stream().map(MemoryPoolMXBean::getName).toList();
    InMemoryMetricReader reader = InMemoryMetricReader.create();
    try (SdkMeterProvider provider =
        SdkMeterProvider.builder().registerMetricReader(reader).build()) {
      List<RecordedEventHandler> handlers =
          HandlerRegistry.getHandlers(
              provider.get("test"),
              name -> name.startsWith("jvm.memory."),
              true,
              false,
              Set.of("jdk.GCHeapMemoryPoolUsage", "jdk.G1HeapSummary", "jdk.MetaspaceSummary"),
              List.of("G1 Young Generation"));
      assertThat(handlers).hasSize(1);
      try (RecordedEventHandler handler = handlers.get(0)) {
        assertThat(handler.getPollingDuration()).contains(Duration.ofSeconds(1));
        assertThat(values(reader.collectAllMetrics(), "jvm.memory.used").keySet())
            .containsExactlyInAnyOrderElementsOf(names);

        handler.accept(heapUsageEvent(heapPool, 11, 32, -1));
        Collection<MetricData> metrics = reader.collectAllMetrics();
        assertThat(values(metrics, "jvm.memory.used")).containsEntry(heapPool, 11L);
        assertThat(values(metrics, "jvm.memory.committed")).containsEntry(heapPool, 32L);
        assertThat(values(metrics, "jvm.memory.limit")).doesNotContainKey(heapPool);

        handler.accept(heapUsageEvent(heapPool, 22, 32, 64));
        metrics = reader.collectAllMetrics();
        assertThat(values(metrics, "jvm.memory.used"))
            .containsEntry(heapPool, 22L)
            .containsOnlyKeys(names);
        assertThat(values(metrics, "jvm.memory.limit")).containsEntry(heapPool, 64L);
      }
      assertThat(reader.collectAllMetrics()).isEmpty();
    }
  }

  // Mockito inline supports the final accessors on RecordedEvent.
  @SuppressWarnings("CannotMockMethod")
  private static RecordedEvent heapUsageEvent(String pool, long used, long committed, long max) {
    RecordedEvent sample = mock(RecordedEvent.class);
    when(sample.getString("name")).thenReturn(pool);
    when(sample.getLong("used")).thenReturn(used);
    when(sample.getLong("committed")).thenReturn(committed);
    when(sample.getLong("max")).thenReturn(max);
    return sample;
  }

  private static Map<String, Long> values(Collection<MetricData> metrics, String name) {
    return metrics.stream()
        .filter(metric -> metric.getName().equals(name))
        .flatMap(metric -> metric.getLongSumData().getPoints().stream())
        .collect(
            toMap(
                point -> point.getAttributes().get(JVM_MEMORY_POOL_NAME), LongPointData::getValue));
  }

  @Test
  void usesG1GarbageCollectionEvent() {
    Meter meter = SdkMeterProvider.builder().build().get("test");

    assertThat(
            HandlerRegistry.getHandlers(
                meter,
                "jvm.gc.duration"::equals,
                false,
                false,
                Set.of("jdk.G1GarbageCollection", "jdk.GarbageCollection"),
                List.of("G1 Young Generation", "G1 Old Generation")))
        .singleElement()
        .isInstanceOf(G1GarbageCollectionHandler.class);
  }

  @ParameterizedTest
  @CsvSource({"ZGC Pauses,ZGC Cycles", "Shenandoah Pauses,Shenandoah Cycles"})
  void leavesGcDurationToJmx(String pauses, String cycles) {
    Meter meter = SdkMeterProvider.builder().build().get("test");

    assertThat(
            HandlerRegistry.getHandlers(
                meter,
                "jvm.gc.duration"::equals,
                false,
                false,
                Set.of(
                    "jdk.G1GarbageCollection",
                    "jdk.YoungGarbageCollection",
                    "jdk.OldGarbageCollection",
                    "jdk.GarbageCollection"),
                List.of(pauses, cycles)))
        .isEmpty();
  }

  @Test
  void usesGenericGarbageCollectionEventOnceForNativeImageSerialGc() {
    Meter meter = SdkMeterProvider.builder().build().get("test");

    assertThat(
            HandlerRegistry.getHandlers(
                meter,
                "jvm.gc.duration"::equals,
                false,
                false,
                Set.of(
                    "jdk.G1GarbageCollection",
                    "jdk.YoungGarbageCollection",
                    "jdk.OldGarbageCollection",
                    "jdk.GarbageCollection"),
                List.of("young generation scavenger", "complete scavenger")))
        .singleElement()
        .isInstanceOf(GarbageCollectionHandler.class);
  }
}

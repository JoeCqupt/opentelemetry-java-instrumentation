/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.instrumentation.runtimetelemetry.internal.memory;

import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.MemoryPools;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.RecordedEventHandler;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import jdk.jfr.consumer.RecordedEvent;

/**
 * This class is internal and is hence not for public use. Its APIs are unstable and can change at
 * any time.
 */
public final class GcHeapMemoryPoolUsageHandler implements RecordedEventHandler {
  private final Map<String, MemoryUsage> samples = new ConcurrentHashMap<>();
  private final Set<String> metricNames;
  private final boolean useJmxFallback;
  private final List<AutoCloseable> observables;

  @Nullable
  public static GcHeapMemoryPoolUsageHandler create(
      Meter meter, Predicate<String> metricNamePredicate, boolean useJmxFallback) {
    Set<String> metricNames =
        RecordedEventHandler.selectMetricNames(
            metricNamePredicate,
            Constants.METRIC_NAME_MEMORY,
            Constants.METRIC_NAME_COMMITTED,
            Constants.METRIC_NAME_MEMORY_LIMIT);
    return metricNames.isEmpty()
        ? null
        : new GcHeapMemoryPoolUsageHandler(meter, metricNames, useJmxFallback);
  }

  private GcHeapMemoryPoolUsageHandler(
      Meter meter, Set<String> metricNames, boolean useJmxFallback) {
    this.metricNames = metricNames;
    this.useJmxFallback = useJmxFallback;
    observables = MemoryPools.registerObservers(meter, metricNames::contains, this::currentUsage);
  }

  @Nullable
  private MemoryUsage currentUsage(MemoryPoolMXBean pool) {
    // Use a single callback per metric so the first sample cannot race a separate JMX observer.
    if (pool.getType() == MemoryType.HEAP) {
      MemoryUsage sample = samples.get(pool.getName());
      if (sample != null) {
        return sample;
      }
    }
    return useJmxFallback ? pool.getUsage() : null;
  }

  @Override
  public String getEventName() {
    return "jdk.GCHeapMemoryPoolUsage";
  }

  @Override
  public Set<String> getMetricNames() {
    return metricNames;
  }

  @Override
  public Optional<Duration> getPollingDuration() {
    return Optional.of(Duration.ofSeconds(1));
  }

  @Override
  public void accept(RecordedEvent event) {
    samples.put(
        event.getString("name"),
        new MemoryUsage(
            -1,
            event.getLong(Constants.USED),
            event.getLong(Constants.COMMITTED),
            event.getLong("max")));
  }

  @Override
  public void close() {
    RecordedEventHandler.closeObservables(observables);
  }
}

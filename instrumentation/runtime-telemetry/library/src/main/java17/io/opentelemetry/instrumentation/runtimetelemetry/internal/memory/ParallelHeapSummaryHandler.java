/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.instrumentation.runtimetelemetry.internal.memory;

import static io.opentelemetry.semconv.JvmAttributes.JVM_MEMORY_POOL_NAME;
import static io.opentelemetry.semconv.JvmAttributes.JVM_MEMORY_TYPE;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongUpDownCounter;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.Constants;
import io.opentelemetry.instrumentation.runtimetelemetry.internal.RecordedEventHandler;
import java.util.Set;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import jdk.jfr.consumer.RecordedEvent;

/**
 * This class is internal and is hence not for public use. Its APIs are unstable and can change at
 * any time.
 */
public final class ParallelHeapSummaryHandler implements RecordedEventHandler {
  private static final Attributes ATTR_MEMORY_EDEN =
      Attributes.of(JVM_MEMORY_TYPE, Constants.HEAP, JVM_MEMORY_POOL_NAME, "PS Eden Space");
  private static final Attributes ATTR_MEMORY_SURVIVOR =
      Attributes.of(JVM_MEMORY_TYPE, Constants.HEAP, JVM_MEMORY_POOL_NAME, "PS Survivor Space");
  private static final Attributes ATTR_MEMORY_OLD =
      Attributes.of(JVM_MEMORY_TYPE, Constants.HEAP, JVM_MEMORY_POOL_NAME, "PS Old Gen");

  private final ObservableLongUpDownCounter observable;
  @Nullable private volatile Usage lastGc;

  @Nullable
  public static ParallelHeapSummaryHandler create(
      Meter meter, Predicate<String> metricNamePredicate) {
    return metricNamePredicate.test(Constants.METRIC_NAME_MEMORY_AFTER)
        ? new ParallelHeapSummaryHandler(meter)
        : null;
  }

  private ParallelHeapSummaryHandler(Meter meter) {
    observable =
        meter
            .upDownCounterBuilder(Constants.METRIC_NAME_MEMORY_AFTER)
            .setDescription(Constants.METRIC_DESCRIPTION_MEMORY_AFTER)
            .setUnit(Constants.BYTES)
            .buildWithCallback(measurement -> {
              Usage usage = lastGc;
              if (usage != null) {
                measurement.record(usage.eden(), ATTR_MEMORY_EDEN);
                measurement.record(usage.survivor(), ATTR_MEMORY_SURVIVOR);
                measurement.record(usage.old(), ATTR_MEMORY_OLD);
              }
            });
  }

  @Override
  public String getEventName() {
    return "jdk.PSHeapSummary";
  }

  @Override
  public Set<String> getMetricNames() {
    return Set.of(Constants.METRIC_NAME_MEMORY_AFTER);
  }

  @Override
  public void accept(RecordedEvent event) {
    if (event.hasField("when")
        && "After GC".equals(event.getString("when"))
        && event.hasField("edenSpace.used")
        && event.hasField("fromSpace.used")
        && event.hasField("oldObjectSpace.used")) {
      lastGc =
          new Usage(
              event.getLong("edenSpace.used"),
              event.getLong("fromSpace.used"),
              event.getLong("oldObjectSpace.used"));
    }
  }

  @Override
  public void close() {
    observable.close();
  }

  private record Usage(long eden, long survivor, long old) {}
}

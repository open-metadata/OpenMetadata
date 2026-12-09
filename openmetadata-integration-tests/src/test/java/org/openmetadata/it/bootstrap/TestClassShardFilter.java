/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.PostDiscoveryFilter;

/**
 * Runs one shard of a lane's test classes, so a lane can be spread over several runners, each
 * with its own server, database and search engine
 * (ADR:2026-12-09-integration-lanes-shard-by-test-class).
 *
 * <p>{@code integrationTests.shard} names the shard as {@code index/count}, counted from 1, and
 * {@code integrationTests.lane} the lane whose recorded class durations
 * ({@code it-lane-durations/<lane>.properties}) weight the split. Without a shard every class runs.
 */
public final class TestClassShardFilter implements PostDiscoveryFilter {
  static final String SHARD_PROPERTY = "integrationTests.shard";
  static final String LANE_PROPERTY = "integrationTests.lane";
  private static final String DURATIONS_RESOURCE = "it-lane-durations/%s.properties";

  private final Optional<ShardAssignment> assignment;

  public TestClassShardFilter() {
    this(
        Shard.parse(System.getProperty(SHARD_PROPERTY, ""))
            .map(
                shard ->
                    new ShardAssignment(
                        shard, recordedDurations(System.getProperty(LANE_PROPERTY, "")))));
  }

  TestClassShardFilter(Optional<ShardAssignment> assignment) {
    this.assignment = assignment;
  }

  @Override
  public FilterResult apply(TestDescriptor descriptor) {
    final Optional<Class<?>> testClass = testClassOf(descriptor.getSource().orElse(null));
    final boolean included =
        assignment.isEmpty()
            || testClass.isEmpty()
            || assignment.get().owns(outermost(testClass.get()).getName());
    return FilterResult.includedIf(included, () -> "in this shard", () -> "other shard");
  }

  /** One shard of {@code count}, its {@code index} counted from 1. */
  record Shard(int index, int count) {
    Shard {
      if (count < 1 || index < 1 || index > count) {
        throw new IllegalArgumentException(
            "%s must be index/count with 1 <= index <= count, got %d/%d"
                .formatted(SHARD_PROPERTY, index, count));
      }
    }

    static Optional<Shard> parse(String value) {
      Optional<Shard> parsed = Optional.empty();
      if (!value.isBlank()) {
        final String[] parts = value.trim().split("/", -1);
        if (parts.length != 2) {
          throw new IllegalArgumentException(
              "%s must be index/count, got '%s'".formatted(SHARD_PROPERTY, value));
        }
        parsed =
            Optional.of(
                new Shard(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())));
      }
      return parsed;
    }
  }

  /**
   * Which classes one shard runs. Classes with a recorded duration are packed longest first onto
   * the least-loaded shard, so every shard carries about the same time; a class with no record
   * goes to the shard its mixed name hash picks. The assignment depends only on the durations and
   * the class names, so every shard computes the same one and each class runs exactly once.
   */
  static final class ShardAssignment {
    private final Shard shard;
    private final Map<String, Integer> packed;

    ShardAssignment(Shard shard, Map<String, Long> durations) {
      this.shard = shard;
      this.packed = packLongestFirst(durations, shard.count());
    }

    boolean owns(String className) {
      final int owner =
          packed.getOrDefault(className, Math.floorMod(mix(className.hashCode()), shard.count()));
      return owner == shard.index() - 1;
    }

    private static Map<String, Integer> packLongestFirst(Map<String, Long> durations, int count) {
      final List<Map.Entry<String, Long>> longestFirst =
          durations.entrySet().stream()
              .sorted(
                  Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                      .thenComparing(Map.Entry.comparingByKey()))
              .toList();
      final long[] loads = new long[count];
      final Map<String, Integer> owners = new HashMap<>();
      for (Map.Entry<String, Long> entry : longestFirst) {
        final int lightest = lightest(loads);
        loads[lightest] += entry.getValue();
        owners.put(entry.getKey(), lightest);
      }
      return owners;
    }

    private static int lightest(long[] loads) {
      int lightest = 0;
      for (int candidate = 1; candidate < loads.length; candidate++) {
        if (loads[candidate] < loads[lightest]) {
          lightest = candidate;
        }
      }
      return lightest;
    }

    // String.hashCode's low bits follow the characters' parity, which clusters names that share a
    // suffix such as "ResourceIT"; MurmurHash3's finalizer spreads them over every bit.
    static int mix(int hash) {
      int mixed = hash ^ (hash >>> 16);
      mixed *= 0x85ebca6b;
      mixed ^= mixed >>> 13;
      mixed *= 0xc2b2ae35;
      return mixed ^ (mixed >>> 16);
    }
  }

  /** The recorded class durations of {@code lane}, empty for a lane with none recorded. */
  static Map<String, Long> recordedDurations(String lane) {
    final Map<String, Long> durations = new HashMap<>();
    if (!lane.isBlank()) {
      try (InputStream in =
          TestClassShardFilter.class
              .getClassLoader()
              .getResourceAsStream(DURATIONS_RESOURCE.formatted(lane))) {
        if (in != null) {
          final Properties recorded = new Properties();
          recorded.load(in);
          recorded
              .stringPropertyNames()
              .forEach(name -> durations.put(name, Long.parseLong(recorded.getProperty(name))));
        }
      } catch (IOException e) {
        throw new UncheckedIOException(
            "Could not read the durations of lane %s".formatted(lane), e);
      }
    }
    return durations;
  }

  private static Class<?> outermost(Class<?> testClass) {
    Class<?> outer = testClass;
    while (outer.getEnclosingClass() != null) {
      outer = outer.getEnclosingClass();
    }
    return outer;
  }

  // TestSource is an open interface; class and method sources are the two shapes that name a test
  // class, and engine roots or file sources name none.
  private static Optional<Class<?>> testClassOf(TestSource source) {
    Optional<Class<?>> testClass = Optional.empty();
    if (source instanceof ClassSource classSource) {
      testClass = Optional.of(classSource.getJavaClass());
    } else if (source instanceof MethodSource methodSource) {
      testClass = Optional.of(methodSource.getJavaClass());
    }
    return testClass;
  }
}

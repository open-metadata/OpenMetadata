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

import java.util.Optional;
import org.junit.platform.engine.FilterResult;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.PostDiscoveryFilter;

/**
 * Runs one shard of a lane's test classes, so a lane can be spread over several runners, each
 * with its own server, database and search engine (ADR:2026-12-09-integration-lanes-shard-by-test-class).
 *
 * <p>{@code integrationTests.shard} names the shard as {@code index/count}, counted from 1. A class
 * belongs to the shard its fully qualified name hashes to, so every class lands in exactly one
 * shard with no list to keep, and a class stays in the same shard from run to run. Nested classes
 * go with their outermost class. Without the property every class runs.
 */
public final class TestClassShardFilter implements PostDiscoveryFilter {
  static final String SHARD_PROPERTY = "integrationTests.shard";

  private final Optional<Shard> shard;

  public TestClassShardFilter() {
    this(Shard.parse(System.getProperty(SHARD_PROPERTY, "")));
  }

  TestClassShardFilter(Optional<Shard> shard) {
    this.shard = shard;
  }

  @Override
  public FilterResult apply(TestDescriptor descriptor) {
    final Optional<Class<?>> testClass = testClassOf(descriptor.getSource().orElse(null));
    final boolean included =
        shard.isEmpty() || testClass.isEmpty() || shard.get().owns(outermost(testClass.get()));
    return FilterResult.includedIf(
        included, () -> "in shard " + shard.map(Shard::label).orElse("all"), () -> "other shard");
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

    // String.hashCode is defined by the Java language specification, so the assignment is the
    // same on every JVM and every run.
    boolean owns(Class<?> testClass) {
      return Math.floorMod(testClass.getName().hashCode(), count) == index - 1;
    }

    String label() {
      return index + "/" + count;
    }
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

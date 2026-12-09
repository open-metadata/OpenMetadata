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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.openmetadata.it.bootstrap.TestClassShardFilter.Shard;
import org.openmetadata.it.bootstrap.TestClassShardFilter.ShardAssignment;

class TestClassShardFilterTest {
  private static final List<Class<?>> CLASSES =
      List.of(
          String.class,
          Integer.class,
          List.class,
          Optional.class,
          TestClassShardFilter.class,
          TestClassShardFilterTest.class,
          Inner.class,
          Thread.class,
          Runtime.class,
          Math.class);

  private static final Map<String, Long> SOME_RECORDED =
      Map.of(String.class.getName(), 300L, Thread.class.getName(), 120L, Math.class.getName(), 5L);

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void everyClassRunsInExactlyOneShard(boolean someRecorded) {
    final Map<String, Long> durations = someRecorded ? SOME_RECORDED : Map.of();
    for (Class<?> testClass : CLASSES) {
      final long owners =
          IntStream.rangeClosed(1, 3)
              .filter(
                  index -> isIncluded(new Shard(index, 3), durations, classDescriptor(testClass)))
              .count();
      assertEquals(1, owners, testClass.getName());
    }
  }

  @Test
  void recordedClassesArePackedLongestFirstOntoTheLightestShard() {
    final Map<String, Long> durations = Map.of("A", 10L, "B", 9L, "C", 5L, "D", 4L, "E", 1L);
    final ShardAssignment first = new ShardAssignment(new Shard(1, 2), durations);
    final ShardAssignment second = new ShardAssignment(new Shard(2, 2), durations);

    assertEquals(
        List.of("A", "D", "E"), durations.keySet().stream().sorted().filter(first::owns).toList());
    assertEquals(
        List.of("B", "C"), durations.keySet().stream().sorted().filter(second::owns).toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"parallel", "global-state"})
  void theRecordedLanesSplitIntoShardsOfAboutTheSameTime(String lane) {
    final Map<String, Long> durations = TestClassShardFilter.recordedDurations(lane);
    final List<Long> loads =
        IntStream.rangeClosed(1, 3)
            .mapToObj(index -> new ShardAssignment(new Shard(index, 3), durations))
            .map(
                assignment ->
                    durations.entrySet().stream()
                        .filter(entry -> assignment.owns(entry.getKey()))
                        .mapToLong(Map.Entry::getValue)
                        .sum())
            .toList();
    final long longestClass = Collections.max(durations.values());
    final long fairShare = durations.values().stream().mapToLong(Long::longValue).sum() / 3;

    assertTrue(
        Collections.max(loads) <= Math.max(fairShare, longestClass) + longestClass / 2,
        "%s loads %s, fair share %d".formatted(lane, loads, fairShare));
  }

  @Test
  void aLaneWithNoRecordIsShardedByNameAlone() {
    assertTrue(TestClassShardFilter.recordedDurations("").isEmpty());
    assertTrue(TestClassShardFilter.recordedDurations("no-such-lane").isEmpty());
    assertTrue(
        TestClassShardFilter.recordedDurations("parallel")
            .containsKey("org.openmetadata.it.tests.LineageColumnMatrixIT"));
  }

  @Test
  void aNestedClassAndItsMethodsRunInTheShardOfTheOutermostClass() throws NoSuchMethodException {
    for (int index = 1; index <= 3; index++) {
      final Shard shard = new Shard(index, 3);
      final boolean outer =
          isIncluded(shard, Map.of(), classDescriptor(TestClassShardFilterTest.class));
      assertEquals(outer, isIncluded(shard, Map.of(), classDescriptor(Inner.class)));
      assertEquals(
          outer,
          isIncluded(
              shard, Map.of(), methodDescriptor(Inner.class.getDeclaredMethod("aTestOfTheNest"))));
    }
  }

  @Test
  void withoutAShardEveryClassAndTheEngineRootRun() {
    final TestClassShardFilter filter = new TestClassShardFilter(Optional.empty());
    CLASSES.forEach(testClass -> assertTrue(filter.apply(classDescriptor(testClass)).included()));
    final TestDescriptor root = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "engine");
    assertTrue(isIncluded(new Shard(2, 2), Map.of(), root));
  }

  @Test
  void aBlankPropertyMeansNoShard() {
    assertTrue(Shard.parse("").isEmpty());
    assertTrue(Shard.parse("  ").isEmpty());
    assertEquals(Optional.of(new Shard(2, 3)), Shard.parse(" 2 / 3 "));
  }

  @ParameterizedTest
  @ValueSource(strings = {"3", "0/2", "3/2", "1/0", "a/2", "1/2/3"})
  void aMalformedShardFailsTheRunInsteadOfRunningEverything(String value) {
    assertThrows(IllegalArgumentException.class, () -> Shard.parse(value));
  }

  private static boolean isIncluded(
      Shard shard, Map<String, Long> durations, TestDescriptor descriptor) {
    return new TestClassShardFilter(Optional.of(new ShardAssignment(shard, durations)))
        .apply(descriptor)
        .included();
  }

  private static TestDescriptor classDescriptor(Class<?> testClass) {
    return new SourcedDescriptor(testClass.getName(), ClassSource.from(testClass));
  }

  private static TestDescriptor methodDescriptor(Method method) {
    return new SourcedDescriptor(method.toString(), MethodSource.from(method));
  }

  private static final class SourcedDescriptor extends AbstractTestDescriptor {
    SourcedDescriptor(String name, TestSource source) {
      super(UniqueId.root("test", name), name, source);
    }

    @Override
    public Type getType() {
      return Type.TEST;
    }
  }

  /** Stands in for a {@code @Nested} test class: only its enclosing class matters here. */
  static final class Inner {
    void aTestOfTheNest() {
      // The filter reads only the method's declaring class.
    }
  }
}

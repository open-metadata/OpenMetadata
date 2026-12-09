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
import java.util.List;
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

  @Test
  void everyClassRunsInExactlyOneShard() {
    for (Class<?> testClass : CLASSES) {
      final long owners =
          IntStream.rangeClosed(1, 3)
              .filter(index -> isIncluded(new Shard(index, 3), classDescriptor(testClass)))
              .count();
      assertEquals(1, owners, testClass.getName());
    }
  }

  @Test
  void aNestedClassAndItsMethodsRunInTheShardOfTheOutermostClass() throws NoSuchMethodException {
    for (int index = 1; index <= 3; index++) {
      final Shard shard = new Shard(index, 3);
      final boolean outer = isIncluded(shard, classDescriptor(TestClassShardFilterTest.class));
      assertEquals(outer, isIncluded(shard, classDescriptor(Inner.class)));
      assertEquals(
          outer,
          isIncluded(shard, methodDescriptor(Inner.class.getDeclaredMethod("aTestOfTheNest"))));
    }
  }

  @Test
  void withoutAShardEveryClassAndTheEngineRootRun() {
    final TestClassShardFilter filter = new TestClassShardFilter(Optional.empty());
    CLASSES.forEach(testClass -> assertTrue(filter.apply(classDescriptor(testClass)).included()));
    final TestDescriptor root = new EngineDescriptor(UniqueId.forEngine("junit-jupiter"), "engine");
    assertTrue(new TestClassShardFilter(Shard.parse("2/2")).apply(root).included());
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

  private static boolean isIncluded(Shard shard, TestDescriptor descriptor) {
    return new TestClassShardFilter(Optional.of(shard)).apply(descriptor).included();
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

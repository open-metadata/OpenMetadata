/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.architecture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.micrometer.core.instrument.Metrics;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.mockito.Mockito;

class TestGuardrailSupportTest {
  private static final String OWNER = TestGuardrailSupportTest.class.getName();

  @Test
  void cleanClassTriggersNoGuardrails() {
    final JavaClasses clean = new ClassFileImporter().importClasses(CleanFixtureTest.class);
    assertEquals(Set.of(), TestGuardrailSupport.classesCallingSleep(clean, "Test", Set.of()));
    assertEquals(Set.of(), TestGuardrailSupport.classesUsingGlobalMetrics(clean, "Test", Set.of()));
    assertEquals(Set.of(), TestGuardrailSupport.classesCallingMockStatic(clean, "Test", Set.of()));
    assertEquals(
        Set.of(), TestGuardrailSupport.classesWithConcurrencyLocks(clean, "Test", Set.of()));
    assertEquals(Set.of(), TestGuardrailSupport.classesWithTestOrdering(clean, "Test", Set.of()));
    assertEquals(
        Set.of(), TestGuardrailSupport.classesWithMutableStaticFields(clean, "Test", Set.of()));
  }

  @Test
  void sameThreadExecutionAnnotationIsDetectedAsConcurrencyLock() {
    final JavaClasses sameThread =
        new ClassFileImporter().importClasses(SameThreadFixtureTest.class);
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(sameThread, "Test", Set.of()));
    assertEquals(Set.of(), TestGuardrailSupport.classesCallingSleep(sameThread, "Test", Set.of()));
  }

  @Test
  void detectsSleepMetricsMockStaticLocksOrderingAndMutableStaticFields() {
    final JavaClasses violating = new ClassFileImporter().importClasses(ViolatingFixtureTest.class);
    assertEquals(
        Set.of(OWNER), TestGuardrailSupport.classesCallingSleep(violating, "Test", Set.of()));
    assertEquals(
        Set.of(OWNER), TestGuardrailSupport.classesUsingGlobalMetrics(violating, "Test", Set.of()));
    assertEquals(
        Set.of(OWNER), TestGuardrailSupport.classesCallingMockStatic(violating, "Test", Set.of()));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(violating, "Test", Set.of()));
    assertEquals(
        Set.of(OWNER), TestGuardrailSupport.classesWithTestOrdering(violating, "Test", Set.of()));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithMutableStaticFields(violating, "Test", Set.of()));
  }

  @Test
  void assertNoNewViolationsBlocksUnbaselinedClassAndAllowsBaselinedClass() {
    final AssertionError failure =
        assertThrows(
            AssertionError.class,
            () ->
                TestGuardrailSupport.assertNoNewViolations(
                    "no_thread_sleep", Set.of(OWNER), Map.of(), "Use Awaitility."));
    assertTrue(failure.getMessage().contains(OWNER));
    assertTrue(failure.getMessage().contains("Use Awaitility."));
    assertDoesNotThrow(
        () ->
            TestGuardrailSupport.assertNoNewViolations(
                "no_thread_sleep",
                Set.of(OWNER),
                Map.of("no_thread_sleep", Set.of(OWNER)),
                "Use Awaitility."));
  }

  static class CleanFixtureTest {
    private static final String CONSTANT = "ok";

    String ok() {
      return CONSTANT;
    }
  }

  @Execution(ExecutionMode.SAME_THREAD)
  static class SameThreadFixtureTest {}

  @Isolated
  @TestMethodOrder(MethodOrderer.OrderAnnotation.class)
  static class ViolatingFixtureTest {
    private static int mutableCounter;

    @Order(1)
    void trigger() throws InterruptedException {
      mutableCounter++;
      Thread.sleep(1);
      Metrics.globalRegistry.getMeters();
      Mockito.mockStatic(Object.class).close();
    }
  }
}

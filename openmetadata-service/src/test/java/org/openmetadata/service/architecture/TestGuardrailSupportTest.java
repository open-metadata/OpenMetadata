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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.micrometer.core.instrument.Metrics;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.ResourceLocks;
import org.junit.jupiter.api.parallel.Resources;
import org.mockito.Mockito;

class TestGuardrailSupportTest {
  private static final String OWNER = TestGuardrailSupportTest.class.getName();
  private static final String NAMED_RESOURCE = "namedSharedResource";

  @Test
  void matchesAllSurefireAndFailsafeRunnableTestNames() {
    assertTrue(TestGuardrailSupport.SERVICE_TEST_NAME.test("ExampleTest"));
    assertTrue(TestGuardrailSupport.SERVICE_TEST_NAME.test("ExampleTests"));
    assertTrue(TestGuardrailSupport.SERVICE_TEST_NAME.test("ExampleTestCase"));
    assertTrue(TestGuardrailSupport.SERVICE_TEST_NAME.test("TestExample"));
    assertFalse(TestGuardrailSupport.SERVICE_TEST_NAME.test("HelperFixture"));
    assertTrue(TestGuardrailSupport.IT_TEST_NAME.test("ExampleIT"));
    assertTrue(TestGuardrailSupport.IT_TEST_NAME.test("ExampleITCase"));
    assertTrue(TestGuardrailSupport.IT_TEST_NAME.test("ITExample"));
    assertFalse(TestGuardrailSupport.IT_TEST_NAME.test("ExampleTest"));
  }

  @Test
  void cleanClassTriggersNoGuardrails() {
    final JavaClasses clean = new ClassFileImporter().importClasses(CleanFixtureTest.class);
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesCallingSleep(
            clean, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesUsingGlobalMetrics(
            clean, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesCallingMockStatic(
            clean, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            clean, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesWithTestOrdering(
            clean, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesWithMutableStaticFields(
            clean, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
  }

  @Test
  void aLockOnANamedSharedResourceIsAllowedAndAnyOtherLockIsNot() {
    final JavaClasses locks =
        new ClassFileImporter()
            .importClasses(
                NamedLockFixtureTest.class,
                UnnamedLockFixtureTest.class,
                GlobalLockFixtureTest.class);
    final Set<String> named = Set.of(NAMED_RESOURCE);

    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            new ClassFileImporter().importClasses(UnnamedLockFixtureTest.class),
            TestGuardrailSupport.SERVICE_TEST_NAME,
            Set.of(),
            named));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            new ClassFileImporter().importClasses(NamedLockFixtureTest.class),
            TestGuardrailSupport.SERVICE_TEST_NAME,
            Set.of(),
            named));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            new ClassFileImporter().importClasses(GlobalLockFixtureTest.class),
            TestGuardrailSupport.SERVICE_TEST_NAME,
            Set.of(),
            named));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            locks, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()),
        "without named resources every lock counts");
  }

  @Test
  void sameThreadExecutionAnnotationIsDetectedAsConcurrencyLock() {
    final JavaClasses sameThread =
        new ClassFileImporter().importClasses(SameThreadFixtureTest.class);
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            sameThread, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(),
        TestGuardrailSupport.classesCallingSleep(
            sameThread, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
  }

  @Test
  void detectsSleepMetricsMockStaticLocksOrderingAndMutableStaticFields() {
    final JavaClasses violating = new ClassFileImporter().importClasses(ViolatingFixtureTest.class);
    final SortedSet<String> sleeps =
        TestGuardrailSupport.classesCallingSleep(
            violating, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of());
    assertEquals(Set.of(OWNER), sleeps);
    assertThrows(UnsupportedOperationException.class, () -> sleeps.add("other"));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesUsingGlobalMetrics(
            violating, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesCallingMockStatic(
            violating, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithConcurrencyLocks(
            violating, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithTestOrdering(
            violating, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
    assertEquals(
        Set.of(OWNER),
        TestGuardrailSupport.classesWithMutableStaticFields(
            violating, TestGuardrailSupport.SERVICE_TEST_NAME, Set.of()));
  }

  @Test
  void loadBaselineReturnsUnmodifiableCollectionsAndFailsWhenMissing() {
    final Map<String, Set<String>> baseline =
        TestGuardrailSupport.loadBaseline(
            TestGuardrailSupportTest.class, "test-guardrails/service-test-baseline.json");
    assertThrows(UnsupportedOperationException.class, () -> baseline.put("x", Set.of()));
    final Set<String> firstEntries = baseline.values().iterator().next();
    assertThrows(UnsupportedOperationException.class, () -> firstEntries.add("x"));

    final IllegalStateException missing =
        assertThrows(
            IllegalStateException.class,
            () ->
                TestGuardrailSupport.loadBaseline(
                    TestGuardrailSupportTest.class, "test-guardrails/does-not-exist.json"));
    assertTrue(missing.getMessage().contains("test-guardrails/does-not-exist.json"));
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

  @ResourceLock(value = NAMED_RESOURCE, mode = ResourceAccessMode.READ)
  static class NamedLockFixtureTest {}

  @ResourceLock("unnamed")
  static class UnnamedLockFixtureTest {}

  @ResourceLocks({@ResourceLock(NAMED_RESOURCE), @ResourceLock(Resources.GLOBAL)})
  static class GlobalLockFixtureTest {}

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

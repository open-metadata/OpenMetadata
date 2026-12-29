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

import com.tngtech.archunit.core.domain.JavaClasses;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Enforces non-flaky, parallel-safe guardrails on {@code openmetadata-service} unit tests using a
 * frozen baseline that can only shrink
 * (ADR:2026-12-20-java-test-guardrails-freeze-legacy-debt).
 */
class ServiceTestArchitectureTest {
  private static final String BASELINE_RESOURCE = "test-guardrails/service-test-baseline.json";
  private static final Predicate<String> TEST_NAMES = TestGuardrailSupport.SERVICE_TEST_NAME;
  private static final Set<String> EXCLUDED =
      Set.of(
          ServiceTestArchitectureTest.class.getName(),
          TestGuardrailSupport.class.getName(),
          TestGuardrailSupportTest.class.getName());
  private static final JavaClasses CLASSES =
      TestGuardrailSupport.importModuleTestClasses(ServiceTestArchitectureTest.class);
  private static final Map<String, Set<String>> BASELINE =
      TestGuardrailSupport.loadBaseline(ServiceTestArchitectureTest.class, BASELINE_RESOURCE);

  @BeforeAll
  static void updateBaselineIfRequested() {
    final String output = System.getProperty("testGuardrails.updateServiceBaseline");
    if (output != null && !output.isBlank()) {
      TestGuardrailSupport.writeBaseline(Paths.get(output), collectCurrentRules());
    }
  }

  private static Map<String, SortedSet<String>> collectCurrentRules() {
    final Map<String, SortedSet<String>> current = new LinkedHashMap<>();
    collectRuntimeRules(current);
    collectConcurrencyRules(current);
    return current;
  }

  private static void collectRuntimeRules(final Map<String, SortedSet<String>> current) {
    current.put(
        "no_thread_sleep", TestGuardrailSupport.classesCallingSleep(CLASSES, TEST_NAMES, EXCLUDED));
    current.put(
        "no_global_metrics_registry",
        TestGuardrailSupport.classesUsingGlobalMetrics(CLASSES, TEST_NAMES, EXCLUDED));
    current.put(
        "no_mock_static",
        TestGuardrailSupport.classesCallingMockStatic(CLASSES, TEST_NAMES, EXCLUDED));
  }

  private static void collectConcurrencyRules(final Map<String, SortedSet<String>> current) {
    current.put(
        "no_isolated_lock",
        TestGuardrailSupport.classesWithConcurrencyLocks(CLASSES, TEST_NAMES, EXCLUDED));
    current.put(
        "no_test_ordering",
        TestGuardrailSupport.classesWithTestOrdering(CLASSES, TEST_NAMES, EXCLUDED));
    current.put(
        "no_mutable_static_fields",
        TestGuardrailSupport.classesWithMutableStaticFields(CLASSES, TEST_NAMES, EXCLUDED));
  }

  @Test
  void unitTestsDoNotSleep() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_thread_sleep",
        TestGuardrailSupport.classesCallingSleep(CLASSES, TEST_NAMES, EXCLUDED),
        BASELINE,
        "Use deterministic synchronization or Awaitility (pollDelay ZERO) instead of Thread.sleep / TimeUnit.sleep.");
  }

  @Test
  void unitTestsDoNotTouchGlobalMetricsRegistry() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_global_metrics_registry",
        TestGuardrailSupport.classesUsingGlobalMetrics(CLASSES, TEST_NAMES, EXCLUDED),
        BASELINE,
        "Inject a local SimpleMeterRegistry instead of mutating or reading Metrics.globalRegistry.");
  }

  @Test
  void unitTestsDoNotIntroduceMockStatic() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_mock_static",
        TestGuardrailSupport.classesCallingMockStatic(CLASSES, TEST_NAMES, EXCLUDED),
        BASELINE,
        "Prefer constructor injection or fakes over Mockito.mockStatic.");
  }

  @Test
  void unitTestsDoNotAddConcurrencyLocks() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_isolated_lock",
        TestGuardrailSupport.classesWithConcurrencyLocks(CLASSES, TEST_NAMES, EXCLUDED),
        BASELINE,
        "Keep unit tests stateless and parallel-safe instead of adding @Isolated, @ResourceLock, or @Execution(SAME_THREAD).");
  }

  @Test
  void unitTestsDoNotAddTestOrdering() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_test_ordering",
        TestGuardrailSupport.classesWithTestOrdering(CLASSES, TEST_NAMES, EXCLUDED),
        BASELINE,
        "Each test method must be independent without @TestMethodOrder or @Order.");
  }

  @Test
  void unitTestsDoNotAddMutableStaticFields() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_mutable_static_fields",
        TestGuardrailSupport.classesWithMutableStaticFields(CLASSES, TEST_NAMES, EXCLUDED),
        BASELINE,
        "Use instance fields or immutable static final constants instead of mutable static fields.");
  }
}

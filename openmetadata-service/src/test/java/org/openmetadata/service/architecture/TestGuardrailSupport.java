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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Bytecode-backed guardrail helpers shared by {@code openmetadata-service} and {@code
 * openmetadata-integration-tests} architecture tests
 * (ADR:2026-12-20-java-test-guardrails-freeze-legacy-debt).
 */
public final class TestGuardrailSupport {
  /** Matches Maven Surefire's default runnable test class naming patterns. */
  public static final Predicate<String> SERVICE_TEST_NAME =
      name ->
          name.startsWith("Test")
              || name.endsWith("Test")
              || name.endsWith("Tests")
              || name.endsWith("TestCase");

  /** Matches Maven Failsafe's default runnable integration test class naming patterns. */
  public static final Predicate<String> IT_TEST_NAME =
      name -> name.startsWith("IT") || name.endsWith("IT") || name.endsWith("ITCase");

  private static final ObjectMapper MAPPER =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
  private static final String ISOLATED_ANNOTATION = "org.junit.jupiter.api.parallel.Isolated";
  private static final String RESOURCE_LOCK_ANNOTATION =
      "org.junit.jupiter.api.parallel.ResourceLock";
  private static final String RESOURCE_LOCKS_ANNOTATION =
      "org.junit.jupiter.api.parallel.ResourceLocks";
  private static final String EXECUTION_ANNOTATION = "org.junit.jupiter.api.parallel.Execution";
  private static final String TEST_METHOD_ORDER_ANNOTATION =
      "org.junit.jupiter.api.TestMethodOrder";
  private static final String ORDER_ANNOTATION = "org.junit.jupiter.api.Order";
  private static final String SAME_THREAD_MODE = "SAME_THREAD";
  private static final String THREAD_CLASS = "java.lang.Thread";
  private static final String TIME_UNIT_CLASS = "java.util.concurrent.TimeUnit";
  private static final String METRICS_CLASS = "io.micrometer.core.instrument.Metrics";
  private static final String MOCKITO_CLASS = "org.mockito.Mockito";
  private static final String SLEEP_METHOD = "sleep";
  private static final String MOCK_STATIC_METHOD = "mockStatic";
  private static final String SYNTHETIC_MARKER = "$";
  private static final String RULES_KEY = "rules";
  private static final String VALUE_ATTRIBUTE = "value";

  private TestGuardrailSupport() {}

  public static JavaClasses importModuleTestClasses(final Class<?> anchor) {
    try {
      final Path testClassesDir =
          Paths.get(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
      return new ClassFileImporter().importPath(testClassesDir);
    } catch (final URISyntaxException ex) {
      throw new IllegalStateException("Failed to locate test-classes for " + anchor.getName(), ex);
    }
  }

  public static Map<String, Set<String>> loadBaseline(
      final Class<?> anchor, final String resourcePath) {
    final Map<String, Set<String>> baseline = new LinkedHashMap<>();
    try (InputStream stream = anchor.getClassLoader().getResourceAsStream(resourcePath)) {
      if (stream == null) {
        throw new IllegalStateException(
            "Missing required test guardrail baseline resource: " + resourcePath);
      }
      final Map<String, Map<String, List<String>>> root =
          MAPPER.readValue(stream, new TypeReference<>() {});
      final Map<String, List<String>> rules = root.getOrDefault(RULES_KEY, Map.of());
      rules.forEach(
          (rule, entries) ->
              baseline.put(rule, Collections.unmodifiableSortedSet(new TreeSet<>(entries))));
    } catch (final IOException ex) {
      throw new IllegalStateException("Failed to read baseline resource " + resourcePath, ex);
    }
    return Collections.unmodifiableMap(baseline);
  }

  public static void writeBaseline(
      final Path outputPath, final Map<String, SortedSet<String>> rules) {
    try {
      Files.createDirectories(outputPath.getParent());
      final Map<String, Object> root = new LinkedHashMap<>();
      root.put(RULES_KEY, new TreeMap<>(rules));
      Files.writeString(outputPath, MAPPER.writeValueAsString(root) + "\n");
    } catch (final IOException ex) {
      throw new IllegalStateException("Failed to write baseline file " + outputPath, ex);
    }
  }

  public static void assertNoNewViolations(
      final String ruleName,
      final Set<String> actual,
      final Map<String, Set<String>> baseline,
      final String remediation) {
    final Set<String> allowed = baseline.getOrDefault(ruleName, Set.of());
    final SortedSet<String> added = new TreeSet<>(actual);
    added.removeAll(allowed);
    if (!added.isEmpty()) {
      throw new AssertionError(
          String.format(
              "Test guardrail '%s' failed for %d class(es) not in baseline:%n  - %s%nRemediation: %s",
              ruleName, added.size(), String.join("\n  - ", added), remediation));
    }
  }

  public static SortedSet<String> classesCallingSleep(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return collectMatching(classes, nameMatcher, excludedClasses, TestGuardrailSupport::callsSleep);
  }

  public static SortedSet<String> classesUsingGlobalMetrics(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return collectMatching(
        classes, nameMatcher, excludedClasses, TestGuardrailSupport::usesGlobalMetrics);
  }

  public static SortedSet<String> classesCallingMockStatic(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return collectMatching(
        classes, nameMatcher, excludedClasses, TestGuardrailSupport::callsMockStatic);
  }

  public static SortedSet<String> classesWithConcurrencyLocks(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return classesWithConcurrencyLocks(classes, nameMatcher, excludedClasses, Set.of());
  }

  /**
   * Classes holding {@code @Isolated}, {@code @Execution(SAME_THREAD)} or a {@code @ResourceLock}
   * whose key is not one of {@code namedResources}. A lock on a named shared resource blocks only
   * the classes that share it, so it is allowed; a class that must run alone moves to a lane.
   */
  public static SortedSet<String> classesWithConcurrencyLocks(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses,
      final Set<String> namedResources) {
    return collectMatching(
        classes,
        nameMatcher,
        excludedClasses,
        javaClass -> hasConcurrencyLockAnnotation(javaClass, namedResources));
  }

  public static SortedSet<String> classesWithTestOrdering(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return collectMatching(
        classes, nameMatcher, excludedClasses, TestGuardrailSupport::hasOrderingAnnotation);
  }

  public static SortedSet<String> classesWithMutableStaticFields(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return collectMatching(
        classes, nameMatcher, excludedClasses, TestGuardrailSupport::hasMutableStaticField);
  }

  public static SortedSet<String> classesDependingOn(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses,
      final String targetClassName) {
    return collectMatching(
        classes,
        nameMatcher,
        excludedClasses,
        javaClass -> dependsOnClass(javaClass, targetClassName));
  }

  public static SortedSet<String> classesExtending(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses,
      final String superClassName) {
    return collectMatching(
        classes,
        nameMatcher,
        excludedClasses,
        javaClass ->
            !javaClass.getName().equals(superClassName)
                && javaClass.isAssignableTo(superClassName));
  }

  public static SortedSet<String> classesInPackage(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses,
      final String packagePrefix) {
    return collectMatching(
        classes,
        nameMatcher,
        excludedClasses,
        javaClass -> {
          final String pkg = topLevelClass(javaClass).getPackageName();
          return pkg.equals(packagePrefix) || pkg.startsWith(packagePrefix + ".");
        });
  }

  public static SortedSet<String> collectMatching(
      final JavaClasses classes,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses,
      final Predicate<JavaClass> predicate) {
    final SortedSet<String> matched = new TreeSet<>();
    for (final JavaClass javaClass : classes) {
      final JavaClass topLevel = topLevelClass(javaClass);
      if (matchesTargetTest(topLevel, nameMatcher, excludedClasses) && predicate.test(javaClass)) {
        matched.add(topLevel.getName());
      }
    }
    return Collections.unmodifiableSortedSet(matched);
  }

  public static JavaClass topLevelClass(final JavaClass javaClass) {
    JavaClass current = javaClass;
    while (current.getEnclosingClass().isPresent()) {
      current = current.getEnclosingClass().get();
    }
    return current;
  }

  public static boolean isAnnotatedWithIsolated(final JavaClass javaClass) {
    return hasAnnotationNamed(javaClass.getAnnotations(), ISOLATED_ANNOTATION);
  }

  private static boolean matchesTargetTest(
      final JavaClass topLevel,
      final Predicate<String> nameMatcher,
      final Set<String> excludedClasses) {
    return nameMatcher.test(topLevel.getSimpleName())
        && !excludedClasses.contains(topLevel.getName());
  }

  private static boolean callsSleep(final JavaClass javaClass) {
    return javaClass.getMethodCallsFromSelf().stream()
        .anyMatch(
            call ->
                SLEEP_METHOD.equals(call.getName())
                    && (THREAD_CLASS.equals(call.getTargetOwner().getName())
                        || TIME_UNIT_CLASS.equals(call.getTargetOwner().getName())));
  }

  private static boolean usesGlobalMetrics(final JavaClass javaClass) {
    final boolean callsMetrics =
        javaClass.getMethodCallsFromSelf().stream()
            .anyMatch(call -> METRICS_CLASS.equals(call.getTargetOwner().getName()));
    final boolean readsMetrics =
        javaClass.getFieldAccessesFromSelf().stream()
            .anyMatch(access -> METRICS_CLASS.equals(access.getTargetOwner().getName()));
    return callsMetrics || readsMetrics;
  }

  private static boolean callsMockStatic(final JavaClass javaClass) {
    return javaClass.getMethodCallsFromSelf().stream()
        .anyMatch(
            call ->
                MOCK_STATIC_METHOD.equals(call.getName())
                    && MOCKITO_CLASS.equals(call.getTargetOwner().getName()));
  }

  private static boolean hasConcurrencyLockAnnotation(
      final JavaClass javaClass, final Set<String> namedResources) {
    final boolean onClass = hasLockAnnotations(javaClass.getAnnotations(), namedResources);
    final boolean onMembers =
        javaClass.getMethods().stream()
            .anyMatch(method -> hasLockAnnotations(method.getAnnotations(), namedResources));
    return onClass || onMembers;
  }

  private static boolean hasLockAnnotations(
      final Set<? extends JavaAnnotation<?>> annotations, final Set<String> namedResources) {
    return hasAnnotationNamed(annotations, ISOLATED_ANNOTATION)
        || annotations.stream().anyMatch(annotation -> locksUnnamed(annotation, namedResources))
        || hasSameThreadExecution(annotations);
  }

  // A @ResourceLocks container holds its @ResourceLock entries as its value.
  private static boolean locksUnnamed(
      final JavaAnnotation<?> annotation, final Set<String> namedResources) {
    final String type = annotation.getRawType().getName();
    final Object value = annotation.get(VALUE_ATTRIBUTE).orElse("");
    return switch (type) {
      case RESOURCE_LOCK_ANNOTATION -> !namedResources.contains(String.valueOf(value));
      case RESOURCE_LOCKS_ANNOTATION -> Arrays.stream((Object[]) value)
          .anyMatch(lock -> locksUnnamed((JavaAnnotation<?>) lock, namedResources));
      default -> false;
    };
  }

  private static boolean hasOrderingAnnotation(final JavaClass javaClass) {
    final boolean onClass =
        hasAnnotationNamed(javaClass.getAnnotations(), TEST_METHOD_ORDER_ANNOTATION)
            || hasAnnotationNamed(javaClass.getAnnotations(), ORDER_ANNOTATION);
    final boolean onMembers =
        javaClass.getMethods().stream()
            .anyMatch(method -> hasAnnotationNamed(method.getAnnotations(), ORDER_ANNOTATION));
    return onClass || onMembers;
  }

  private static boolean hasMutableStaticField(final JavaClass javaClass) {
    return javaClass.getFields().stream().anyMatch(TestGuardrailSupport::isMutableStaticField);
  }

  private static boolean isMutableStaticField(final JavaField field) {
    final Set<JavaModifier> modifiers = field.getModifiers();
    return modifiers.contains(JavaModifier.STATIC)
        && !modifiers.contains(JavaModifier.FINAL)
        && !modifiers.contains(JavaModifier.SYNTHETIC)
        && !field.getName().contains(SYNTHETIC_MARKER);
  }

  private static boolean dependsOnClass(final JavaClass javaClass, final String targetClassName) {
    return javaClass.getDirectDependenciesFromSelf().stream()
        .anyMatch(dep -> targetClassName.equals(dep.getTargetClass().getName()));
  }

  private static boolean hasAnnotationNamed(
      final Set<? extends JavaAnnotation<?>> annotations, final String expectedType) {
    return annotations.stream()
        .anyMatch(annotation -> expectedType.equals(annotation.getRawType().getName()));
  }

  private static boolean hasSameThreadExecution(
      final Set<? extends JavaAnnotation<?>> annotations) {
    return annotations.stream()
        .filter(annotation -> EXECUTION_ANNOTATION.equals(annotation.getRawType().getName()))
        .anyMatch(
            annotation ->
                annotation
                    .get(VALUE_ATTRIBUTE)
                    .map(
                        value ->
                            value instanceof JavaEnumConstant enumConstant
                                ? SAME_THREAD_MODE.equals(enumConstant.name())
                                : String.valueOf(value).endsWith(SAME_THREAD_MODE))
                    .orElse(false));
  }
}

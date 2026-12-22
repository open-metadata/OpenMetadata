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

package org.openmetadata.it.architecture;

import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.service.architecture.TestGuardrailSupport;

/**
 * Enforces non-flaky, parallel-safe guardrails on {@code openmetadata-integration-tests} classes
 * using a frozen baseline that can only shrink
 * (ADR:2026-12-20-java-test-guardrails-freeze-legacy-debt).
 */
class IntegrationTestArchitectureTest {
  private static final String BASELINE_RESOURCE = "test-guardrails/it-test-baseline.json";
  private static final Predicate<String> IT_NAMES = TestGuardrailSupport.IT_TEST_NAME;
  private static final String SHARED_ENTITIES = "org.openmetadata.it.bootstrap.SharedEntities";
  private static final String BASE_ENTITY_IT = "org.openmetadata.it.tests.BaseEntityIT";
  private static final String SERVICE_PACKAGE = "org.openmetadata.service";
  private static final String RDF_AGENT_ENDPOINT = "/v1/rdf/sparql/agent";
  private static final String TAG_ANNOTATION = "org.junit.jupiter.api.Tag";
  private static final String TAGS_ANNOTATION = "org.junit.jupiter.api.Tags";
  private static final String VALUE_ATTRIBUTE = "value";
  private static final Set<String> RUNS_ALONE_WITH_RDF = Set.of(TestLane.RDF, TestLane.SERIAL);
  private static final String JAVA_EXTENSION = ".java";
  private static final String SHARED_RESOURCE_LOCKS_RULE = "shared_resource_locks";
  private static final String SERIAL_LANE_RULE = "serial_lane";
  private static final String SERVICE_INTERNALS_RULE = "no_service_internals";
  // Read from the source, not the bytecode: javac copies a constant such as Entity.TABLE into the
  // class that uses it. Entity's constants are allowed, by import or by full name; any other
  // reference to the server, or a call or method reference on Entity, is not. Matched on code with
  // comments and strings removed; check_java_test_guardrails.py applies the same three patterns.
  private static final Pattern SERVICE_REF =
      Pattern.compile("\\borg\\.openmetadata\\.service\\b(?!\\.Entity\\s*(?:;|\\.[A-Z]))");
  private static final Pattern ENTITY_IMPORT =
      Pattern.compile(
          "^\\s*import\\s+org\\.openmetadata\\.service\\.Entity\\s*;", Pattern.MULTILINE);
  private static final Pattern ENTITY_CALL =
      Pattern.compile("\\bEntity\\s*(?:\\.\\s*[a-z]\\w*\\s*\\(|::)");
  private static final String LINE_COMMENT = "//";
  private static final String BLOCK_COMMENT_OPEN = "/*";
  private static final String BLOCK_COMMENT_CLOSE = "*/";
  private static final String TEXT_BLOCK = "\"\"\"";
  private static final Set<String> EXCLUDED =
      Set.of(IntegrationTestArchitectureTest.class.getName());
  private static final JavaClasses CLASSES =
      TestGuardrailSupport.importModuleTestClasses(IntegrationTestArchitectureTest.class);
  private static final Map<String, Set<String>> BASELINE =
      TestGuardrailSupport.loadBaseline(IntegrationTestArchitectureTest.class, BASELINE_RESOURCE);

  @BeforeAll
  static void updateBaselineIfRequested() {
    final String output = System.getProperty("testGuardrails.updateItBaseline");
    if (output != null && !output.isBlank()) {
      TestGuardrailSupport.writeBaseline(Paths.get(output), collectCurrentRules());
    }
  }

  private static Map<String, SortedSet<String>> collectCurrentRules() {
    final Map<String, SortedSet<String>> current = new LinkedHashMap<>();
    collectConcurrencyRules(current);
    collectIsolationAndLayoutRules(current);
    return current;
  }

  private static void collectConcurrencyRules(final Map<String, SortedSet<String>> current) {
    current.put(
        "no_thread_sleep", TestGuardrailSupport.classesCallingSleep(CLASSES, IT_NAMES, EXCLUDED));
    current.put("no_isolated_lock", classesWithUnnamedLocks());
    current.put(SHARED_RESOURCE_LOCKS_RULE, sharedResourceLockNames());
    current.put(
        "no_test_ordering",
        TestGuardrailSupport.classesWithTestOrdering(CLASSES, IT_NAMES, EXCLUDED));
    current.put(
        "no_mutable_static_fields",
        TestGuardrailSupport.classesWithMutableStaticFields(CLASSES, IT_NAMES, EXCLUDED));
  }

  private static void collectIsolationAndLayoutRules(final Map<String, SortedSet<String>> current) {
    current.put(
        "no_shared_entities",
        TestGuardrailSupport.classesDependingOn(CLASSES, IT_NAMES, EXCLUDED, SHARED_ENTITIES));
    current.put(
        "no_new_base_entity_it",
        TestGuardrailSupport.classesExtending(CLASSES, IT_NAMES, EXCLUDED, BASE_ENTITY_IT));
    current.put(
        "no_it_in_service_package",
        TestGuardrailSupport.classesInPackage(CLASSES, IT_NAMES, EXCLUDED, SERVICE_PACKAGE));
    current.put(SERIAL_LANE_RULE, serialLaneClasses());
    current.put(
        SERVICE_INTERNALS_RULE,
        itSourcesMatching(IntegrationTestArchitectureTest::usesServiceInternals));
  }

  // A class fixed but left in the baseline would let its violation come back unnoticed.
  @Test
  void baselineListsOnlyCurrentViolations() {
    final Map<String, SortedSet<String>> current = collectCurrentRules();
    final SortedSet<String> stale = new TreeSet<>();
    BASELINE.forEach(
        (rule, entries) ->
            entries.stream()
                .filter(entry -> !current.getOrDefault(rule, new TreeSet<>()).contains(entry))
                .forEach(entry -> stale.add(rule + ": " + entry)));
    if (!stale.isEmpty()) {
      throw new AssertionError(
          "Baseline entries that no longer violate their rule; remove them from "
              + BASELINE_RESOURCE
              + ":\n  - "
              + String.join("\n  - ", stale));
    }
  }

  @Test
  void integrationTestsDoNotSleep() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_thread_sleep",
        TestGuardrailSupport.classesCallingSleep(CLASSES, IT_NAMES, EXCLUDED),
        BASELINE,
        "Use Awaitility.await() (pollDelay ZERO via TestSuiteBootstrap) on an owned condition instead of Thread.sleep / TimeUnit.sleep.");
  }

  @Test
  void integrationTestsDoNotAddConcurrencyLocks() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_isolated_lock",
        classesWithUnnamedLocks(),
        BASELINE,
        "Isolate data with TestNamespace. A class that must run alone carries its TestLane tag instead of @Isolated or @Execution(SAME_THREAD); a resource a few classes share takes a SharedResourceLocks constant, never another @ResourceLock key.");
  }

  // A lock on a SharedResourceLocks constant blocks only the classes that name that resource.
  private static SortedSet<String> classesWithUnnamedLocks() {
    return TestGuardrailSupport.classesWithConcurrencyLocks(
        CLASSES, IT_NAMES, EXCLUDED, namedSharedResources());
  }

  @Test
  void sharedResourceLocksStayAClosedList() {
    TestGuardrailSupport.assertNoNewViolations(
        SHARED_RESOURCE_LOCKS_RULE,
        sharedResourceLockNames(),
        BASELINE,
        "A new SharedResourceLocks constant lets more classes block each other. Isolate the data with TestNamespace instead; if a resource truly cannot be scoped, add its name to the baseline, which code owners review.");
  }

  private static Set<String> namedSharedResources() {
    return lockFields()
        .map(IntegrationTestArchitectureTest::constantValue)
        .collect(Collectors.toUnmodifiableSet());
  }

  private static SortedSet<String> sharedResourceLockNames() {
    return lockFields().map(Field::getName).collect(Collectors.toCollection(TreeSet::new));
  }

  private static Stream<Field> lockFields() {
    return Arrays.stream(SharedResourceLocks.class.getDeclaredFields())
        .filter(field -> Modifier.isStatic(field.getModifiers()))
        .filter(field -> field.getType() == String.class);
  }

  private static String constantValue(final Field field) {
    try {
      return (String) field.get(null);
    } catch (final IllegalAccessException e) {
      throw new IllegalStateException("Cannot read SharedResourceLocks." + field.getName(), e);
    }
  }

  @Test
  void integrationTestsDoNotAddTestOrdering() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_test_ordering",
        TestGuardrailSupport.classesWithTestOrdering(CLASSES, IT_NAMES, EXCLUDED),
        BASELINE,
        "Each IT method must create its own data in TestNamespace and run independently without @TestMethodOrder or @Order.");
  }

  @Test
  void integrationTestsDoNotAddMutableStaticFields() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_mutable_static_fields",
        TestGuardrailSupport.classesWithMutableStaticFields(CLASSES, IT_NAMES, EXCLUDED),
        BASELINE,
        "Use instance fields or TestNamespace instead of mutable static fields in IT classes.");
  }

  @Test
  void integrationTestsDoNotAddSharedEntitiesDependencies() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_shared_entities",
        TestGuardrailSupport.classesDependingOn(CLASSES, IT_NAMES, EXCLUDED, SHARED_ENTITIES),
        BASELINE,
        "Create owned entities inside TestNamespace instead of depending on SharedEntities.");
  }

  @Test
  void integrationTestsDoNotAddNewBaseEntityItSubclasses() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_new_base_entity_it",
        TestGuardrailSupport.classesExtending(CLASSES, IT_NAMES, EXCLUDED, BASE_ENTITY_IT),
        BASELINE,
        "Do not add new BaseEntityIT subclasses (200+ inherited HTTP tests per entity); write focused API tests instead.");
  }

  @Test
  void integrationTestsDoNotResideInServicePackages() {
    TestGuardrailSupport.assertNoNewViolations(
        "no_it_in_service_package",
        TestGuardrailSupport.classesInPackage(CLASSES, IT_NAMES, EXCLUDED, SERVICE_PACKAGE),
        BASELINE,
        "Place new integration tests under org.openmetadata.it.., not org.openmetadata.service.., and test through the public API.");
  }

  @Test
  void integrationTestsDoNotReachIntoTheServer() {
    TestGuardrailSupport.assertNoNewViolations(
        SERVICE_INTERNALS_RULE,
        itSourcesMatching(IntegrationTestArchitectureTest::usesServiceInternals),
        BASELINE,
        "Act and assert through the public API (R2). Read your own stored rows through TestSuiteBootstrap.getJdbi(); count your own requests' statements through SqlQueryCounter and evict your own entities through ServerCaches (R2a, R2c). A class that truly needs the server's internals is added to the baseline, which code owners review.");
  }

  @Test
  void integrationTestsDoNotAddSerialLaneClasses() {
    TestGuardrailSupport.assertNoNewViolations(
        SERIAL_LANE_RULE,
        serialLaneClasses(),
        BASELINE,
        "A SERIAL class runs alone and holds its shard while it does. Isolate its data with TestNamespace so it runs concurrently; if it truly changes server-wide state, name that state in its Javadoc and add it to the baseline, which code owners review.");
  }

  // JUnit's @Tag is inherited, so a class extending a SERIAL class runs in the serial lane too.
  private static SortedSet<String> serialLaneClasses() {
    return TestGuardrailSupport.collectMatching(
        CLASSES,
        IT_NAMES,
        EXCLUDED,
        javaClass -> javaClass.getEnclosingClass().isEmpty() && inheritsSerialTag(javaClass));
  }

  private static boolean inheritsSerialTag(final JavaClass javaClass) {
    return Stream.iterate(
            Optional.of(javaClass),
            Optional::isPresent,
            current -> current.get().getRawSuperclass())
        .map(Optional::get)
        .anyMatch(current -> laneTags(current).contains(TestLane.SERIAL));
  }

  @Test
  void rdfAgentSparqlTestsMustRunAlone() {
    final SortedSet<String> notAlone = new TreeSet<>();
    for (final String className : findRdfAgentSparqlTestClasses()) {
      if (!laneTags(CLASSES.get(className)).containsAll(RUNS_ALONE_WITH_RDF)) {
        notAlone.add(className);
      }
    }
    TestGuardrailSupport.assertNoNewViolations(
        "rdf_agent_sparql_requires_isolation",
        notAlone,
        Map.of(),
        "ITs querying /v1/rdf/sparql/agent read global RdfProjectionStateResolver readiness, so they run alone: tag the top-level class @Tag(TestLane.RDF) and @Tag(TestLane.SERIAL).");
  }

  private static Set<String> laneTags(final JavaClass javaClass) {
    return javaClass.getAnnotations().stream()
        .flatMap(IntegrationTestArchitectureTest::tagValues)
        .collect(Collectors.toSet());
  }

  private static Stream<String> tagValues(final JavaAnnotation<?> annotation) {
    final Object value = annotation.get(VALUE_ATTRIBUTE).orElse("");
    return switch (annotation.getRawType().getName()) {
      case TAG_ANNOTATION -> Stream.of(String.valueOf(value));
      case TAGS_ANNOTATION -> Arrays.stream((Object[]) value)
          .flatMap(tag -> tagValues((JavaAnnotation<?>) tag));
      default -> Stream.empty();
    };
  }

  private static SortedSet<String> findRdfAgentSparqlTestClasses() {
    return itSourcesMatching(content -> content.contains("\"" + RDF_AGENT_ENDPOINT + "\""));
  }

  private static boolean usesServiceInternals(final String content) {
    final String code = stripCommentsAndStrings(content);
    final boolean callsEntity =
        ENTITY_IMPORT.matcher(code).find() && ENTITY_CALL.matcher(code).find();
    return SERVICE_REF.matcher(code).find() || callsEntity;
  }

  /** The source with comments and literal bodies blanked, as the Python scan's stripper does. */
  private static String stripCommentsAndStrings(final String source) {
    final StringBuilder out = new StringBuilder(source.length());
    int next = 0;
    while (next < source.length()) {
      next = copyOrSkip(source, next, out);
    }
    return out.toString();
  }

  /** Copies the code at {@code at}, or skips the comment or literal starting there. */
  private static int copyOrSkip(final String source, final int at, final StringBuilder out) {
    if (source.startsWith(LINE_COMMENT, at)) {
      final int lineEnd = source.indexOf('\n', at);
      return lineEnd < 0 ? source.length() : lineEnd;
    }
    if (source.startsWith(BLOCK_COMMENT_OPEN, at)) {
      return skipTo(source, at + BLOCK_COMMENT_OPEN.length(), BLOCK_COMMENT_CLOSE, out);
    }
    if (source.startsWith(TEXT_BLOCK, at)) {
      out.append("\"\"");
      return skipTo(source, at + TEXT_BLOCK.length(), TEXT_BLOCK, out);
    }
    final char ch = source.charAt(at);
    if (ch == '"' || ch == '\'') {
      return skipLiteral(source, at, ch, out);
    }
    out.append(ch);
    return at + 1;
  }

  /** Skips past {@code end}, keeping the newlines so line numbers still match. */
  private static int skipTo(
      final String source, final int from, final String end, final StringBuilder out) {
    final int close = source.indexOf(end, from);
    final int stop = close < 0 ? source.length() : close;
    source.substring(from, stop).chars().filter(c -> c == '\n').forEach(c -> out.append('\n'));
    return close < 0 ? source.length() : close + end.length();
  }

  private static int skipLiteral(
      final String source, final int open, final char quote, final StringBuilder out) {
    out.append(quote);
    int at = open + 1;
    while (at < source.length() && source.charAt(at) != quote) {
      if (source.charAt(at) == '\n') {
        out.append('\n');
      }
      at += source.charAt(at) == '\\' ? 2 : 1;
    }
    if (at < source.length()) {
      out.append(quote);
    }
    return at + 1;
  }

  /** The IT classes, by source file, whose source content matches {@code matches}. */
  private static SortedSet<String> itSourcesMatching(final Predicate<String> matches) {
    final Path sourceRoot = resolveItSourceRoot();
    final SortedSet<String> matched = new TreeSet<>();
    try (Stream<Path> walk = Files.walk(sourceRoot)) {
      walk.filter(IntegrationTestArchitectureTest::isItSourceFile)
          .forEach(path -> collectIfMatching(sourceRoot, path, matches, matched));
    } catch (final IOException ex) {
      throw new IllegalStateException("Failed to scan IT sources under " + sourceRoot, ex);
    }
    matched.removeAll(EXCLUDED);
    return matched;
  }

  private static boolean isItSourceFile(final Path path) {
    final String fileName = path.getFileName().toString();
    return fileName.endsWith(JAVA_EXTENSION)
        && IT_NAMES.test(fileName.substring(0, fileName.length() - JAVA_EXTENSION.length()));
  }

  private static void collectIfMatching(
      final Path sourceRoot,
      final Path javaFile,
      final Predicate<String> matches,
      final SortedSet<String> matched) {
    try {
      final String content = Files.readString(javaFile);
      if (matches.test(content)) {
        final String rel = sourceRoot.relativize(javaFile).toString();
        final String fqcn =
            rel.substring(0, rel.length() - JAVA_EXTENSION.length()).replace('/', '.');
        matched.add(fqcn);
      }
    } catch (final IOException ex) {
      throw new IllegalStateException("Failed to read " + javaFile, ex);
    }
  }

  private static Path resolveItSourceRoot() {
    final Path local = Paths.get("src/test/java");
    final Path fromRepoRoot = Paths.get("openmetadata-integration-tests/src/test/java");
    return Files.isDirectory(local) ? local : fromRepoRoot;
  }
}

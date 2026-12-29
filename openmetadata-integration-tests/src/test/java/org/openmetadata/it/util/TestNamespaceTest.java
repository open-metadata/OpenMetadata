package org.openmetadata.it.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TestNamespaceTest {

  private static final int IDENTIFIER_COUNT = 65_537;
  private static final int IDENTIFIER_LENGTH = 16;
  private static final int RUN_PREFIX_LENGTH = 8;

  @Test
  void uniqueShortIdsRemainDistinctPastTheLegacyRandomSuffixSpace() {
    final TestNamespace namespace = new TestNamespace("TestNamespaceTest");
    namespace.setMethodId("uniqueShortIdsRemainDistinctPastTheLegacyRandomSuffixSpace");
    final Set<String> identifiers = ConcurrentHashMap.newKeySet(IDENTIFIER_COUNT);

    IntStream.range(0, IDENTIFIER_COUNT)
        .parallel()
        .forEach(ignored -> identifiers.add(namespace.uniqueShortId()));

    assertEquals(IDENTIFIER_COUNT, identifiers.size());
    assertTrue(
        identifiers.stream().allMatch(identifier -> identifier.length() == IDENTIFIER_LENGTH));
  }

  // Every class in the JVM shares the counter, so this checks the suffix function directly over a
  // window that does not start at zero, not through calls that other classes interleave with.
  @Test
  void shortPrefixesStayDistinctAcrossInvocationsOfTheSameMethod() {
    final int invocations = 65_536;
    final long firstCounter = 1_234_567L;

    final long distinct =
        IntStream.range(0, invocations)
            .mapToObj(offset -> TestNamespace.shortPrefixSuffix(firstCounter + offset))
            .distinct()
            .count();

    assertEquals(invocations, distinct);
  }

  @Test
  void uniqueShortIdsDisperseTheCounterAcrossEverySuffixPosition() {
    final TestNamespace namespace = new TestNamespace("TestNamespaceTest");
    final List<String> identifiers =
        IntStream.range(0, 256).mapToObj(ignored -> namespace.uniqueShortId()).toList();

    IntStream.range(RUN_PREFIX_LENGTH, IDENTIFIER_LENGTH)
        .forEach(
            position ->
                assertTrue(
                    identifiers.stream()
                            .mapToInt(identifier -> identifier.charAt(position))
                            .distinct()
                            .count()
                        > 1,
                    "Expected suffix position %d to vary".formatted(position)));
  }

  private static final Set<String> PARAMETERIZED_PREFIXES = ConcurrentHashMap.newKeySet();

  @ParameterizedTest
  @ValueSource(strings = {"first", "second"})
  @ExtendWith(TestNamespaceExtension.class)
  void parameterizedInvocationsReceiveDistinctPrefixes(
      final String ignored, final TestNamespace ns) {
    final String prefix = ns.prefix("table");
    assertNotEquals("", prefix);
    assertTrue(
        PARAMETERIZED_PREFIXES.add(prefix),
        "Each parameterized invocation must get a distinct prefix, duplicate: " + prefix);
  }

  @Test
  void belongsToMatchesOnlyOwningTestClass() {
    final TestNamespace namespace = new TestNamespace("TestNamespaceTest");
    assertTrue(namespace.belongsTo(TestNamespaceTest.class));
    assertFalse(namespace.belongsTo(NamespaceCleanupTest.class));
    assertFalse(namespace.belongsTo(null));
  }
}

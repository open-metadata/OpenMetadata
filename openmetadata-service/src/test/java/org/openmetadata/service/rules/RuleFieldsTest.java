package org.openmetadata.service.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RuleFieldsTest {

  static Stream<Arguments> namedReads() {
    return Stream.of(
        Arguments.of(
            "{\"and\":[{\"!!\":[{\"var\":\"owners\"}]},{\"!!\":[{\"var\":\"description\"}]}]}",
            Set.of("owners", "description")),
        Arguments.of(
            "{\"and\":[{\"or\":[{\"some\":[{\"var\":\"tags\"},{\"==\":[{\"var\":\"tagFQN\"},\"Tier.Tier1\"]}]},"
                + "{\"some\":[{\"var\":\"tags\"},{\"==\":[{\"var\":\"tagFQN\"},\"Tier.Tier2\"]}]}]}]}",
            Set.of("tags")),
        Arguments.of(
            "{\"isReviewer\":[{\"var\":\"updatedBy\"}]}", Set.of("reviewers", "updatedBy")),
        Arguments.of("{\"isOwner\":[{\"var\":\"updatedBy\"}]}", Set.of("owners", "updatedBy")),
        Arguments.of("{\"isUpdatedBefore\":[1000]}", Set.of("updatedAt")),
        Arguments.of("{\"==\":[{\"var\":\"service.name\"},\"mysql\"]}", Set.of("service")),
        Arguments.of(
            "{\"==\":[{\"var\":[\"extension.tier\",\"none\"]},\"gold\"]}", Set.of("extension")),
        Arguments.of("{\"!!\":{\"var\":\"tier\"}}", Set.of("tags")),
        Arguments.of("\"{\\\"!!\\\":[{\\\"var\\\":\\\"owners\\\"}]}\"", Set.of("owners")),
        Arguments.of(
            "{\"reduce\":[{\"var\":\"columns\"},{\"+\":[{\"var\":\"accumulator\"},1]},{\"var\":\"version\"}]}",
            Set.of("columns", "version")),
        Arguments.of(
            "{\"some\":[{\"var\":\"owners\"},{\"isOwner\":[{\"var\":\"name\"}]}]}",
            Set.of("owners")),
        Arguments.of("{\"in\":[\"even\",{\"var\":\"name\"}]}", Set.of("name")),
        Arguments.of("true", Set.of()));
  }

  @ParameterizedTest
  @MethodSource("namedReads")
  void namesTheRootFieldsTheRuleReads(String rule, Set<String> expected) {
    assertEquals(Optional.of(expected), RuleFields.readBy(rule));
  }

  static Stream<String> readsAnyField() {
    return Stream.of(
        "{\"missing\":[\"owners\"]}",
        "{\"missing_some\":[1,[\"owners\",\"tags\"]]}",
        "{\"==\":[{\"var\":\"\"},null]}",
        "{\"!!\":[{\"var\":{\"cat\":[\"own\",\"ers\"]}}]}",
        "{\"!!\":[{\"var\":0}]}",
        "{\"unknownOperation\":[{\"var\":\"owners\"}]}",
        "{\"and\":[{\"!!\":[{\"var\":\"owners\"}]},{\"missing\":[\"tags\"]}]}");
  }

  @ParameterizedTest
  @MethodSource("readsAnyField")
  void needsEveryFieldWhenReadsCannotBeNamed(String rule) {
    assertEquals(Optional.empty(), RuleFields.readBy(rule));
  }
}

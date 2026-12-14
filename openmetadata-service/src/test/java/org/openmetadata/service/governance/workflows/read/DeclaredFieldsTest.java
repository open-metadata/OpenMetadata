package org.openmetadata.service.governance.workflows.read;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** The fields JSON logic rules and step configurations declare, and the read they ask for. */
class DeclaredFieldsTest {
  private static final DeclaredFields OWNERS = DeclaredFields.of(List.of("owners.name"));
  private static final DeclaredFields TAGS = DeclaredFields.of(List.of("tags"));

  @Test
  void rulesDeclareTheRootsOfWhatTheyReference() {
    assertEquals(
        new DeclaredFields(Set.of("owners", "tags", "domains", "reviewers", "description"), false),
        DeclaredFields.fromRules(
            "{\"and\":[{\"!!\":[{\"var\":\"owners\"}]},"
                + "{\"in\":[\"PII\",{\"map\":[{\"var\":\"tags\"},{\"var\":\"tagFQN\"}]}]},"
                + "{\"==\":[{\"var\":[\"domains.0.name\",\"none\"]},\"Sales\"]},"
                + "{\"missing_some\":[1,[\"reviewers\",\"description\"]]}]}"));
  }

  // The seeded approval workflows ask whether the editor is a reviewer before anything has read the
  // reviewers; a read without them answers no for every editor.
  @ParameterizedTest(name = "{0}")
  @MethodSource("customOperations")
  void aCustomOperationDeclaresTheFieldsItReadsFromTheEntity(String rule, DeclaredFields declared) {
    assertEquals(declared, DeclaredFields.fromRules(rule));
  }

  static Stream<Arguments> customOperations() {
    return Stream.of(
        Arguments.of(
            "{\"and\":[{\"isReviewer\":{\"var\":\"updatedBy\"}}]}",
            new DeclaredFields(Set.of("updatedBy", "reviewers"), false)),
        Arguments.of(
            "{\"isOwner\":{\"var\":\"updatedBy\"}}",
            new DeclaredFields(Set.of("updatedBy", "owners"), false)),
        Arguments.of(
            "{\"isUpdatedBefore\":1609459200000}", new DeclaredFields(Set.of("updatedAt"), false)),
        Arguments.of(
            "{\"isUpdatedAfter\":1609459200000}", new DeclaredFields(Set.of("updatedAt"), false)));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"{\"!!\":[{\"var\":\"\"}]}", "{\"var\":{\"cat\":[\"own\",\"ers\"]}}"})
  void aReferenceToTheWholeEntityOrABuiltNameNeedsEveryField(String rule) {
    assertEquals(DeclaredFields.every(), DeclaredFields.fromRules(rule));
  }

  @ParameterizedTest(name = "rule \"{0}\"")
  @NullAndEmptySource
  void noRuleDeclaresNothing(String rule) {
    assertEquals(DeclaredFields.none(), DeclaredFields.fromRules(rule));
  }

  @Test
  void aUnionDeclaresTheFieldsOfBoth() {
    assertEquals(new DeclaredFields(Set.of("owners", "tags"), false), OWNERS.and(TAGS));
  }

  @Test
  void aUnionWithEveryFieldIsEveryField() {
    assertEquals(DeclaredFields.every(), OWNERS.and(DeclaredFields.every()));
  }

  @ParameterizedTest(name = "{0} covers {1}: {2}")
  @MethodSource("coverage")
  void aReadCoversTheFieldsItDeclared(DeclaredFields read, DeclaredFields wanted, boolean covers) {
    assertEquals(covers, read.covers(wanted));
  }

  static Stream<Arguments> coverage() {
    return Stream.of(
        Arguments.of(DeclaredFields.of(List.of("owners", "tags")), OWNERS, true),
        Arguments.of(OWNERS, TAGS, false),
        Arguments.of(DeclaredFields.every(), TAGS, true),
        Arguments.of(OWNERS, DeclaredFields.every(), false));
  }

  @Test
  void aReadAsksOnlyForTheDeclaredFieldsTheRepositoryStores() {
    assertEquals(
        "owners,tags",
        DeclaredFields.of(List.of("tags", "owners", "name")).forRead(Set.of("owners", "tags")));
  }

  @Test
  void aReadOfEveryFieldAsksForAll() {
    assertEquals("*", DeclaredFields.every().forRead(Set.of()));
  }
}

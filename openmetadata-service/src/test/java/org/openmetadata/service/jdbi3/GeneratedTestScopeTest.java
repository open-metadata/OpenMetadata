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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.exception.BadRequestException;

class GeneratedTestScopeTest {
  private static final String SET_BY_SERVER =
      "generatedBy is set by the server when a suggestion creates a test from a shape, and cannot be sent or changed";

  @Test
  void aCreateThatSendsGeneratedByIsRefused() {
    BadRequestException e =
        assertThrows(
            BadRequestException.class,
            () -> GeneratedTestScope.requireUnsetOnCreate(generated(UUID.randomUUID(), "a = 1")));
    assertEquals(SET_BY_SERVER, e.getMessage());
  }

  @Test
  void aCreateInsideTheScopeIsAccepted() {
    try (GeneratedTestScope.Handle ignored = GeneratedTestScope.enter()) {
      assertTrue(GeneratedTestScope.isActive());
      assertDoesNotThrow(
          () -> GeneratedTestScope.requireUnsetOnCreate(generated(UUID.randomUUID(), "a = 1")));
    }
    assertFalse(GeneratedTestScope.isActive());
  }

  @Test
  void aPersonsTestMayCarryNoGeneratedByAndMayChangeFreely() {
    TestCase original = plain(UUID.randomUUID(), "a = 1");
    TestCase updated = plain(original.getTestDefinition().getId(), "a = 2");
    assertDoesNotThrow(() -> GeneratedTestScope.requireUnchanged(original, updated));
  }

  @Test
  void aPatchThatAddsOrChangesGeneratedByIsRefused() {
    UUID definition = UUID.randomUUID();
    assertEquals(
        SET_BY_SERVER,
        assertThrows(
                BadRequestException.class,
                () ->
                    GeneratedTestScope.requireUnchanged(
                        plain(definition, "a = 1"), generated(definition, "a = 1")))
            .getMessage());
    TestCase other = generated(definition, "a = 1");
    other.getGeneratedBy().setIdentity("b".repeat(64));
    assertEquals(
        SET_BY_SERVER,
        assertThrows(
                BadRequestException.class,
                () -> GeneratedTestScope.requireUnchanged(generated(definition, "a = 1"), other))
            .getMessage());
  }

  @Test
  void aChangeToWhatAGeneratedTestFreezesIsRefused() {
    UUID definition = UUID.randomUUID();
    TestCase original = generated(definition, "a = 1");
    assertEquals(
        GeneratedTestScope.FROM_A_SHAPE,
        assertThrows(
                BadRequestException.class,
                () -> GeneratedTestScope.requireUnchanged(original, generated(definition, "a = 2")))
            .getMessage());
    TestCase otherLink = generated(definition, "a = 1").withEntityLink("<#E::table::x.y.z.t>");
    assertThrows(
        BadRequestException.class, () -> GeneratedTestScope.requireUnchanged(original, otherLink));
    assertThrows(
        BadRequestException.class,
        () -> GeneratedTestScope.requireUnchanged(original, generated(UUID.randomUUID(), "a = 1")));
  }

  @Test
  void aChangeToDescriptionOnlyIsAccepted() {
    UUID definition = UUID.randomUUID();
    TestCase updated = generated(definition, "a = 1").withDescription("now with words");
    assertDoesNotThrow(
        () -> GeneratedTestScope.requireUnchanged(generated(definition, "a = 1"), updated));
  }

  @Test
  void theReconcileMayChangeWhatIsFrozenInsideTheScope() {
    UUID definition = UUID.randomUUID();
    try (GeneratedTestScope.Handle ignored = GeneratedTestScope.enter()) {
      assertDoesNotThrow(
          () ->
              GeneratedTestScope.requireUnchanged(
                  generated(definition, "a = 1"), generated(definition, "a = 2")));
    }
  }

  @Test
  void aChangeToAnyOneOfTheFourFrozenParametersIsRefused() {
    UUID definition = UUID.randomUUID();
    for (String name : List.of("sqlExpression", "strategy", "operator", "threshold")) {
      TestCase original = counted(definition, "0");
      TestCase updated = counted(definition, "0");
      updated.getParameterValues().stream()
          .filter(value -> name.equals(value.getName()))
          .forEach(value -> value.setValue("changed"));
      BadRequestException e =
          assertThrows(
              BadRequestException.class,
              () -> GeneratedTestScope.requireUnchanged(original, updated),
              name);
      assertEquals(GeneratedTestScope.FROM_A_SHAPE, e.getMessage(), name);
    }
  }

  @Test
  void theSameFourParametersAreAcceptedUnchanged() {
    UUID definition = UUID.randomUUID();
    assertDoesNotThrow(
        () ->
            GeneratedTestScope.requireUnchanged(
                counted(definition, "0"), counted(definition, "0").withDescription("words")));
  }

  private static TestCase counted(final UUID definition, final String threshold) {
    return generated(definition, "SELECT 1")
        .withParameterValues(
            List.of(
                new TestCaseParameterValue().withName("sqlExpression").withValue("SELECT 1"),
                new TestCaseParameterValue().withName("strategy").withValue("COUNT"),
                new TestCaseParameterValue().withName("operator").withValue("<="),
                new TestCaseParameterValue().withName("threshold").withValue(threshold)));
  }

  private static TestCase plain(final UUID definition, final String statement) {
    return new TestCase()
        .withEntityLink("<#E::table::svc.db.schema.t>")
        .withTestDefinition(new EntityReference().withId(definition).withType("testDefinition"))
        .withParameterValues(
            List.of(new TestCaseParameterValue().withName("sqlExpression").withValue(statement)));
  }

  @Test
  void aPutNamesTheDefinitionByNameAndTheStoredTestSaysWhereItComesFrom() {
    UUID definition = UUID.randomUUID();
    TestCase stored = generated(definition, "a = 1");
    stored.getTestDefinition().setFullyQualifiedName("tableCustomSQLQuery");
    TestCase sameName = plain(definition, "a = 1");
    sameName.setTestDefinition(
        new EntityReference()
            .withType("testDefinition")
            .withFullyQualifiedName("tableCustomSQLQuery"));
    TestCase otherName = plain(definition, "a = 1");
    otherName.setTestDefinition(
        new EntityReference()
            .withType("testDefinition")
            .withFullyQualifiedName("tableRowCountToEqual"));

    assertDoesNotThrow(() -> GeneratedTestScope.requireFrozenFieldsUnchanged(stored, sameName));
    assertEquals(
        GeneratedTestScope.FROM_A_SHAPE,
        assertThrows(
                BadRequestException.class,
                () -> GeneratedTestScope.requireFrozenFieldsUnchanged(stored, otherName))
            .getMessage());
  }

  @Test
  void aReferenceThatCarriesAnIdIsComparedByIdAndNotByName() {
    UUID definition = UUID.randomUUID();
    TestCase stored = generated(definition, "a = 1");
    stored.getTestDefinition().setFullyQualifiedName("tableCustomSQLQuery");
    TestCase sameId = plain(definition, "a = 1");
    sameId.getTestDefinition().setFullyQualifiedName("renamedDefinition");
    TestCase otherId = plain(UUID.randomUUID(), "a = 1");
    otherId.getTestDefinition().setFullyQualifiedName("tableCustomSQLQuery");

    assertDoesNotThrow(() -> GeneratedTestScope.requireFrozenFieldsUnchanged(stored, sameId));
    assertEquals(
        GeneratedTestScope.FROM_A_SHAPE,
        assertThrows(
                BadRequestException.class,
                () -> GeneratedTestScope.requireFrozenFieldsUnchanged(stored, otherId))
            .getMessage());
  }

  private static TestCase generated(final UUID definition, final String statement) {
    return plain(definition, statement)
        .withGeneratedBy(new TestCaseGeneratedBy().withIdentity("a".repeat(64)));
  }
}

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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * Glossary term names are unique in a glossary. CSV import queues new rows, so a later row in the
 * same file has to be rejected when an earlier row already used that name, the same way a second
 * POST is rejected.
 */
class GlossaryTermRepositoryCsvDuplicateNameTest {
  private GlossaryTermRepository repository;
  private EntityDataDAOs.GlossaryTermDAO terms;

  @BeforeEach
  void setUp() {
    CollectionDAO collection = mock(CollectionDAO.class);
    terms = mock(EntityDataDAOs.GlossaryTermDAO.class);
    when(collection.glossaryTermDAO()).thenReturn(terms);
    when(terms.getGlossaryTermByNameAndGlossaryIgnoreCase(any(), any())).thenReturn(null);
    Entity.setCollectionDAO(collection);
    repository = new GlossaryTermRepository(false);
    Entity.registerEntity(GlossaryTerm.class, Entity.GLOSSARY_TERM, repository);
  }

  @AfterEach
  void tearDown() {
    Entity.setCollectionDAO(null);
    Entity.cleanup();
  }

  @Test
  void sameNameUnderAnotherParentInTheSameFileIsRejected() {
    EntityReference glossary = glossary("Repro");
    GlossaryTerm earlier =
        term(glossary, "Rate", "Repro.Account.Rate", parent("Repro.Account", "Account"));
    GlossaryTerm incoming = term(glossary, "Rate", "Repro.Loan.Rate", parent("Repro.Loan", "Loan"));
    Map<String, GlossaryTerm> batch = batchOf(earlier);

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class, () -> repository.validateForDryRun(incoming, batch));

    assertEquals(
        "A term with the name 'Rate' already exists in 'Repro' glossary.", ex.getMessage());
  }

  @Test
  void sameNameIgnoringCaseIsRejected() {
    EntityReference glossary = glossary("Repro");
    GlossaryTerm earlier =
        term(glossary, "Rate", "Repro.Account.Rate", parent("Repro.Account", "Account"));
    GlossaryTerm incoming = term(glossary, "rate", "Repro.Loan.rate", parent("Repro.Loan", "Loan"));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> repository.validateForDryRun(incoming, batchOf(earlier)));

    assertEquals(
        "A term with the name 'rate' already exists in 'Repro' glossary.", ex.getMessage());
  }

  @Test
  void listingTheSameTermAgainIsNotADuplicate() {
    EntityReference glossary = glossary("Repro");
    GlossaryTerm earlier =
        term(glossary, "Rate", "Repro.Account.Rate", parent("Repro.Account", "Account"));
    GlossaryTerm again =
        term(glossary, "Rate", "Repro.Account.Rate", parent("Repro.Account", "Account"));

    assertDoesNotThrow(() -> repository.validateForDryRun(again, batchOf(earlier)));
  }

  @Test
  void differentNameInTheSameFileIsAllowed() {
    EntityReference glossary = glossary("Repro");
    GlossaryTerm earlier =
        term(glossary, "Rate", "Repro.Account.Rate", parent("Repro.Account", "Account"));
    GlossaryTerm incoming =
        term(glossary, "Balance", "Repro.Loan.Balance", parent("Repro.Loan", "Loan"));

    assertDoesNotThrow(() -> repository.validateForDryRun(incoming, batchOf(earlier)));
  }

  @Test
  void sameNameInAnotherGlossaryIsAllowed() {
    GlossaryTerm earlier =
        term(glossary("Other"), "Rate", "Other.Account.Rate", parent("Other.Account", "Account"));
    GlossaryTerm incoming =
        term(glossary("Repro"), "Rate", "Repro.Loan.Rate", parent("Repro.Loan", "Loan"));

    assertDoesNotThrow(() -> repository.validateForDryRun(incoming, batchOf(earlier)));
  }

  @Test
  void updatingStoredTermWithSameNameAsEarlierRowIsAllowed() {
    EntityReference glossary = glossary("Repro");
    GlossaryTerm earlier =
        term(glossary, "Rate", "Repro.Account.Rate", parent("Repro.Account", "Account"));
    GlossaryTerm incoming = term(glossary, "Rate", "Repro.Loan.Rate", parent("Repro.Loan", "Loan"));
    when(terms.findByName(any(), any(), eq("Repro.Loan.Rate"), any()))
        .thenReturn(JsonUtils.pojoToJson(incoming));

    assertDoesNotThrow(() -> repository.validateForDryRun(incoming, batchOf(earlier)));
  }

  private static Map<String, GlossaryTerm> batchOf(GlossaryTerm earlier) {
    Map<String, GlossaryTerm> batch = new HashMap<>();
    batch.put(earlier.getFullyQualifiedName(), earlier);
    return batch;
  }

  private static EntityReference glossary(String name) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.GLOSSARY)
        .withName(name)
        .withFullyQualifiedName(name);
  }

  private static EntityReference parent(String fqn, String name) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.GLOSSARY_TERM)
        .withName(name)
        .withFullyQualifiedName(fqn);
  }

  private static GlossaryTerm term(
      EntityReference glossary, String name, String fqn, EntityReference parent) {
    return new GlossaryTerm()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(fqn)
        .withGlossary(glossary)
        .withParent(parent);
  }
}

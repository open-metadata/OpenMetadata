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

package org.openmetadata.service.resources.dqtests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityLockedException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.lock.HierarchicalLockManager;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.EntityUtil.Fields;

class TestCaseWriteAuthRequestsTest {
  private static final EntityReference OWNER =
      new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("owner");
  private static final EntityReference OTHER_OWNER =
      new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER).withName("other");

  private static final UUID ID = UUID.randomUUID();

  private static TestCase stored() {
    return new TestCase()
        .withId(ID)
        .withName("row_count")
        .withFullyQualifiedName("svc.db.schema.table.row_count")
        .withOwners(List.of(OWNER))
        .withTags(List.of(tag("PII.Sensitive")));
  }

  private static TagLabel tag(String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static JsonPatch patch(String json) {
    return Json.createPatch(Json.createReader(new StringReader(json)).readArray());
  }

  @AfterEach
  void clearLockManager() {
    EntityRepository.setLockManager(null);
  }

  @Test
  void theStoredTestCaseIsReadFromTheDatabaseNotTheCache() {
    TestCaseRepository repository = mock(TestCaseRepository.class);
    when(repository.getFields(any())).thenReturn(Fields.EMPTY_FIELDS);
    TestCase current = stored();
    when(repository.findByName(current.getFullyQualifiedName(), Include.ALL, false))
        .thenReturn(current);

    TestCase loaded =
        TestCaseWriteAuthRequests.loadStoredForUpdate(repository, current.getFullyQualifiedName());

    assertSame(current, loaded);
    verify(repository, never()).findByName(any(), any(), eq(true));
    verify(repository, never()).findByNameOrNull(any(), any());
  }

  @Test
  void aMissingTestCaseLoadsAsNull() {
    TestCaseRepository repository = mock(TestCaseRepository.class);
    when(repository.findByName(any(), any(), anyBoolean()))
        .thenThrow(new EntityNotFoundException("gone"));

    assertNull(TestCaseWriteAuthRequests.loadStoredForUpdate(repository, "svc.db.s.t.gone"));
  }

  @Test
  void aParentDeletionLockRefusesTheUpdate() {
    TestCaseRepository repository = mock(TestCaseRepository.class);
    when(repository.getFields(any())).thenReturn(Fields.EMPTY_FIELDS);
    TestCase current = stored();
    when(repository.findByName(current.getFullyQualifiedName(), Include.ALL, false))
        .thenReturn(current);
    HierarchicalLockManager lockManager = mock(HierarchicalLockManager.class);
    doThrow(new EntityLockedException("parent is being deleted"))
        .when(lockManager)
        .checkModificationAllowed(current);
    EntityRepository.setLockManager(lockManager);

    assertThrows(
        EntityLockedException.class,
        () ->
            TestCaseWriteAuthRequests.loadStoredForUpdate(
                repository, current.getFullyQualifiedName()));
    verify(repository, never()).setFieldsInternal(any(), any());
  }

  @Test
  void aPatchOfOwnersAndAnotherFieldKeepsEditOwners() {
    JsonPatch patch =
        patch(
            """
            [{"op": "add", "path": "/owners/-", "value": {"id": "%s", "type": "user"}},
             {"op": "add", "path": "/parameterValues", "value": [{"name": "value", "value": "1"}]}]
            """
                .formatted(OTHER_OWNER.getId()));

    Set<MetadataOperation> operations =
        Set.of(TestCaseWriteAuthRequests.patchOperations(stored(), patch));

    assertEquals(Set.of(MetadataOperation.EDIT_ALL, MetadataOperation.EDIT_OWNERS), operations);
  }

  @Test
  void aPatchOfAnotherFieldAloneNeedsNoEditOwners() {
    JsonPatch patch =
        patch(
            """
            [{"op": "add", "path": "/parameterValues", "value": [{"name": "value", "value": "1"}]}]
            """);

    assertEquals(
        Set.of(MetadataOperation.EDIT_ALL),
        Set.of(TestCaseWriteAuthRequests.patchOperations(stored(), patch)));
  }

  @Test
  void aPutThatChangesTheOwnersNeedsEditOwners() {
    TestCase update = stored().withOwners(List.of(OTHER_OWNER)).withTags(null);

    assertEquals(
        Set.of(MetadataOperation.EDIT_OWNERS),
        TestCaseWriteAuthRequests.fieldOperations(stored(), update));
  }

  @Test
  void aBotPutThatKeepsStoredOwnersNeedsNoEditOwners() {
    TestCase update = stored().withOwners(List.of(OTHER_OWNER)).withTags(null);

    assertEquals(
        Set.of(), TestCaseWriteAuthRequests.fieldOperations(stored(), update, false, true));
  }

  @Test
  void aPutThatAddsATagNeedsTheTagOperation() {
    TestCase update = stored().withOwners(null).withTags(List.of(tag("PII.None")));

    Set<MetadataOperation> operations = TestCaseWriteAuthRequests.fieldOperations(stored(), update);

    assertTrue(operations.contains(MetadataOperation.EDIT_TAGS), operations.toString());
    assertFalse(operations.contains(MetadataOperation.EDIT_OWNERS), operations.toString());
  }

  @Test
  void aPutThatResendsTheStoredOwnersAndTagsNeedsNoFieldOperation() {
    EntityReference sameOwnerById = new EntityReference().withId(OWNER.getId()).withType("user");
    TestCase update =
        stored().withOwners(List.of(sameOwnerById)).withTags(List.of(tag("PII.Sensitive")));

    assertEquals(Set.of(), TestCaseWriteAuthRequests.fieldOperations(stored(), update));
  }

  @Test
  void aPutThatTurnsAnInheritedOwnerIntoADirectOwnerNeedsEditOwners() {
    EntityReference inheritedOwner =
        new EntityReference()
            .withId(OWNER.getId())
            .withType(Entity.USER)
            .withName("owner")
            .withInherited(true);
    TestCase storedWithInherited = stored().withOwners(List.of(inheritedOwner)).withTags(null);
    TestCase directUpdate = stored().withOwners(List.of(OWNER)).withTags(null);

    assertEquals(
        Set.of(MetadataOperation.EDIT_OWNERS),
        TestCaseWriteAuthRequests.fieldOperations(storedWithInherited, directUpdate));
  }

  @Test
  void aPutThatTurnsADerivedTagIntoADirectTagNeedsTheTagOperation() {
    TagLabel derivedTag = tag("PII.Sensitive").withLabelType(TagLabel.LabelType.DERIVED);
    TestCase storedWithDerived = stored().withOwners(null).withTags(List.of(derivedTag));
    TestCase directUpdate = stored().withOwners(null).withTags(List.of(tag("PII.Sensitive")));

    assertEquals(
        Set.of(MetadataOperation.EDIT_TAGS),
        TestCaseWriteAuthRequests.fieldOperations(storedWithDerived, directUpdate));
  }

  @Test
  void aPutThatResendsAnInheritedOwnerOrDerivedTagUnchangedNeedsNoFieldOperation() {
    EntityReference inheritedOwner =
        new EntityReference()
            .withId(OWNER.getId())
            .withType(Entity.USER)
            .withName("owner")
            .withInherited(true);
    TagLabel derivedTag = tag("PII.Sensitive").withLabelType(TagLabel.LabelType.DERIVED);
    TestCase storedWithInherited =
        stored().withOwners(List.of(inheritedOwner)).withTags(List.of(derivedTag));
    TestCase sameInheritedUpdate =
        stored().withOwners(List.of(inheritedOwner)).withTags(List.of(derivedTag));

    assertEquals(
        Set.of(),
        TestCaseWriteAuthRequests.fieldOperations(storedWithInherited, sameInheritedUpdate));
  }

  @Test
  void anImportUpdateThatRemovesATagNeedsEditTags() {
    TestCase importRow = stored().withOwners(List.of(OWNER)).withTags(List.of());

    assertEquals(
        Set.of(MetadataOperation.EDIT_TAGS),
        TestCaseWriteAuthRequests.fieldOperations(stored(), importRow, true));
  }

  @Test
  void anImportUpdateThatRemovesAGlossaryTermNeedsEditGlossaryTerms() {
    TagLabel glossaryTerm =
        new TagLabel()
            .withTagFQN("Glossary.SensitiveTerm")
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    TestCase storedWithTerm = stored().withTags(List.of(tag("PII.Sensitive"), glossaryTerm));
    TestCase importRow =
        stored().withOwners(List.of(OWNER)).withTags(List.of(tag("PII.Sensitive")));

    assertEquals(
        Set.of(MetadataOperation.EDIT_GLOSSARY_TERMS),
        TestCaseWriteAuthRequests.fieldOperations(storedWithTerm, importRow, true));
  }

  @Test
  void anImportUpdateThatKeepsStoredTagsWithDifferentMetadataNeedsNoTagOperation() {
    TagLabel storedTagWithDesc = tag("PII.Sensitive").withDescription("stored description");
    TestCase storedWithDesc = stored().withTags(List.of(storedTagWithDesc));
    TestCase importRow =
        stored().withOwners(List.of(OWNER)).withTags(List.of(tag("PII.Sensitive")));

    assertEquals(
        Set.of(), TestCaseWriteAuthRequests.fieldOperations(storedWithDesc, importRow, true));
  }

  @Test
  void anImportUpdateThatClearsDirectOwnersNeedsEditOwners() {
    TestCase importRow = stored().withOwners(null).withTags(List.of(tag("PII.Sensitive")));

    assertEquals(
        Set.of(MetadataOperation.EDIT_OWNERS),
        TestCaseWriteAuthRequests.fieldOperations(stored(), importRow, true));
  }

  @Test
  void directOwnersFiltersOutInheritedReferences() {
    EntityReference inherited =
        new EntityReference().withId(OTHER_OWNER.getId()).withType(Entity.USER).withInherited(true);

    assertEquals(List.of(OWNER), TestCaseWriteAuthRequests.directOwners(List.of(OWNER, inherited)));
  }

  @Test
  void snapshotContextEvaluatesAgainstStoredTestCaseWithoutReloadingTags() {
    TestCaseRepository repository = mock(TestCaseRepository.class);
    when(repository.getEntityType()).thenReturn(Entity.TEST_CASE);
    when(repository.isSupportsOwners()).thenReturn(true);
    when(repository.isSupportsDomains()).thenReturn(true);
    when(repository.isSupportsReviewers()).thenReturn(true);
    when(repository.isSupportsCertification()).thenReturn(true);
    when(repository.getFields(any())).thenReturn(Fields.EMPTY_FIELDS);
    TestCase snapshot = stored();

    ResourceContextInterface context =
        TestCaseWriteAuthRequests.snapshotContext(repository, snapshot);

    assertEquals(Entity.TEST_CASE, context.getResource());
    assertEquals(List.of(OWNER), context.getOwners());
    assertEquals(List.of(tag("PII.Sensitive")), context.getTags());
    verify(repository, never()).setFieldsInternal(any(), any());
  }
}

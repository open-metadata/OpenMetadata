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

package org.openmetadata.service.governance.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class ApprovalGateImportChangeTest {
  private static final UUID TERM_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

  private static EntityReference user(String name) {
    return new EntityReference()
        .withId(UUID.nameUUIDFromBytes(name.getBytes()))
        .withType(Entity.USER)
        .withName(name)
        .withFullyQualifiedName(name);
  }

  private static GlossaryTerm term(String description, List<EntityReference> reviewers) {
    return new GlossaryTerm()
        .withId(TERM_ID)
        .withName("revenue")
        .withFullyQualifiedName("finance.revenue")
        .withDescription(description)
        .withReviewers(reviewers)
        .withVersion(0.2);
  }

  private static FieldChange named(List<FieldChange> changes, String field) {
    return changes.stream().filter(change -> field.equals(change.getName())).findFirst().get();
  }

  @Test
  void anImportedReviewerChangeIsRecordedAsTheReviewersItAddsAndRemoves() {
    GlossaryTerm original = term("Revenue", List.of(user("reviewer_one")));
    GlossaryTerm imported = term("Revenue", List.of(user("reviewer_two")));

    ChangeDescription change = ApprovalGate.importChangeDescription(original, imported);

    assertEquals(0.2, change.getPreviousVersion());
    assertTrue(
        named(change.getFieldsAdded(), "reviewers")
            .getNewValue()
            .toString()
            .contains("reviewer_two"));
    assertTrue(
        named(change.getFieldsDeleted(), "reviewers")
            .getOldValue()
            .toString()
            .contains("reviewer_one"));
    assertTrue(change.getFieldsUpdated().isEmpty(), JsonUtils.pojoToJson(change));
  }

  @Test
  void anImportedDescriptionIsRecordedAsTheTextItReplaces() {
    GlossaryTerm original = term("Revenue", List.of(user("reviewer_one")));
    GlossaryTerm imported = term("Recognized revenue", List.of(user("reviewer_one")));

    ChangeDescription change = ApprovalGate.importChangeDescription(original, imported);

    FieldChange description = named(change.getFieldsUpdated(), "description");
    assertEquals("Revenue", description.getOldValue());
    assertEquals("Recognized revenue", description.getNewValue());
    assertTrue(change.getFieldsAdded().isEmpty(), JsonUtils.pojoToJson(change));
  }

  @Test
  void anImportedScalarIsRecordedAsAddedDeletedOrNotAtAll() {
    GlossaryTerm blank = term("Revenue", List.of());
    GlossaryTerm filled = term("Revenue", List.of()).withDisplayName("Net revenue");
    GlossaryTerm blankCell = term("Revenue", List.of()).withDisplayName("");

    ChangeDescription added = ApprovalGate.importChangeDescription(blank, filled);
    ChangeDescription deleted = ApprovalGate.importChangeDescription(filled, blankCell);
    ChangeDescription none = ApprovalGate.importChangeDescription(blank, blankCell);

    assertEquals("Net revenue", named(added.getFieldsAdded(), "displayName").getNewValue());
    assertEquals("Net revenue", named(deleted.getFieldsDeleted(), "displayName").getOldValue());
    assertTrue(added.getFieldsUpdated().isEmpty() && deleted.getFieldsUpdated().isEmpty());
    assertTrue(
        none.getFieldsAdded().isEmpty()
            && none.getFieldsUpdated().isEmpty()
            && none.getFieldsDeleted().isEmpty(),
        JsonUtils.pojoToJson(none));
  }

  @Test
  void recordingTheImportLeavesTheImportedEntityAsTheRowBuiltIt() {
    GlossaryTerm original = term("Revenue", List.of());
    GlossaryTerm imported = term("Revenue", List.of()).withEntityStatus(null);
    original.setEntityStatus(org.openmetadata.schema.type.EntityStatus.APPROVED);

    ApprovalGate.importChangeDescription(original, imported);

    assertNull(imported.getEntityStatus());
  }
}

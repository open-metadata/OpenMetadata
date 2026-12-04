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
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;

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
}

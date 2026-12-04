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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * The permissions a test-case write is checked against under {@code AuthorizationLogic.ANY}, shared
 * by {@code PUT /v1/dataQuality/testCases} and the ODCS contract import so the two cannot drift
 * (ADR:2026-10-30-a-test-case-write-is-authorized-as-a-create-or-an-update).
 */
public final class TestCaseWriteAuthRequests {
  private TestCaseWriteAuthRequests() {}

  /**
   * Creating needs CreateTests on the table or Create on the test case, checked against the request:
   * a context built by name would look up a test case that does not exist yet.
   */
  public static List<AuthRequest> forCreate(TestCase testCase) {
    return List.of(
        new AuthRequest(
            new OperationContext(Entity.TABLE, MetadataOperation.CREATE_TESTS),
            tableContext(testCase)),
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.CREATE),
            new CreateResourceContext<>(Entity.TEST_CASE, testCase)));
  }

  /**
   * Updating needs EditTests on the table, or Create or EditAll on the stored test case, which
   * {@code testCase} must name by its stored FQN. The EditAll request also carries the operations
   * for the owners and tags the update changes, so a Deny rule on one of them refuses the update.
   */
  public static List<AuthRequest> forUpdate(TestCase testCase) {
    ResourceContextInterface testCaseContext =
        TestCaseResourceContext.builder().name(testCase.getFullyQualifiedName()).build();
    TestCase stored =
        Entity.getEntityByName(
            Entity.TEST_CASE, testCase.getFullyQualifiedName(), "owners,tags", Include.ALL);
    List<MetadataOperation> editOperations = new ArrayList<>();
    editOperations.add(MetadataOperation.EDIT_ALL);
    editOperations.addAll(fieldOperations(stored, testCase));
    return List.of(
        new AuthRequest(
            new OperationContext(Entity.TABLE, MetadataOperation.EDIT_TESTS),
            tableContext(testCase)),
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.CREATE), testCaseContext),
        new AuthRequest(
            new OperationContext(
                Entity.TEST_CASE, editOperations.toArray(new MetadataOperation[0])),
            testCaseContext));
  }

  /**
   * The owner and tag operations a PUT of {@code update} needs on {@code stored}: it replaces the
   * owners when it names different ones, and adds the tags the stored test case does not have.
   */
  static Set<MetadataOperation> fieldOperations(TestCase stored, TestCase update) {
    TestCase updated = JsonUtils.deepCopy(stored, TestCase.class);
    if (!nullOrEmpty(update.getOwners()) && !sameIds(stored.getOwners(), update.getOwners())) {
      updated.setOwners(update.getOwners());
    }
    if (!nullOrEmpty(update.getTags())) {
      List<TagLabel> tags = new ArrayList<>(listOrEmpty(stored.getTags()));
      Set<String> storedTags = new HashSet<>();
      tags.forEach(tag -> storedTags.add(tag.getTagFQN()));
      update.getTags().stream()
          .filter(tag -> !storedTags.contains(tag.getTagFQN()))
          .forEach(tags::add);
      updated.setTags(tags);
    }
    JsonPatch patch = JsonUtils.getJsonPatch(stored, updated);
    return patch.toJsonArray().isEmpty()
        ? Set.of()
        : JsonPatchUtils.getMetadataOperations(Entity.TEST_CASE, stored, patch);
  }

  /**
   * The operations a PATCH of a test case needs. EditAll stands in for the other field operations
   * when the patch also touches a field without one of its own, so EditOwners is kept alongside it
   * for a patch that changes the owners: a Deny rule on EditOwners must refuse it either way.
   */
  public static MetadataOperation[] patchOperations(TestCase stored, JsonPatch patch) {
    Set<MetadataOperation> operations =
        new HashSet<>(JsonPatchUtils.getMetadataOperations(Entity.TEST_CASE, stored, patch));
    if (operations.contains(MetadataOperation.EDIT_ALL)
        && JsonPatchUtils.touchedLocations(patch).stream()
            .anyMatch(
                location ->
                    JsonPatchUtils.getMetadataOperation(location, Entity.TEST_CASE)
                        == MetadataOperation.EDIT_OWNERS)) {
      operations.add(MetadataOperation.EDIT_OWNERS);
    }
    return operations.toArray(new MetadataOperation[0]);
  }

  private static boolean sameIds(List<EntityReference> stored, List<EntityReference> update) {
    Set<UUID> storedIds = new HashSet<>();
    listOrEmpty(stored).forEach(ref -> storedIds.add(ref.getId()));
    Set<UUID> updateIds = new HashSet<>();
    update.forEach(ref -> updateIds.add(ref.getId()));
    return storedIds.equals(updateIds);
  }

  private static ResourceContextInterface tableContext(TestCase testCase) {
    return TestCaseResourceContext.builder()
        .entityLink(EntityLink.parse(testCase.getEntityLink()))
        .build();
  }
}

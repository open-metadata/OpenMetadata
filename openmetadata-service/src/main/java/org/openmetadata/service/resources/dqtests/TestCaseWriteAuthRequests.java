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

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;
import org.openmetadata.service.util.EntityUtil.Fields;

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
   * {@code testCase} must name by its stored FQN.
   */
  public static List<AuthRequest> forUpdate(TestCase testCase) {
    ResourceContextInterface testCaseContext =
        TestCaseResourceContext.builder().name(testCase.getFullyQualifiedName()).build();
    return List.of(
        new AuthRequest(
            new OperationContext(Entity.TABLE, MetadataOperation.EDIT_TESTS),
            tableContext(testCase)),
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.CREATE), testCaseContext),
        new AuthRequest(
            new OperationContext(Entity.TEST_CASE, MetadataOperation.EDIT_ALL), testCaseContext));
  }

  /** Loads the same version that an MCP overwrite later uses for optimistic locking. */
  public static TestCase loadStoredForUpdate(
      final TestCaseRepository repository, final String fqn) {
    TestCase stored;
    try {
      stored = repository.findByName(fqn, Include.ALL, false);
    } catch (EntityNotFoundException e) {
      stored = null;
    }
    if (stored != null) {
      EntityRepository.checkModificationAllowedByLock(stored);
      repository.setFieldsInternal(stored, authorizationAndTagFields(repository));
    }
    return stored;
  }

  /** Checks the effective metadata edits against the saved test case. */
  public static AuthRequest caseEditRequest(
      TestCaseRepository repository, TestCase stored, TestCase update) {
    final Set<MetadataOperation> operations = EnumSet.of(MetadataOperation.EDIT_ALL);
    if (changesOwners(stored, update)) {
      operations.add(MetadataOperation.EDIT_OWNERS);
    }
    if (!tagKeys(stored.getTags()).containsAll(tagKeys(update.getTags()))) {
      operations.add(MetadataOperation.EDIT_TAGS);
    }
    return new AuthRequest(
        new OperationContext(Entity.TEST_CASE, operations.toArray(MetadataOperation[]::new)),
        snapshotContext(repository, stored));
  }

  private static boolean changesOwners(TestCase stored, TestCase update) {
    final Set<UUID> incoming = ownerIds(update.getOwners());
    final Set<UUID> existing = ownerIds(stored.getOwners());
    final boolean change = !incoming.isEmpty() && !existing.equals(incoming);
    final User actor =
        change && !existing.isEmpty() && update.getUpdatedBy() != null
            ? Entity.findEntityByNameOrNull(Entity.USER, update.getUpdatedBy(), Include.ALL)
            : null;
    return change && (actor == null || !Boolean.TRUE.equals(actor.getIsBot()));
  }

  private static Set<UUID> ownerIds(List<EntityReference> owners) {
    final Set<UUID> ownersById =
        listOrEmpty(owners).stream()
            .filter(owner -> owner != null && !Boolean.TRUE.equals(owner.getInherited()))
            .map(EntityReference::getId)
            .collect(Collectors.toSet());
    return ownersById;
  }

  private static Set<String> tagKeys(List<TagLabel> tags) {
    final Set<String> keys =
        listOrEmpty(tags).stream()
            .filter(tag -> tag != null && !TagLabel.LabelType.DERIVED.equals(tag.getLabelType()))
            .map(tag -> tag.getTagFQN() + ":" + tag.getSource())
            .collect(Collectors.toSet());
    return keys;
  }

  private static ResourceContextInterface snapshotContext(
      TestCaseRepository repository, TestCase stored) {
    final TestCase authView = JsonUtils.deepCopy(stored, TestCase.class);
    repository.setInheritedFieldsInternal(authView, authorizationAndTagFields(repository));
    return new ResourceContext<>(Entity.TEST_CASE, authView, repository) {
      @Override
      public List<TagLabel> getTags() {
        return listOrEmpty(authView.getTags());
      }
    };
  }

  private static Fields authorizationAndTagFields(TestCaseRepository repository) {
    final Set<String> fields =
        new HashSet<>(ResourceContext.authorizationFields(repository).getFieldList());
    fields.add(Entity.FIELD_TAGS);
    return new Fields(fields);
  }

  private static ResourceContextInterface tableContext(TestCase testCase) {
    return TestCaseResourceContext.builder()
        .entityLink(EntityLink.parse(testCase.getEntityLink()))
        .build();
  }
}

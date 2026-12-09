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

import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * The permissions a test-case write is checked against under {@code AuthorizationLogic.ANY}, shared
 * by {@code PUT /v1/dataQuality/testCases}, CSV imports and the ODCS contract import so they cannot
 * drift (ADR:2026-10-30-a-test-case-write-is-authorized-as-a-create-or-an-update).
 */
public final class TestCaseWriteAuthRequests {
  private TestCaseWriteAuthRequests() {}

  /**
   * Loads the stored test case for an update check, hydrating only its direct policy and tag fields
   * (without inheritance) so field comparisons treat inherited-to-direct writes as real edits while
   * keeping the exact stored version for optimistic locking. The row is read from the database, not
   * the cache, so the version the write is later bound to is the current one, and a write under a
   * parent whose deletion holds a lock is refused here, as the repository's own update would.
   */
  public static TestCase loadStoredForUpdate(TestCaseRepository repository, String fqn) {
    TestCase stored;
    try {
      stored = repository.findByName(fqn, Include.ALL, false);
    } catch (EntityNotFoundException e) {
      return null;
    }
    EntityRepository.checkModificationAllowedByLock(stored);
    repository.setFieldsInternal(stored, authorizationAndTagFields(repository));
    return stored;
  }

  /**
   * Returns a copy of {@code existing} hydrated with only its direct policy and tag fields, for a
   * caller that already loaded the stored row and will persist through optimistic locking against
   * it.
   */
  public static TestCase hydrateDirectFields(TestCaseRepository repository, TestCase existing) {
    TestCase direct = JsonUtils.deepCopy(existing, TestCase.class);
    repository.setFieldsInternal(direct, authorizationAndTagFields(repository));
    return direct;
  }

  /** Direct (non-inherited) owner references from {@code owners}. */
  public static List<EntityReference> directOwners(List<EntityReference> owners) {
    return listOrEmpty(owners).stream()
        .filter(ref -> ref != null && !Boolean.TRUE.equals(ref.getInherited()))
        .toList();
  }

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
    TestCaseRepository repository =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    TestCase stored = loadStoredForUpdate(repository, testCase.getFullyQualifiedName());
    if (stored == null) {
      throw EntityNotFoundException.byName(testCase.getFullyQualifiedName());
    }
    return forUpdate(stored, testCase);
  }

  /**
   * Update requests built against the exact {@code stored} snapshot that will be saved via
   * optimistic locking. Policy conditions (such as {@code isOwner()} and {@code matchAnyTag(...)})
   * evaluate against the stored test case rather than the parent table.
   */
  public static List<AuthRequest> forUpdate(TestCase stored, TestCase testCase) {
    return forUpdate(stored, testCase, false);
  }

  /**
   * Update requests for a CSV import row against {@code stored}: unlike a regular PUT, an import
   * replaces the test case's direct tags, so tag removals are also authorized.
   */
  public static List<AuthRequest> forImportUpdate(TestCase stored, TestCase testCase) {
    return forUpdate(stored, testCase, true);
  }

  private static List<AuthRequest> forUpdate(
      TestCase stored, TestCase testCase, boolean replaceFields) {
    TestCaseRepository repository =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    ResourceContextInterface testCaseContext = snapshotContext(repository, stored);
    List<MetadataOperation> editOperations = new ArrayList<>();
    editOperations.add(MetadataOperation.EDIT_ALL);
    boolean preserveOwners = !replaceFields && preservesStoredOwners(stored, testCase);
    editOperations.addAll(fieldOperations(stored, testCase, replaceFields, preserveOwners));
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

  static ResourceContextInterface snapshotContext(TestCaseRepository repository, TestCase stored) {
    TestCase authView = JsonUtils.deepCopy(stored, TestCase.class);
    repository.setInheritedFieldsInternal(authView, authorizationAndTagFields(repository));
    return new ResourceContext<>(Entity.TEST_CASE, authView, repository) {
      @Override
      public List<TagLabel> getTags() {
        // Evaluate tag conditions against the authorized snapshot without reloading from storage.
        return listOrEmpty(authView.getTags());
      }
    };
  }

  private static Fields authorizationAndTagFields(TestCaseRepository repository) {
    return ResourceContext.authorizationFields(repository, repository.getFields(Entity.FIELD_TAGS));
  }

  /**
   * The owner and tag operations a PUT of {@code update} needs on {@code stored}: it replaces the
   * direct owners when it names different ones, and adds direct tags the stored test case does not
   * directly have.
   */
  static Set<MetadataOperation> fieldOperations(TestCase stored, TestCase update) {
    return fieldOperations(stored, update, false);
  }

  /**
   * The owner and tag operations an update of {@code stored} needs. Inherited owners and derived
   * tags are stripped before diffing so promoting an inherited assignment to a direct one is
   * authorized as an edit. When {@code replaceFields} is true (CSV import), omitted direct tags and
   * owners are treated as removals rather than preserved.
   */
  static Set<MetadataOperation> fieldOperations(
      TestCase stored, TestCase update, boolean replaceFields) {
    return fieldOperations(stored, update, replaceFields, false);
  }

  /**
   * {@code preserveOwners} mirrors {@code EntityUpdater.updateOwners}: a bot PUT onto a test case
   * that already has direct owners keeps them and discards the owners it sent, so those owners need
   * no EditOwners.
   */
  static Set<MetadataOperation> fieldOperations(
      TestCase stored, TestCase update, boolean replaceFields, boolean preserveOwners) {
    List<EntityReference> storedOwners = directOwners(stored.getOwners());
    List<EntityReference> updateOwners = directOwners(update.getOwners());
    List<TagLabel> storedTags = directTags(stored.getTags());
    List<TagLabel> updateTags = directTags(update.getTags());

    TestCase baseline = JsonUtils.deepCopy(stored, TestCase.class);
    baseline.setOwners(storedOwners);
    baseline.setTags(storedTags);

    TestCase target = JsonUtils.deepCopy(baseline, TestCase.class);
    if (!preserveOwners
        && (replaceFields || !updateOwners.isEmpty())
        && !sameIds(storedOwners, updateOwners)) {
      target.setOwners(updateOwners);
    }

    if (replaceFields) {
      Map<String, TagLabel> storedByKey = new LinkedHashMap<>();
      for (TagLabel tag : storedTags) {
        storedByKey.putIfAbsent(tagKey(tag), tag);
      }
      Set<String> updateKeys = tagKeys(updateTags);
      List<TagLabel> replaced = new ArrayList<>();
      for (TagLabel tag : storedTags) {
        if (updateKeys.contains(tagKey(tag))) {
          replaced.add(tag);
        }
      }
      for (TagLabel tag : updateTags) {
        if (!storedByKey.containsKey(tagKey(tag))) {
          replaced.add(tag);
        }
      }
      target.setTags(replaced);
    } else if (!updateTags.isEmpty()) {
      List<TagLabel> merged = new ArrayList<>(storedTags);
      Set<String> storedKeys = tagKeys(storedTags);
      for (TagLabel tag : updateTags) {
        if (storedKeys.add(tagKey(tag))) {
          merged.add(tag);
        }
      }
      target.setTags(merged);
    }

    JsonPatch patch = JsonUtils.getJsonPatch(baseline, target);
    return patch.toJsonArray().isEmpty()
        ? Set.of()
        : JsonPatchUtils.getMetadataOperations(Entity.TEST_CASE, baseline, patch);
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

  private static List<TagLabel> directTags(List<TagLabel> tags) {
    return listOrEmpty(tags).stream()
        .filter(tag -> tag != null && !TagLabelUtil.isSystemGenerated(tag))
        .toList();
  }

  private static String tagKey(TagLabel tag) {
    TagLabel.TagSource source =
        tag.getSource() != null ? tag.getSource() : TagLabel.TagSource.CLASSIFICATION;
    return tag.getTagFQN() + ":" + source;
  }

  private static Set<String> tagKeys(List<TagLabel> tags) {
    Set<String> keys = new HashSet<>();
    for (TagLabel tag : tags) {
      keys.add(tagKey(tag));
    }
    return keys;
  }

  /** Whether the repository would keep the stored owners of a PUT made by a bot, as it does. */
  private static boolean preservesStoredOwners(TestCase stored, TestCase update) {
    boolean preserves = false;
    if (update.getUpdatedBy() != null && !directOwners(stored.getOwners()).isEmpty()) {
      try {
        User author = Entity.getEntityByName(Entity.USER, update.getUpdatedBy(), "", Include.ALL);
        preserves = Boolean.TRUE.equals(author.getIsBot());
      } catch (EntityNotFoundException e) {
        preserves = false;
      }
    }
    return preserves;
  }

  private static boolean sameIds(List<EntityReference> stored, List<EntityReference> update) {
    boolean allHaveIds =
        Stream.concat(stored.stream(), update.stream()).allMatch(ref -> ref.getId() != null);
    return allHaveIds
        && stored.stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet())
            .equals(update.stream().map(EntityReference::getId).collect(Collectors.toSet()));
  }

  private static ResourceContextInterface tableContext(TestCase testCase) {
    return TestCaseResourceContext.builder()
        .entityLink(EntityLink.parse(testCase.getEntityLink()))
        .build();
  }
}

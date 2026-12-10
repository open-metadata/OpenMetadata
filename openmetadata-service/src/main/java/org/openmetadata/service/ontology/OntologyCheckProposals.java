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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposal;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposalState;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.tasks.TestCaseSuggestion;
import org.openmetadata.service.util.EntityUtil.Fields;

/**
 * Sets how each check of a class stands as a test on its table: accepted when a test generated from
 * it exists, proposed while a suggestion is open, rejected when the latest one was, else none. A
 * reference is left out when the caller may not view the task or the test case, so the state alone
 * never reveals what the caller cannot see (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 */
final class OntologyCheckProposals {
  private static final int ID_CHUNK = 500;
  private static final Fields WITH_RESULT = new Fields(Set.of(Entity.TEST_CASE_RESULT));

  private final CollectionDAO dao;
  private final OntologyBindingAccess catalog;

  OntologyCheckProposals(final CollectionDAO dao, final OntologyBindingAccess catalog) {
    this.dao = dao;
    this.catalog = catalog;
  }

  /** What exists for the checks of one class, keyed by check identity, and what the caller sees. */
  private record Held(
      Map<String, TestCase> tests,
      Map<String, Task> tasks,
      Set<UUID> viewableTests,
      Set<UUID> viewableTasks) {}

  void mark(final Access access, final UUID classId, final List<OntologyCheckedShape> shapes) {
    final Held held = held(access, classId);
    for (final OntologyCheckedShape shape : shapes) {
      for (final OntologyCheckedConstraint constraint : listOrEmpty(shape.getConstraints())) {
        for (final OntologyCheckedPart part : listOrEmpty(constraint.getParts())) {
          for (final OntologyShapeCheck check : listOrEmpty(part.getChecks())) {
            check.setProposal(proposal(held, check.getIdentity()));
          }
        }
      }
    }
  }

  /**
   * Reads the tests and the tasks of the class by id list, one call each, and the latest results
   * with the tests, so the statements do not grow with the checks.
   */
  private Held held(final Access access, final UUID classId) {
    final TestCaseRepository tests =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final Map<String, TestCase> liveTests = new HashMap<>();
    final List<UUID> testIds =
        dao.testCaseDAO().findGeneratedIdsOfClass(classId.toString()).stream()
            .map(UUID::fromString)
            .toList();
    for (final List<UUID> chunk : chunks(testIds)) {
      for (final TestCase test : tests.get(null, chunk, WITH_RESULT, Include.ALL)) {
        final TestCaseGeneratedBy by = test.getGeneratedBy();
        if (by != null
            && classId.equals(by.getClass_().getId())
            && !Boolean.TRUE.equals(test.getDeleted())) {
          liveTests.put(by.getIdentity(), test);
        }
      }
    }
    final Map<String, Task> byIdentity = new HashMap<>();
    final List<UUID> taskIds =
        dao.taskDAO().findTestCaseSuggestionIdsOfClass(classId.toString()).stream()
            .map(UUID::fromString)
            .toList();
    for (final List<UUID> chunk : chunks(taskIds)) {
      for (final Task task : tasks.get(null, chunk, Fields.EMPTY_FIELDS, Include.ALL)) {
        final TestCaseGeneratedBy by =
            TestCaseSuggestion.proposalOf(JsonUtils.valueToTree(task.getPayload()))
                .getGeneratedBy();
        if (classId.equals(by.getClass_().getId())) {
          byIdentity.merge(by.getIdentity(), task, OntologyCheckProposals::stronger);
        }
      }
    }
    return new Held(
        liveTests,
        byIdentity,
        viewable(access, Entity.TEST_CASE, liveTests.values().stream().map(TestCase::getId)),
        viewable(access, Entity.TASK, byIdentity.values().stream().map(Task::getId)));
  }

  /** The ids among {@code ids} that the caller may view, one read for all of them. */
  private Set<UUID> viewable(
      final Access access, final String type, final java.util.stream.Stream<UUID> ids) {
    final Set<UUID> viewable = new HashSet<>();
    for (final List<UUID> chunk : chunks(ids.distinct().toList())) {
      viewable.addAll(catalog.viewable(access, type, chunk).keySet());
    }
    return viewable;
  }

  private static <T> List<List<T>> chunks(final List<T> all) {
    final List<List<T>> chunks = new ArrayList<>();
    for (int from = 0; from < all.size(); from += ID_CHUNK) {
      chunks.add(all.subList(from, Math.min(all.size(), from + ID_CHUNK)));
    }
    return chunks;
  }

  /** An open task outranks a closed one, and a later one an earlier one. */
  private static Task stronger(final Task left, final Task right) {
    final boolean leftOpen = open(left);
    final boolean rightOpen = open(right);
    if (leftOpen != rightOpen) {
      return leftOpen ? left : right;
    }
    return left.getUpdatedAt() >= right.getUpdatedAt() ? left : right;
  }

  private static boolean open(final Task task) {
    return task.getStatus() == TaskEntityStatus.Open
        || task.getStatus() == TaskEntityStatus.InProgress
        || task.getStatus() == TaskEntityStatus.Pending;
  }

  private OntologyShapeCheckProposal proposal(final Held held, final String identity) {
    final TestCase test = held.tests().get(identity);
    if (test != null) {
      return accepted(held, test);
    }
    final Task task = held.tasks().get(identity);
    if (task != null && open(task)) {
      return withTask(held, task, OntologyShapeCheckProposalState.PROPOSED);
    }
    if (task != null && task.getStatus() == TaskEntityStatus.Rejected) {
      return withTask(held, task, OntologyShapeCheckProposalState.REJECTED);
    }
    return new OntologyShapeCheckProposal().withState(OntologyShapeCheckProposalState.NONE);
  }

  private static OntologyShapeCheckProposal withTask(
      final Held held, final Task task, final OntologyShapeCheckProposalState state) {
    final OntologyShapeCheckProposal proposal = new OntologyShapeCheckProposal().withState(state);
    if (held.viewableTasks().contains(task.getId())) {
      proposal.setTask(task.getEntityReference());
    }
    return proposal;
  }

  private static OntologyShapeCheckProposal accepted(final Held held, final TestCase test) {
    final OntologyShapeCheckProposal proposal =
        new OntologyShapeCheckProposal().withState(OntologyShapeCheckProposalState.ACCEPTED);
    if (!held.viewableTests().contains(test.getId())) {
      return proposal;
    }
    proposal.setTestCase(test.getEntityReference());
    final TestCaseResult latest = test.getTestCaseResult();
    if (latest != null) {
      proposal.setLatestResultStatus(latest.getTestCaseStatus());
      proposal.setLatestResultTimestamp(latest.getTimestamp());
    }
    return proposal;
  }
}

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

package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mockStatic;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.MockedStatic;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.JdbiSqlLoggerRegistry;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskReviewVote;
import org.openmetadata.schema.type.TaskReviewVoteDecision;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.ontology.OntologyReleaseReviewReader.View;
import org.openmetadata.service.ontology.OntologyReview;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Lists release reviews the way {@code GET /v1/ontologies/reviews} does, over approval tasks stored
 * the way {@link TaskRepository#storeEntity} stores them: {@code about} and the people on the task
 * live in relationship rows, not in the task JSON.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyReleaseReviewListIT {
  private static final int DEFAULT_PAGE_SIZE = 25;

  @Test
  void eachViewListsTheCallersOpenReviewsNewestFirst(TestNamespace ns) {
    withReviews(
        ns,
        reviews -> {
          User requester = reviews.user("requester");
          User alice = reviews.user("alice");
          User bob = reviews.user("bob");
          reviews.inReview(
              "voted", requester, List.of(alice, bob), List.of(bob), List.of(approval(alice)));
          reviews.inReview(
              "unvoted", requester, List.of(alice, bob), List.of(alice, bob), List.of());

          Listing assigned = reviews.listing(View.ASSIGNED, alice);

          assertAll(
              () -> assertEquals(List.of("unvoted", "voted"), assigned.releases()),
              () -> assertEquals(List.of(Set.of("unvoted", "voted")), assigned.releasesRead()),
              () -> assertEquals(List.of("unvoted"), reviews.list(View.PENDING, alice)),
              () ->
                  assertEquals(List.of("unvoted", "voted"), reviews.list(View.CREATED, requester)));
        });
  }

  @Test
  void theCallersGlossaryApprovalsAreNeverReadToListTheirReleaseReview(TestNamespace ns) {
    withReviews(
        ns,
        reviews -> {
          User requester = reviews.user("requester");
          User steward = reviews.user("steward");
          UUID customer = reviews.glossaryApproval("customer", requester, steward);
          UUID account = reviews.glossaryApproval("account", requester, steward);
          UUID review =
              reviews.inReview("release", requester, List.of(steward), List.of(steward), List.of());
          Set<UUID> tasks = Set.of(customer, account, review);

          Listing pending = reviews.listing(View.PENDING, steward);
          Listing created = reviews.listing(View.CREATED, requester);

          assertAll(
              () -> assertEquals(List.of("release"), pending.releases()),
              () -> assertEquals(Set.of(review), pending.tasksRead(tasks)),
              () -> assertEquals(List.of("release"), created.releases()),
              () -> assertEquals(Set.of(review), created.tasksRead(tasks)));
        });
  }

  @Test
  void aSupersededReviewTaskIsNotListed(TestNamespace ns) {
    withReviews(
        ns,
        reviews -> {
          User requester = reviews.user("requester");
          User steward = reviews.user("steward");
          UUID current =
              reviews.inReview("release", requester, List.of(steward), List.of(steward), List.of());
          reviews.supersededBy(current, requester, List.of(steward));

          assertAll(
              () ->
                  assertEquals(
                      List.of(new Row("release", current)), reviews.rows(View.ASSIGNED, steward)),
              () ->
                  assertEquals(
                      List.of(new Row("release", current)), reviews.rows(View.PENDING, steward)));
        });
  }

  @Test
  void anOntologyFilterListsOnlyThatOntologysReviewsInEachView(TestNamespace ns) {
    withReviews(
        ns,
        reviews -> {
          User requester = reviews.user("requester");
          User alice = reviews.user("alice");
          Ontology other = reviews.anotherOntology("other");
          reviews.inReview("here", requester, List.of(alice), List.of(alice), List.of());
          reviews.inReview(other, "there", requester, List.of(alice), List.of(alice), List.of());

          assertAll(
              () -> assertEquals(List.of("there"), reviews.list(View.ASSIGNED, alice, other)),
              () -> assertEquals(List.of("there"), reviews.list(View.PENDING, alice, other)),
              () -> assertEquals(List.of("there"), reviews.list(View.CREATED, requester, other)),
              () ->
                  assertEquals(List.of("there", "here"), reviews.list(View.ASSIGNED, alice, null)));
        });
  }

  @Test
  void anArchivedOntologysOpenReviewIsNotListed(TestNamespace ns) {
    withReviews(
        ns,
        reviews -> {
          User requester = reviews.user("requester");
          User alice = reviews.user("alice");
          Ontology archived = reviews.anotherOntology("archived", true);
          reviews.inReview("live", requester, List.of(alice), List.of(alice), List.of());
          reviews.inReview(archived, "gone", requester, List.of(alice), List.of(alice), List.of());

          assertAll(
              () -> assertEquals(List.of("live"), reviews.list(View.ASSIGNED, alice)),
              () -> assertEquals(List.of("live"), reviews.list(View.PENDING, alice)),
              () -> assertEquals(List.of("live"), reviews.list(View.CREATED, requester)),
              () -> assertEquals(List.of(), reviews.list(View.ASSIGNED, alice, archived)));
        });
  }

  private static TaskReviewVote approval(User voter) {
    return new TaskReviewVote()
        .withVoter(voter.getEntityReference())
        .withAssignee(voter.getEntityReference())
        .withDecision(TaskReviewVoteDecision.Approved)
        .withStage("approval")
        .withTimestamp(1L);
  }

  /**
   * Users, ontologies, releases and tasks of the test's own on the server's database. The caller of
   * each listing is one of those users, so only the test's own reviews can match. The mocked subject
   * lookup is bound to the test thread only.
   */
  private static void withReviews(TestNamespace ns, Consumer<Reviews> test) {
    try (MockedStatic<SubjectContext> subjects = mockStatic(SubjectContext.class)) {
      test.accept(
          new Reviews(
              ns,
              subjects,
              (OntologyReleaseRepository) Entity.getEntityRepository(Entity.ONTOLOGY_RELEASE),
              (TaskRepository) Entity.getEntityRepository(Entity.TASK)));
    }
  }

  private record Row(String release, UUID task) {}

  private record Listing(List<String> releases, List<String> statements, Map<UUID, String> labels) {
    /** A task counts as read when any statement of the listing names or binds its id. */
    Set<UUID> tasksRead(Set<UUID> tasks) {
      return tasks.stream()
          .filter(
              task ->
                  statements.stream().anyMatch(statement -> statement.contains(task.toString())))
          .collect(Collectors.toSet());
    }

    /**
     * Each statement that reads release rows, as the releases it names or binds. Resolving a task's
     * {@code about} reads only a release's name columns, so that lookup does not count.
     */
    List<Set<String>> releasesRead() {
      return statements.stream()
          .filter(statement -> statement.contains("json FROM ontology_release_entity"))
          .map(
              statement ->
                  labels.entrySet().stream()
                      .filter(release -> statement.contains(release.getKey().toString()))
                      .map(Map.Entry::getValue)
                      .collect(Collectors.toSet()))
          .toList();
    }
  }

  private static final class Reviews {
    private final TestNamespace ns;
    private final String run;
    private final Map<UUID, String> labels = new HashMap<>();
    private final Map<UUID, OntologyRelease> releasesByTask = new HashMap<>();
    private final MockedStatic<SubjectContext> subjects;
    private final OntologyReleaseRepository releases;
    private final TaskRepository tasks;
    private final Ontology ontology;
    private Glossary glossary;
    private long revision;

    private Reviews(
        TestNamespace ns,
        MockedStatic<SubjectContext> subjects,
        OntologyReleaseRepository releases,
        TaskRepository tasks) {
      this.ns = ns;
      this.run = ns.shortPrefix(ns.uniqueShortId());
      this.subjects = subjects;
      this.releases = releases;
      this.tasks = tasks;
      ontology =
          new Ontology()
              .withId(UUID.randomUUID())
              .withName("Reviews" + run)
              .withFullyQualifiedName("Reviews" + run)
              .withIri(URI.create("https://example.org/reviews/" + run))
              .withNamespace(URI.create("https://example.org/reviews/" + run + "/"))
              .withVersion(0.1)
              .withUpdatedAt(1L)
              .withUpdatedBy("admin");
      Entity.getCollectionDAO().ontologyEntityDAO().insert(ontology, ontology.getName());
    }

    User user(String label) {
      String name = label + run;
      User user =
          new User()
              .withId(UUID.randomUUID())
              .withName(name)
              .withFullyQualifiedName(name)
              .withEmail(name + "@example.org")
              .withIsBot(false)
              .withTeams(List.of())
              .withVersion(0.1)
              .withUpdatedAt(1L)
              .withUpdatedBy("admin");
      Entity.getCollectionDAO().userDAO().insert(user, name);
      subjects
          .when(() -> SubjectContext.getSubjectContext(name))
          .thenReturn(new SubjectContext(user, null));
      return user;
    }

    UUID inReview(
        String label,
        User requester,
        List<User> reviewers,
        List<User> assignees,
        List<TaskReviewVote> votes) {
      return inReview(ontology, label, requester, reviewers, assignees, votes);
    }

    Ontology anotherOntology(String label) {
      return anotherOntology(label, false);
    }

    Ontology anotherOntology(String label, boolean deleted) {
      Ontology other =
          new Ontology()
              .withId(UUID.randomUUID())
              .withName(label + run)
              .withFullyQualifiedName(label + run)
              .withIri(URI.create("https://example.org/" + label + "/" + run))
              .withNamespace(URI.create("https://example.org/" + label + "/" + run + "/"))
              .withDeleted(deleted)
              .withVersion(0.1)
              .withUpdatedAt(1L)
              .withUpdatedBy("admin");
      Entity.getCollectionDAO().ontologyEntityDAO().insert(other, other.getName());
      return other;
    }

    UUID inReview(
        Ontology target,
        String label,
        User requester,
        List<User> reviewers,
        List<User> assignees,
        List<TaskReviewVote> votes) {
      UUID taskId = UUID.randomUUID();
      revision++;
      OntologyRelease release =
          new OntologyRelease()
              .withId(UUID.randomUUID())
              .withName(label + run)
              .withFullyQualifiedName(label + run)
              .withOntology(target.getEntityReference())
              .withReleaseRevision(revision)
              .withSourceWorkingRevision(0L)
              .withVersion(0.1)
              .withUpdatedAt(revision)
              .withUpdatedBy("admin")
              .withEntityStatus(EntityStatus.IN_REVIEW)
              .withReviewAuthor(requester.getName())
              .withReviewTask(taskId);
      Entity.getCollectionDAO().ontologyReleaseDAO().insert(release, release.getName());
      labels.put(release.getId(), label);
      releasesByTask.put(taskId, release);
      store(
          openApproval(taskId, requester)
              .withOntologyReview(OntologyReview.target(release))
              .withReviewVotes(votes),
          release.getEntityReference(),
          requester,
          reviewers,
          assignees);
      return taskId;
    }

    /**
     * Stores another open approval task about the release that {@code current} reviews: an earlier
     * review that {@code current} superseded and that nobody closed.
     */
    void supersededBy(UUID current, User requester, List<User> reviewers) {
      OntologyRelease release = releasesByTask.get(current);
      store(
          openApproval(UUID.randomUUID(), requester)
              .withOntologyReview(OntologyReview.target(release)),
          release.getEntityReference(),
          requester,
          reviewers,
          reviewers);
    }

    /**
     * The glossary and its term go through the API: a term row stored without its glossary would
     * break every listing of glossary terms on the shared server.
     */
    UUID glossaryApproval(String label, User requester, User steward) {
      if (glossary == null) {
        glossary = GlossaryTestFactory.createSimple(ns);
      }
      GlossaryTerm term = GlossaryTermTestFactory.createWithName(ns, glossary, label);
      UUID taskId = UUID.randomUUID();
      store(
          openApproval(taskId, requester),
          term.getEntityReference().withType(Entity.GLOSSARY_TERM),
          requester,
          List.of(steward),
          List.of(steward));
      return taskId;
    }

    List<String> list(View view, User caller) {
      return list(view, caller, null);
    }

    List<String> list(View view, User caller, Ontology filter) {
      return rows(view, caller, filter == null ? null : filter.getId()).stream()
          .map(Row::release)
          .toList();
    }

    List<Row> rows(View view, User caller) {
      return rows(view, caller, null);
    }

    List<Row> rows(View view, User caller, UUID ontologyId) {
      return releases
          .listReviews(view, caller.getName(), ontologyId, DEFAULT_PAGE_SIZE, null, release -> true)
          .getData()
          .stream()
          .map(review -> new Row(labels.get(review.getRelease().getId()), review.getTask().getId()))
          .toList();
    }

    /** The statements of this thread only: a listing runs on its caller's thread. */
    Listing listing(View view, User caller) {
      Thread owner = Thread.currentThread();
      List<String> executed = new CopyOnWriteArrayList<>();
      SqlLogger recorder =
          new SqlLogger() {
            @Override
            public void logBeforeExecution(StatementContext context) {
              if (Thread.currentThread() == owner) {
                executed.add(context.getRenderedSql() + " " + context.getBinding());
              }
            }
          };
      try (var ignored = JdbiSqlLoggerRegistry.register(Entity.getJdbi(), recorder)) {
        return new Listing(list(view, caller), executed, Map.copyOf(labels));
      }
    }

    private static Task openApproval(UUID taskId, User requester) {
      return new Task()
          .withId(taskId)
          .withName("Approval " + taskId)
          .withTaskId("TASK-" + taskId.toString().substring(0, 13))
          .withCategory(TaskCategory.Approval)
          .withType(TaskEntityType.RequestApproval)
          .withStatus(TaskEntityStatus.Open)
          .withCreatedById(requester.getId().toString())
          .withVersion(0.1)
          .withCreatedAt(1L)
          .withUpdatedAt(1L)
          .withUpdatedBy(requester.getName());
    }

    private void store(
        Task task,
        EntityReference about,
        User requester,
        List<User> reviewers,
        List<User> assignees) {
      tasks.setFullyQualifiedName(task);
      Entity.getCollectionDAO()
          .taskDAO()
          .insertTask(
              task.getId().toString(), JsonUtils.pojoToJson(task), task.getFullyQualifiedName());
      relate(about, task, Relationship.MENTIONED_IN);
      relate(requester.getEntityReference(), task, Relationship.CREATED);
      reviewers.forEach(
          reviewer -> relate(reviewer.getEntityReference(), task, Relationship.REVIEWS));
      assignees.forEach(
          assignee -> relate(assignee.getEntityReference(), task, Relationship.ASSIGNED_TO));
    }

    private void relate(EntityReference from, Task task, Relationship relation) {
      tasks.addRelationship(from.getId(), task.getId(), from.getType(), Entity.TASK, relation);
    }
  }
}

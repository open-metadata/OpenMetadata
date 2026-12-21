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
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.WebApplicationException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.TestCaseGeneratedByBinding;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.SuggestionPayload;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TestCaseProposal;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Binding;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.CancelTask;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Checks;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Compiled;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.CreateTask;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.DeleteTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Held;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Proposed;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Refused;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.ReplaceTask;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.RestoreTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.TaskState;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.TestState;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.UpdateTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Wanted;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Write;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyShapeCheckAnswer.Generated;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Asked;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Read;
import org.openmetadata.service.ontology.OntologyVersion.Release;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.tasks.TestCaseSuggestion;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Brings the tests of shape checks, and the suggestions that propose them, in line with the active
 * release and the table bindings (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
 *
 * <p>It compiles the checks of each class in scope once, for no caller: the compile is the same for
 * everyone, so it reads every shape, property and table and masks nothing. {@link
 * OntologyCheckReconciliation} turns what it found, the test cases that carry {@code generatedBy}
 * and the suggestion tasks of type {@code TestCase} into the writes, and this class makes them. A
 * class whose compile refuses is left as it is.
 */
@Slf4j
public final class OntologyCheckReconciler {
  private static final String REASONING =
      "The records of the class break a constraint of a shape that targets it";
  private static final int ID_CHUNK = 500;
  private static final Access NO_CALLER = new Access(null, null);
  private static final String NAME_PREFIX = "shapeCheck_";
  private static final int NAME_IDENTITY_LENGTH = 16;
  private static final int NAME_SUFFIX_LENGTH = 8;
  private static final String DELETE_AS = WorkflowEventConsumer.GOVERNANCE_BOT;

  private final CollectionDAO dao;
  private final OntologyConceptBindingStore store;
  private final OntologyBindingAccess catalog;
  private final OntologyShapeCheckReader reader;
  private final Authorizer authorizer;

  public OntologyCheckReconciler(final CollectionDAO dao, final Authorizer authorizer) {
    this.dao = dao;
    this.store =
        new OntologyConceptBindingStore(dao, OntologyConceptBindingStore.registeredAssetTables());
    this.catalog = OntologyBindingAccess.unrestricted(Entity::getEntityRepository);
    this.reader = new OntologyShapeCheckReader(store, catalog);
    this.authorizer = authorizer;
  }

  /**
   * What a run covers: every class of the ontology that a shape targets or that has a generated
   * test or an open proposal, or the named classes with every class whose checks list a binding of
   * one of them.
   */
  record Scope(boolean all, Set<UUID> classes) {
    static Scope everything() {
      return new Scope(true, Set.of());
    }

    static Scope of(final Set<UUID> classes) {
      return new Scope(false, Set.copyOf(classes));
    }

    Scope merge(final Scope other) {
      if (all || other.all) {
        return everything();
      }
      final Set<UUID> merged = new LinkedHashSet<>(classes);
      merged.addAll(other.classes);
      return of(merged);
    }
  }

  /** The writes a run made, by kind, and the failures it counted as refused. */
  public record Outcome(
      int created,
      int replaced,
      int cancelled,
      int updated,
      int restored,
      int deleted,
      int refused) {
    static final Outcome NONE = new Outcome(0, 0, 0, 0, 0, 0, 0);

    public int writes() {
      return created + replaced + cancelled + updated + restored + deleted;
    }

    Outcome plus(final Outcome other) {
      return new Outcome(
          created + other.created,
          replaced + other.replaced,
          cancelled + other.cancelled,
          updated + other.updated,
          restored + other.restored,
          deleted + other.deleted,
          refused + other.refused);
    }

    /** What the writes that were made add up to, by kind. */
    static Outcome tally(final List<Write> made, final int refused) {
      return made.stream()
          .map(Outcome::one)
          .reduce(new Outcome(0, 0, 0, 0, 0, 0, refused), Outcome::plus);
    }

    private static Outcome one(final Write write) {
      return switch (write) {
        case CreateTask ignored -> new Outcome(1, 0, 0, 0, 0, 0, 0);
        case ReplaceTask ignored -> new Outcome(0, 1, 0, 0, 0, 0, 0);
        case CancelTask ignored -> new Outcome(0, 0, 1, 0, 0, 0, 0);
        case UpdateTest ignored -> new Outcome(0, 0, 0, 1, 0, 0, 0);
        case RestoreTest ignored -> new Outcome(0, 0, 0, 0, 1, 0, 0);
        case DeleteTest ignored -> new Outcome(0, 0, 0, 0, 0, 1, 0);
      };
    }
  }

  /** What one class compiled to, with what a task or a test needs to be written from it. */
  record Planned(
      Wanted wanted,
      Generated generated,
      EntityReference classReference,
      EntityReference shapeReference,
      URI classIri) {}

  record Found(Compiled decision, Map<String, Planned> byIdentity) {}

  private record Existing(
      Map<UUID, Held> tests, Map<UUID, Proposed> tasks, Map<UUID, String> classFqns) {}

  Outcome run(final UUID ontologyId, final Scope scope, final String user) {
    Outcome result = Outcome.NONE;
    try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
      final Optional<Release> active = activeRelease(ontologyId);
      if (active.isPresent()) {
        final Existing existing = loadExisting();
        final Set<UUID> classes = classesOf(ontologyId, active.get(), scope, existing);
        final Map<UUID, Found> found = new LinkedHashMap<>();
        classes.forEach(id -> found.put(id, compile(ontologyId, active.get(), id)));
        final Map<UUID, Compiled> decisions = new LinkedHashMap<>();
        found.forEach((id, one) -> decisions.put(id, one.decision()));
        final List<Write> writes =
            OntologyCheckReconciliation.decide(
                decisions,
                List.copyOf(existing.tests().values()),
                List.copyOf(existing.tasks().values()));
        result = execute(ontologyId, user, writes, found, existing.tests(), existing.tasks());
      }
    }
    return result;
  }

  private Existing loadExisting() {
    final Map<UUID, String> classFqns = new LinkedHashMap<>();
    final Map<UUID, Held> tests = generatedTests(classFqns);
    final Map<UUID, Proposed> tasks = suggestions(classFqns);
    return new Existing(tests, tasks, classFqns);
  }

  private Optional<Release> activeRelease(final UUID ontologyId) {
    final var state = dao.ontologyStateDAO().get(ontologyId);
    if (state == null || state.getActiveReleaseId() == null) {
      return Optional.empty();
    }
    final var ontology = dao.ontologyEntityDAO().findEntityById(ontologyId);
    if (Boolean.TRUE.equals(ontology.getDeleted())) {
      return Optional.empty();
    }
    return Optional.of((Release) OntologyVersion.release(dao, ontology.getEntityReference()));
  }

  // ---- what exists -------------------------------------------------------------------------

  private Map<UUID, Held> generatedTests(final Map<UUID, String> classFqns) {
    final TestCaseRepository repository =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    final List<UUID> ids =
        dao.testCaseDAO().findGeneratedIds().stream().map(UUID::fromString).toList();
    final Map<UUID, Held> held = new LinkedHashMap<>();
    for (final List<UUID> chunk : chunks(ids)) {
      for (final TestCase test : repository.get(null, chunk, Fields.EMPTY_FIELDS, Include.ALL)) {
        final TestCaseGeneratedBy by = test.getGeneratedBy();
        recordClassFqn(classFqns, by);
        held.put(
            test.getId(),
            new Held(
                test.getId(),
                by.getClass_().getId(),
                test.getName(),
                by.getIdentity(),
                by.getContentDigest(),
                bindings(by.getReadBindings()),
                testState(test)));
      }
    }
    return held;
  }

  /** The reconcile deletes as the governance bot, so a delete by anyone else is a person's. */
  private static TestState testState(final TestCase test) {
    if (!Boolean.TRUE.equals(test.getDeleted())) {
      return TestState.LIVE;
    }
    return DELETE_AS.equals(test.getUpdatedBy())
        ? TestState.DELETED_BY_RECONCILE
        : TestState.DELETED_BY_PERSON;
  }

  private Map<UUID, Proposed> suggestions(final Map<UUID, String> classFqns) {
    final TaskRepository repository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final List<UUID> ids =
        dao.taskDAO().findTestCaseSuggestionIds().stream().map(UUID::fromString).toList();
    final Map<UUID, Proposed> proposed = new LinkedHashMap<>();
    for (final List<UUID> chunk : chunks(ids)) {
      for (final Task task : repository.get(null, chunk, Fields.EMPTY_FIELDS, Include.ALL)) {
        proposalOf(task)
            .ifPresent(
                proposal -> {
                  final TestCaseGeneratedBy by = proposal.getGeneratedBy();
                  recordClassFqn(classFqns, by);
                  proposed.put(
                      task.getId(),
                      new Proposed(
                          task.getId(),
                          by.getClass_().getId(),
                          by.getIdentity(),
                          by.getContentDigest(),
                          bindings(by.getReadBindings()),
                          stateOf(task),
                          proposal.getTestCase().getName()));
                });
      }
    }
    return proposed;
  }

  private static void recordClassFqn(
      final Map<UUID, String> classFqns, final TestCaseGeneratedBy by) {
    if (by != null && by.getClass_() != null && by.getClass_().getId() != null) {
      final String fqn =
          !nullOrEmpty(by.getClass_().getFullyQualifiedName())
              ? by.getClass_().getFullyQualifiedName()
              : (by.getShape() == null ? null : by.getShape().getFullyQualifiedName());
      if (!nullOrEmpty(fqn)) {
        classFqns.putIfAbsent(by.getClass_().getId(), fqn);
      }
    }
  }

  private static Optional<TestCaseProposal> proposalOf(final Task task) {
    try {
      return Optional.of(TestCaseSuggestion.proposalOf(JsonUtils.valueToTree(task.getPayload())));
    } catch (RuntimeException unreadable) {
      LOG.warn("[OntologyChecks] Task {} holds no readable test case proposal", task.getId());
      return Optional.empty();
    }
  }

  private static TaskState stateOf(final Task task) {
    return switch (task.getStatus()) {
      case Open, InProgress, Pending -> TaskState.OPEN;
      case Rejected -> TaskState.REJECTED;
      case Approved, Completed -> TaskState.APPROVED;
      default -> TaskState.OTHER;
    };
  }

  private static List<Binding> bindings(final List<TestCaseGeneratedByBinding> read) {
    return listOrEmpty(read).stream()
        .map(b -> new Binding(b.getConceptId(), b.getAssetId(), b.getRevision()))
        .toList();
  }

  private static <T> List<List<T>> chunks(final List<T> all) {
    final List<List<T>> chunks = new ArrayList<>();
    for (int from = 0; from < all.size(); from += ID_CHUNK) {
      chunks.add(all.subList(from, Math.min(all.size(), from + ID_CHUNK)));
    }
    return chunks;
  }

  // ---- which classes -----------------------------------------------------------------------

  private Set<UUID> classesOf(
      final UUID ontologyId, final Release active, final Scope scope, final Existing existing) {
    final Set<UUID> classes = new LinkedHashSet<>();
    if (scope.all()) {
      classes.addAll(shapeTargets(ontologyId, active));
      existing.tests().values().forEach(test -> classes.add(test.classId()));
      existing.tasks().values().forEach(task -> classes.add(task.classId()));
    } else {
      classes.addAll(scope.classes());
      existing.tests().values().stream()
          .filter(test -> mentions(test.readBindings(), scope.classes()))
          .forEach(test -> classes.add(test.classId()));
      existing.tasks().values().stream()
          .filter(task -> mentions(task.readBindings(), scope.classes()))
          .forEach(task -> classes.add(task.classId()));
    }
    return inOntology(ontologyId, active.ontologyName(), classes, existing.classFqns());
  }

  private static boolean mentions(final List<Binding> bindings, final Set<UUID> classes) {
    return bindings.stream().anyMatch(binding -> classes.contains(binding.conceptId()));
  }

  /** The classes of the ontology that a shape of the active release targets. */
  private Set<UUID> shapeTargets(final UUID ontologyId, final Release active) {
    final Set<URI> targets = new LinkedHashSet<>();
    String after = "";
    List<org.openmetadata.schema.type.OntologyReleaseMember> page;
    do {
      page =
          dao.ontologyReleaseDAO()
              .listMembers(
                  active.release().getId(),
                  MemberKind.SHAPE.value(),
                  after,
                  OntologyVersion.SHAPE_MEMBERS_READ);
      for (final var member : page) {
        final OntologyShape shape =
            (OntologyShape) OntologyReleaseReader.definition(active.release(), member);
        if (shape.getTargetConcept() != null) {
          targets.add(shape.getTargetConcept());
        }
        after = member.getMemberId().toString();
      }
    } while (page.size() == OntologyVersion.SHAPE_MEMBERS_READ);
    return targets.isEmpty()
        ? Set.of()
        : active.classesNamed(store, ontologyId, targets).stream()
            .map(OntologyConcept::getId)
            .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /**
   * Keeps only classes belonging to {@code ontologyId}: persisted concepts are matched by ontology
   * id, while hard-deleted concepts (absent from the table) are kept only when their recorded FQN
   * belongs to {@code ontologyFqn}, so one ontology's reconcile never deletes orphaned tests of
   * another hard-deleted ontology
   * (ADR:2026-12-01-a-shape-check-reaches-its-table-as-a-proposed-test).
   */
  private Set<UUID> inOntology(
      final UUID ontologyId,
      final String ontologyFqn,
      final Set<UUID> classes,
      final Map<UUID, String> classFqns) {
    final List<OntologyConcept> persisted = new ArrayList<>();
    for (final List<UUID> chunk : chunks(List.copyOf(classes))) {
      persisted.addAll(dao.ontologyConceptDAO().findEntitiesByIds(chunk, Include.ALL));
    }
    return filterClassesInOntology(ontologyId, ontologyFqn, classes, persisted, classFqns);
  }

  static Set<UUID> filterClassesInOntology(
      final UUID ontologyId,
      final String ontologyFqn,
      final Set<UUID> classes,
      final List<OntologyConcept> persisted,
      final Map<UUID, String> classFqns) {
    final Map<UUID, UUID> persistedOntologyByClass = new LinkedHashMap<>();
    for (final OntologyConcept row : persisted) {
      if (row.getId() != null && row.getOntology() != null) {
        persistedOntologyByClass.put(row.getId(), row.getOntology().getId());
      }
    }
    final String expectedOntologyName =
        nullOrEmpty(ontologyFqn) ? null : FullyQualifiedName.unquoteName(ontologyFqn);
    final Set<UUID> kept = new LinkedHashSet<>();
    for (final UUID classId : classes) {
      final UUID persistedOntology = persistedOntologyByClass.get(classId);
      final boolean belongs =
          persistedOntology != null
              ? ontologyId.equals(persistedOntology)
              : fqnBelongsToOntology(classFqns.get(classId), expectedOntologyName);
      if (belongs) {
        kept.add(classId);
      }
    }
    return kept;
  }

  private static boolean fqnBelongsToOntology(
      final String classFqn, final String expectedOntologyName) {
    boolean belongs = false;
    if (!nullOrEmpty(classFqn) && !nullOrEmpty(expectedOntologyName)) {
      final String[] parts = FullyQualifiedName.split(classFqn);
      belongs =
          parts.length >= 2
              && expectedOntologyName.equals(FullyQualifiedName.unquoteName(parts[0]));
    }
    return belongs;
  }

  // ---- the compile -------------------------------------------------------------------------

  private Found compile(final UUID ontologyId, final Release active, final UUID classId) {
    return attempt(classId, () -> compiled(ontologyId, active, classId));
  }

  /** Runs one compile, and turns a refusal or a failure into an answer that changes nothing. */
  static Found attempt(final UUID classId, final Supplier<Found> compile) {
    try {
      return compile.get();
    } catch (final WebApplicationException refusal) {
      LOG.warn(
          "[OntologyChecks] The compile of class {} was refused, so nothing changes for it: {}",
          classId,
          refusal.getMessage());
      return new Found(new Refused(String.valueOf(refusal.getMessage())), Map.of());
    } catch (final RuntimeException failed) {
      LOG.warn(
          "[OntologyChecks] The compile of class {} failed, so nothing changes for it",
          classId,
          failed);
      return new Found(new Refused(String.valueOf(failed.getMessage())), Map.of());
    }
  }

  private Found compiled(final UUID ontologyId, final Release active, final UUID classId) {
    final Optional<OntologyConcept> declared = declared(active, classId);
    if (declared.isEmpty()) {
      return new Found(new Checks(List.of()), Map.of());
    }
    final OntologyConcept type = declared.get();
    final Read read =
        reader.read(NO_CALLER, new Asked(type.getId(), type.getIri(), ontologyId, active));
    final List<Generated> generated =
        OntologyShapeCheckAnswer.generated(read.facts(), read.shapes());
    final EntityReference classReference = type.getEntityReference();
    final Map<String, Planned> byIdentity = new LinkedHashMap<>();
    final List<Wanted> wanted = new ArrayList<>();
    for (final Generated one : generated) {
      final OntologyShapeCheck check = one.check();
      final Wanted want =
          new Wanted(
              check.getIdentity(),
              TestCaseSuggestion.digest(
                  check.getTestDefinition(), check.getEntityLink(), check.getParameterValues()),
              check.getReadBindings().stream()
                  .map(b -> new Binding(b.getConceptId(), b.getAssetId(), b.getRevision()))
                  .toList());
      if (byIdentity.putIfAbsent(want.identity(), plan(want, one, classReference, type)) == null) {
        wanted.add(want);
      }
    }
    return new Found(new Checks(wanted), byIdentity);
  }

  private static Planned plan(
      final Wanted wanted,
      final Generated one,
      final EntityReference classReference,
      final OntologyConcept type) {
    return new Planned(
        wanted, one, classReference, one.shape().getEntityReference(), type.getIri());
  }

  /** The class as the active release declares it, empty when the release lacks it. */
  private Optional<OntologyConcept> declared(final Release active, final UUID classId) {
    try {
      catalog.working(NO_CALLER, Entity.ONTOLOGY_CONCEPT, classId);
    } catch (final org.openmetadata.service.exception.EntityNotFoundException gone) {
      return Optional.empty();
    }
    return active.member(MemberKind.CONCEPT, classId).map(OntologyConcept.class::cast);
  }

  // ---- the writes --------------------------------------------------------------------------

  private Outcome execute(
      final UUID ontologyId,
      final String user,
      final List<Write> writes,
      final Map<UUID, Found> found,
      final Map<UUID, Held> tests,
      final Map<UUID, Proposed> tasks) {
    final List<Write> made = new ArrayList<>();
    int failed = 0;
    for (final Write write : writes) {
      try {
        switch (write) {
          case CreateTask create -> createTask(
              ontologyId, planned(found, create.classId(), create.identity()));
          case ReplaceTask replace -> replaceTask(
              user, replace.taskId(), planned(found, replace.classId(), replace.identity()));
          case CancelTask cancel -> cancelTask(user, cancel);
          case UpdateTest update -> updateTest(
              user, update.testId(), planned(found, update.classId(), update.identity()));
          case DeleteTest delete -> deleteTest(delete.testId());
          case RestoreTest restore -> restoreTest(restore.testId());
        }
        made.add(write);
      } catch (final RuntimeException failure) {
        failed++;
        LOG.warn("[OntologyChecks] A write of the reconcile failed: {}", write, failure);
      }
    }
    final long refusedCompiles =
        found.values().stream().filter(one -> one.decision() instanceof Refused).count();
    return Outcome.tally(made, failed + (int) refusedCompiles);
  }

  private static Planned planned(
      final Map<UUID, Found> found, final UUID classId, final String identity) {
    return found.get(classId).byIdentity().get(identity);
  }

  private TestCaseProposal proposal(final Planned planned, final String name) {
    final OntologyShapeCheck check = planned.generated().check();
    final CreateTestCase create =
        new CreateTestCase()
            .withName(name)
            .withDescription(describe(planned))
            .withTestDefinition(check.getTestDefinition())
            .withEntityLink(check.getEntityLink())
            .withParameterValues(check.getParameterValues());
    final TestCaseGeneratedBy by =
        new TestCaseGeneratedBy()
            .withIdentity(check.getIdentity())
            .withShape(planned.shapeReference())
            .withConstraintId(planned.generated().constraintId())
            .withPart(planned.generated().part().value())
            .withClass(planned.classReference())
            .withReadBindings(
                check.getReadBindings().stream().map(OntologyCheckReconciler::generatedBy).toList())
            .withContentDigest(planned.wanted().digest());
    return new TestCaseProposal()
        .withTestCase(create)
        .withInspectionQuery(check.getInspectionQuery())
        .withGeneratedBy(by);
  }

  private static TestCaseGeneratedByBinding generatedBy(final OntologyShapeCheckBinding binding) {
    return new TestCaseGeneratedByBinding()
        .withConceptId(binding.getConceptId())
        .withAssetId(binding.getAssetId())
        .withRevision(binding.getRevision());
  }

  private static String describe(final Planned planned) {
    return "Counts the records of class %s that break the %s of constraint %s of shape %s. A record can span several rows of the table, so the count is of records, not rows."
        .formatted(
            planned.classIri(),
            planned.generated().part().value(),
            planned.generated().constraintId(),
            planned.generated().shape().getName());
  }

  private static String newName(final String identity) {
    return NAME_PREFIX
        + identity.substring(0, NAME_IDENTITY_LENGTH)
        + "_"
        + UUID.randomUUID().toString().replace("-", "").substring(0, NAME_SUFFIX_LENGTH);
  }

  private void createTask(final UUID ontologyId, final Planned planned) {
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final OntologyShapeCheck check = planned.generated().check();
    final TestCaseProposal proposal = proposal(planned, newName(check.getIdentity()));
    final Table table = Entity.getEntity(check.getTable(), "owners", Include.NON_DELETED);
    final long now = System.currentTimeMillis();
    final Task task =
        new Task()
            .withId(UUID.randomUUID())
            .withName(proposal.getTestCase().getName())
            .withDescription(proposal.getTestCase().getDescription())
            .withCategory(TaskCategory.MetadataUpdate)
            .withType(TaskEntityType.Suggestion)
            .withStatus(TaskEntityStatus.Open)
            .withAbout(table.getEntityReference())
            .withPayload(suggestion(proposal))
            .withAssignees(assignees(ontologyId, table))
            .withUseEntityOwnerFallback(false)
            .withCreatedBy(
                Entity.getEntityReferenceByName(Entity.USER, DELETE_AS, Include.NON_DELETED))
            .withCreatedAt(now)
            .withUpdatedBy(DELETE_AS)
            .withUpdatedAt(now);
    tasks.create(null, task);
  }

  private static SuggestionPayload suggestion(final TestCaseProposal proposal) {
    return new SuggestionPayload()
        .withSuggestionType(SuggestionPayload.SuggestionType.TEST_CASE)
        .withFieldPath(TestCaseSuggestion.FIELD_PATH)
        .withSuggestedValue(JsonUtils.pojoToJson(proposal))
        .withSource(SuggestionPayload.Source.INGESTION)
        .withReasoning(REASONING);
  }

  private void replaceTask(final String user, final UUID taskId, final Planned planned) {
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    final Task task = tasks.get(null, taskId, tasks.getFields("*"));
    final String name =
        TestCaseSuggestion.proposalOf(JsonUtils.valueToTree(task.getPayload()))
            .getTestCase()
            .getName();
    task.setPayload(suggestion(proposal(planned, name)));
    task.setDescription(describe(planned));
    task.setUpdatedAt(System.currentTimeMillis());
    tasks.createOrUpdate(null, task, user);
  }

  private void cancelTask(final String user, final CancelTask cancel) {
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    tasks.closeTaskAndCancelWorkflowRun(
        tasks.get(null, cancel.taskId(), tasks.getFields("*")), user, cancel.reason());
  }

  private void updateTest(final String user, final UUID testId, final Planned planned) {
    final TestCaseRepository tests =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    final OntologyShapeCheck check = planned.generated().check();
    final TestCaseProposal proposal = proposal(planned, "unused");
    tests.updateGenerated(
        testId,
        check.getEntityLink(),
        check.getParameterValues(),
        proposal.getInspectionQuery(),
        proposal.getGeneratedBy(),
        user);
  }

  /**
   * Deletes as the governance bot, which is how a later run tells this delete from a person's. It
   * is recursive because a test with a failed result has an incident under it, which a plain delete
   * refuses.
   */
  private void deleteTest(final UUID testId) {
    final TestCaseRepository tests =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    tests.delete(DELETE_AS, testId, true, false);
  }

  private void restoreTest(final UUID testId) {
    final TestCaseRepository tests =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    tests.restoreEntity(DELETE_AS, testId);
  }

  // ---- who is asked ------------------------------------------------------------------------

  /**
   * The owners of the table who may create tests on it, else the owners of the ontology who may. A
   * team stands for its users, and a user who lacks the right is left out.
   */
  private List<EntityReference> assignees(final UUID ontologyId, final Table table) {
    final List<EntityReference> fromTable = mayCreate(listOrEmpty(table.getOwners()), table);
    if (!fromTable.isEmpty()) {
      return fromTable;
    }
    final Ontology ontology =
        Entity.getEntity(Entity.ONTOLOGY, ontologyId, "owners", Include.NON_DELETED);
    return mayCreate(listOrEmpty(ontology.getOwners()), table);
  }

  private List<EntityReference> mayCreate(final List<EntityReference> owners, final Table table) {
    final Map<UUID, EntityReference> users = new LinkedHashMap<>();
    for (final EntityReference owner : owners) {
      for (final EntityReference user : usersOf(owner)) {
        if (mayCreateTests(user, table)) {
          users.putIfAbsent(user.getId(), user);
        }
      }
    }
    return List.copyOf(users.values());
  }

  private static List<EntityReference> usersOf(final EntityReference owner) {
    if (Entity.USER.equals(owner.getType())) {
      return List.of(owner);
    }
    final Team team = Entity.getEntity(owner, "users", Include.NON_DELETED);
    return listOrEmpty(team.getUsers());
  }

  private boolean mayCreateTests(final EntityReference user, final Table table) {
    final String name = user.getName();
    if (nullOrEmpty(name)) {
      return false;
    }
    final ChangeActor actor = ChangeActor.user(name, null);
    final ResourceContext<?> resource = new ResourceContext<>(Entity.TABLE, table.getId(), null);
    try {
      authorizer.authorizeActor(
          actor, new OperationContext(Entity.TABLE, MetadataOperation.CREATE_TESTS), resource);
      return true;
    } catch (final AuthorizationException denied) {
      LOG.debug("[OntologyChecks] {} may not create tests on {}", name, table.getId());
      return false;
    }
  }
}

package org.openmetadata.service.ontology;

import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyReleaseEvent;
import org.openmetadata.schema.type.OntologyState;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.OntologyReleaseRepository;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.rdf.OntologyActiveGraph;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.PostCommitActionQueue;

/** Commits the active pointer, audit evidence and projection outbox as one module transaction. */
public final class OntologyReleaseActivation {
  private final OntologyRepository ontologies;
  private final OntologyReleaseRepository releases;
  private final CollectionDAO dao;
  private final Clock clock;
  private final Consumer<UUID> enqueue;
  private final Function<UUID, Task> taskLookup;

  public record Access(
      String user,
      Consumer<List<? extends OntologyDefinition>> authorize,
      Runnable requireEditAll) {
    public Access(final String user, final Consumer<List<? extends OntologyDefinition>> authorize) {
      this(user, authorize, () -> {});
    }
  }

  /**
   * Whether {@code user} cast the deciding approval on this never-yet-activated reviewed release.
   * Lets the deciding reviewer publish via {@code PUT /v1/ontologies/{id}/activation} without
   * holding {@code EditAll} on the ontology. Never throws on missing or malformed entities.
   */
  public boolean isDecidingReviewer(
      final UUID ontologyId, final UUID releaseId, final String user) {
    final boolean allowed;
    if (releaseId == null || user == null) {
      allowed = false;
    } else {
      final var releaseDao = dao.ontologyReleaseDAO();
      final String json =
          releaseDao.findById(
              releaseDao.getTableName(), releaseId, releaseDao.getCondition(Include.NON_DELETED));
      final OntologyRelease release =
          json == null ? null : JsonUtils.readValue(json, OntologyRelease.class);
      allowed =
          release != null
              && release.getOntology() != null
              && ontologyId.equals(release.getOntology().getId())
              && release.getSealedAt() != null
              && release.getEntityStatus() == EntityStatus.APPROVED
              && release.getReviewTask() != null
              && releaseDao.findActivation(release.getId()) == null
              && isTaskDecidingReviewer(findReviewTask(release.getReviewTask()), user);
    }
    return allowed;
  }

  public OntologyReleaseActivation(
      final OntologyRepository ontologies,
      final OntologyReleaseRepository releases,
      final Clock clock,
      final Consumer<UUID> enqueue) {
    this(ontologies, releases, clock, enqueue, OntologyReleaseActivation::defaultTaskLookup);
  }

  public OntologyReleaseActivation(
      final OntologyRepository ontologies,
      final OntologyReleaseRepository releases,
      final Clock clock,
      final Consumer<UUID> enqueue,
      final Function<UUID, Task> taskLookup) {
    this.ontologies = ontologies;
    this.releases = releases;
    this.dao = ontologies.getDaoCollection();
    this.clock = clock;
    this.enqueue = enqueue;
    this.taskLookup = taskLookup;
  }

  public OntologyState activate(
      final UUID ontologyId, final ActivateOntologyRelease request, final Access access) {
    final var release = dao.ontologyReleaseDAO().findEntityById(request.getReleaseId());
    if (release.getEntityStatus() == EntityStatus.DRAFT) {
      requireOwnedSealed(ontologyId, release);
    } else {
      requireApprovedOwner(ontologyId, release);
    }
    final var members = new OntologyReleaseReader(dao).read(release, access.authorize());
    OntologyStructureValidator.requireValid(release, members);
    OntologyActiveGraph.requireProjectable(release, members);
    return ontologies.executeInTransaction(
        () -> {
          try (FreshReadScope.Handle ignored = FreshReadScope.enter()) {
            return activateLocked(ontologyId, request, access);
          }
        });
  }

  private OntologyState activateLocked(
      final UUID ontologyId, final ActivateOntologyRelease request, final Access access) {
    dao.ontologyStateDAO().initialize(ontologyId);
    final var previous = dao.ontologyStateDAO().lock(ontologyId);
    final var roots = dao.ontologyEntityDAO();
    roots.jsonToEntity(roots.findJsonByIdForUpdate(ontologyId, Include.NON_DELETED), ontologyId);
    requireExpectedRevision(previous, request);
    final var releaseDao = dao.ontologyReleaseDAO();
    var release =
        releaseDao.jsonToEntity(
            releaseDao.findJsonByIdForUpdate(request.getReleaseId(), Include.NON_DELETED),
            request.getReleaseId());
    if (release.getId().equals(previous.getActiveReleaseId())) {
      return previous;
    }
    OntologyReleasePublication.requireUnpublishedVersion(dao, ontologyId, release);
    final boolean previouslyActivated =
        dao.ontologyReleaseDAO().findActivation(release.getId()) != null;
    if (release.getEntityStatus() == EntityStatus.DRAFT) {
      access.requireEditAll().run();
      release = publishWithoutReview(ontologyId, release, access.user());
    }
    requireApprovedOwner(ontologyId, release);
    if (previouslyActivated || release.getReviewTask() == null) {
      access.requireEditAll().run();
    } else {
      requirePublisher(release, access);
      requireCurrentCandidate(ontologyId, previous, release);
    }
    return commit(previous, release, access.user());
  }

  private void requirePublisher(final OntologyRelease release, final Access access) {
    final Task task = findReviewTask(release.getReviewTask());
    final boolean isDecider = isTaskDecidingReviewer(task, access.user());
    if (!isDecider) {
      access.requireEditAll().run();
      final boolean isRequester =
          task != null
              && task.getCreatedBy() != null
              && Objects.equals(access.user(), task.getCreatedBy().getName());
      if (!isRequester) {
        throw new AuthorizationException(
            "Only the requester or deciding reviewer can publish this ontology release");
      }
    }
  }

  private Task findReviewTask(final UUID taskId) {
    Task task;
    try {
      task = taskLookup.apply(taskId);
    } catch (EntityNotFoundException ignored) {
      task = null;
    }
    return task;
  }

  private static Task defaultTaskLookup(final UUID taskId) {
    final TaskRepository tasks = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    return tasks.get(null, taskId, tasks.getFields("createdBy"), Include.ALL, false);
  }

  private static boolean isTaskDecidingReviewer(final Task task, final String user) {
    return task != null
        && task.getStatus() == TaskEntityStatus.Approved
        && task.getResolution() != null
        && task.getResolution().getResolvedBy() != null
        && Objects.equals(user, task.getResolution().getResolvedBy().getName());
  }

  private void requireCurrentCandidate(
      final UUID ontologyId, final OntologyState previous, final OntologyRelease release) {
    if (!Objects.equals(release.getBaseReleaseId(), previous.getActiveReleaseId())) {
      throw new ClientErrorException(
          "Active ontology release changed since this review was captured; capture and review again",
          Response.Status.CONFLICT);
    }
    final long latestReviewed = dao.ontologyReleaseDAO().latestReviewedRevision(ontologyId);
    if (latestReviewed > release.getReleaseRevision()) {
      throw new ClientErrorException(
          "A newer ontology release has been submitted for review; this release can no longer be published",
          Response.Status.CONFLICT);
    }
  }

  /**
   * An ontology without reviewers has nobody to ask, so an author with edit rights approves its
   * Draft by publishing it. Reviewers are read under the state lock that reviewer changes also
   * take, so a reviewer added after capture sends the Draft to review instead.
   */
  private OntologyRelease publishWithoutReview(
      final UUID ontologyId, final OntologyRelease draft, final String user) {
    requireOwnedSealed(ontologyId, draft);
    if (draft.getReviewTask() != null) {
      throw new BadRequestException(
          "Activation requires an approved, sealed release of this ontology");
    }
    if (ontologies.hasReviewers(ontologyId)) {
      throw new ClientErrorException(
          "Reviewers are configured. Request a review.", Response.Status.CONFLICT);
    }
    ontologies
        .findOpenReview(ontologyId)
        .ifPresent(
            open -> {
              throw new ClientErrorException(
                  "Ontology release "
                      + open.getName()
                      + " already has an open review; close it before publishing",
                  Response.Status.CONFLICT);
            });
    return releases.approveWithoutReview(draft, user, clock.millis());
  }

  private OntologyState commit(
      final OntologyState previous, final OntologyRelease release, final String user) {
    if (dao.ontologyStateDAO()
            .activate(previous.getOntologyId(), release.getId(), previous.getActivationRevision())
        != 1) {
      throw new ClientErrorException(
          "Ontology activation changed; reload its state", Response.Status.CONFLICT);
    }
    final var active = dao.ontologyStateDAO().get(previous.getOntologyId());
    dao.ontologyReleaseDAO()
        .appendEvent(
            new OntologyReleaseEvent()
                .withId(UUID.randomUUID())
                .withOntologyId(previous.getOntologyId())
                .withReleaseId(release.getId())
                .withEventType(OntologyReleaseEvent.EventType.ACTIVATED)
                .withCreatedAt(clock.millis())
                .withCreatedBy(user)
                .withContentDigest(release.getContentDigest())
                .withActivationRevision(active.getActivationRevision())
                .withPreviousReleaseId(previous.getActiveReleaseId()));
    // The enqueue fence is acquired last so its order matches the activation commit order.
    enqueue.accept(previous.getOntologyId());
    PostCommitActionQueue.runOrDefer(
        () -> refreshSearch(previous.getActiveReleaseId(), active.getActiveReleaseId()));
    return active;
  }

  private static void refreshSearch(UUID previous, UUID active) {
    final var search = Entity.getSearchRepository();
    if (search != null) {
      search.refreshOntologyTerms(OntologyTermSearch.releaseTerms(previous, active));
    }
  }

  private static void requireExpectedRevision(
      final OntologyState state, final ActivateOntologyRelease request) {
    if (request.getExpectedActivationRevision() == null
        || request.getExpectedActivationRevision().longValue() != state.getActivationRevision()) {
      throw new ClientErrorException(
          "Ontology activation changed; reload its state", Response.Status.CONFLICT);
    }
  }

  private static void requireOwnedSealed(final UUID ontologyId, final OntologyRelease release) {
    if (!ontologyId.equals(release.getOntology().getId()) || release.getSealedAt() == null) {
      throw new BadRequestException(
          "Activation requires an approved, sealed release of this ontology");
    }
  }

  private static void requireApprovedOwner(final UUID ontologyId, final OntologyRelease release) {
    if (!ontologyId.equals(release.getOntology().getId())
        || release.getSealedAt() == null
        || release.getEntityStatus() != EntityStatus.APPROVED) {
      throw new BadRequestException(
          "Activation requires an approved, sealed release of this ontology");
    }
  }
}

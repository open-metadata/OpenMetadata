package org.openmetadata.service.governance.workflows;

import static org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.service.governance.workflows.Workflow.GLOBAL_NAMESPACE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_EVENT_TYPE_VARIABLE;
import static org.openmetadata.service.governance.workflows.Workflow.TRIGGERING_VERSION_VARIABLE;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response.Status;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TaskComment;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.governance.approval.ChangeRequestKeys;
import org.openmetadata.service.governance.approval.ChangeRequestRun;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.util.EntityETag;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/** The note belongs to one admission, even when its task is delivered asynchronously or retried. */
public final class RegistryReviewNotes {
  private static final String EXTENSION = "registry.reviewSubmission";

  private RegistryReviewNotes() {}

  public record SubmissionRequest(
      ChangeActor actor, JsonPatch patch, String ifMatch, String message) {
    private boolean hasMessage() {
      return message != null && !message.isBlank();
    }
  }

  private record Submission(double version, Integer revision, TaskComment note) {}

  public static PatchResponse<?> submit(
      EntityRepository<?> repository, EntityInterface<?> asset, SubmissionRequest request) {
    return repository.executeInTransaction(
        () -> {
          final var dao = repository.getDao();
          final String json = dao.findJsonByIdForUpdate(asset.getId(), Include.NON_DELETED);
          final var locked = dao.jsonToEntity(json, asset.getId());
          EntityETag.validateETag(EntityETag.generateWeakETag(asset), locked, true);
          // Same-user edits can change the reviewers and registration metadata within one version.
          if (!Objects.equals(asset.getUpdatedAt(), locked.getUpdatedAt())) {
            throw new PreconditionFailedException();
          }
          return submitLocked(repository, asset, request);
        });
  }

  private static PatchResponse<?> submitLocked(
      EntityRepository<?> repository, EntityInterface<?> asset, SubmissionRequest request) {
    final UUID id = asset.getId();
    PatchResponse<?> result;
    if (asset.getEntityStatus() == EntityStatus.IN_REVIEW) {
      if (request.hasMessage() && read(id) == null) {
        throw new ClientErrorException(
            "This asset already has a review in progress. The new intake note was not submitted.",
            Status.CONFLICT);
      }
      result = new PatchResponse<>(Status.OK, asset, ENTITY_NO_CHANGE);
    } else {
      final ChangeRequest held =
          Entity.getCollectionDAO()
              .changeRequestDAO()
              .findByActiveInterceptKeyForUpdate(
                  ChangeRequestKeys.activeInterceptKey(id, request.actor().userName()));
      if (held != null && read(held.getId()) != null) {
        result = new PatchResponse<>(Status.ACCEPTED, asset, ENTITY_NO_CHANGE, held.getId());
      } else {
        EntityETag.validateETag(request.ifMatch(), asset, request.ifMatch() != null);
        final var admitted =
            repository.submitForRegistryReview(
                id, request.actor(), request.patch(), EntityETag.generateWeakETag(asset));
        final TaskComment note =
            request.hasMessage()
                ? new TaskComment()
                    .withId(UUID.randomUUID())
                    .withAuthor(
                        Entity.getEntityReferenceByName(
                            Entity.USER, request.actor().userName(), Include.NON_DELETED))
                    .withCreatedAt(System.currentTimeMillis())
                    .withMessage(request.message())
                : null;
        final UUID requestId = admitted.pendingChangeRequestId();
        final Integer revision =
            requestId == null
                ? null
                : Entity.getCollectionDAO()
                    .changeRequestDAO()
                    .findById(requestId)
                    .getActiveRevisionNumber();
        final Submission receipt = new Submission(admitted.entity().getVersion(), revision, note);
        store(requestId == null ? id : requestId, receipt);
        result = admitted;
      }
    }
    return result;
  }

  static boolean includesVersion(UUID id, Object version) {
    final Submission submission = read(id);
    return submission == null
        || version instanceof Number revision && revision.doubleValue() >= submission.version();
  }

  public static void attach(
      Task task, EntityInterface<?> asset, String workflow, WorkflowVariableHandler variables) {
    if (AIAssetApprovalWorkflow.ASSET_TYPES.contains(task.getAbout().getType())) {
      final var run = ChangeRequestRun.from(variables);
      Submission submission = null;
      if (run.isPresent()) {
        final ChangeRequestRun change = run.get();
        final Submission held = read(change.changeRequestId());
        if (held != null && held.revision() != null && held.revision() <= change.revisionNumber()) {
          submission = held;
        }
      } else if (AIAssetApprovalWorkflow.NAME.equals(workflow)
          && asset.getEntityStatus() == EntityStatus.IN_REVIEW
          && ENTITY_UPDATED
              .value()
              .equals(
                  variables.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_EVENT_TYPE_VARIABLE))
          && variables.getNamespacedVariable(GLOBAL_NAMESPACE, TRIGGERING_VERSION_VARIABLE)
              instanceof Number eventVersion) {
        final Submission latest = read(asset.getId());
        if (latest != null && eventVersion.doubleValue() >= latest.version()) {
          submission = latest;
        }
      }
      if (submission != null && submission.note() != null) {
        task.withComments(List.of(submission.note())).withCommentCount(1);
      }
    }
  }

  public static void publishHeld(ChangeRequest request, double publishedVersion) {
    if (AIAssetApprovalWorkflow.ASSET_TYPES.contains(request.getEntityType())) {
      final Submission held = read(request.getId());
      if (held == null) {
        // Another workflow can move the asset into review without admitting a registry submission.
        Entity.getCollectionDAO().entityExtensionDAO().delete(request.getEntityId(), EXTENSION);
      } else {
        store(request.getEntityId(), new Submission(publishedVersion, null, held.note()));
      }
    }
  }

  public static void clearHeld(ChangeRequest request) {
    if (AIAssetApprovalWorkflow.ASSET_TYPES.contains(request.getEntityType())) {
      Entity.getCollectionDAO().entityExtensionDAO().delete(request.getId(), EXTENSION);
    }
  }

  private static Submission read(UUID id) {
    final String json = Entity.getCollectionDAO().entityExtensionDAO().getExtension(id, EXTENSION);
    return json == null ? null : JsonUtils.readValue(json, Submission.class);
  }

  private static void store(UUID id, Submission submission) {
    Entity.getCollectionDAO()
        .entityExtensionDAO()
        .insert(id, EXTENSION, EXTENSION, JsonUtils.pojoToJson(submission));
  }
}

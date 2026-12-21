package org.openmetadata.service.resources.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.TaskStateConflictException;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.jdbi3.TaskRepository.TaskResolutionInput;
import org.openmetadata.service.resources.tasks.TaskAboutVisibility.VisibilityAccess;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.TaskResourceContext;
import org.openmetadata.service.util.EntityUtil.Fields;

class TaskAboutVisibilityTest {
  private static final String VOTER = "alice";

  @Test
  void assignedReviewerWhoAlreadyVotedCanStillReadTaskAndInbox() {
    final UUID assetId = UUID.randomUUID();
    final UUID taskId = UUID.randomUUID();
    final UUID runId = UUID.randomUUID();
    final EntityReference about =
        new EntityReference().withId(assetId).withType(Entity.AI_SKILL).withName("restrictedSkill");
    final EntityReference team =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TEAM).withName("reviewers");
    final Task task =
        new Task()
            .withId(taskId)
            .withName("approve-skill")
            .withType(TaskEntityType.RequestApproval)
            .withStatus(TaskEntityStatus.Open)
            .withWorkflowInstanceId(runId)
            .withAbout(about)
            .withAssignees(List.of(team))
            .withPayload(Map.of("secret", "hidden"));

    final Authorizer authorizer = mock(Authorizer.class);
    doThrow(new AuthorizationException("Cannot view AI skill"))
        .when(authorizer)
        .authorize(any(), argThat(op -> isOperation(op, Entity.AI_SKILL)), any());
    doNothing()
        .when(authorizer)
        .authorize(any(), argThat(op -> isOperation(op, Entity.TASK)), any());

    final TaskRepository repository = mock(TaskRepository.class);
    doReturn(Fields.EMPTY_FIELDS).when(repository).getFields(anyString());
    doReturn(task)
        .when(repository)
        .get(eq(null), eq(taskId), any(), eq(Include.NON_DELETED), eq(false));
    final TaskStateConflictException repeatVote =
        TaskStateConflictException.of(CatalogExceptionMessage.alreadyVoted(VOTER, taskId));
    doThrow(repeatVote)
        .when(repository)
        .checkPermissionsForResolveTask(any(), any(), anyBoolean(), any());
    doThrow(repeatVote)
        .when(repository)
        .checkPermissionsForResolveTask(any(), any(), anyBoolean(), any(), any());
    doAnswer(
            invocation -> {
              final Authorizer auth = invocation.getArgument(0);
              final Task current = invocation.getArgument(1);
              final SecurityContext securityContext = invocation.getArgument(3);
              auth.authorize(
                  securityContext,
                  new OperationContext(Entity.TASK, MetadataOperation.RESOLVE_TASK),
                  new TaskResourceContext(current));
              return null;
            })
        .when(repository)
        .checkPolicyForResolveTask(any(), eq(task), eq(false), any(), eq(TaskResolutionInput.NONE));

    final SubjectContext subject = mock(SubjectContext.class);
    when(subject.isBot()).thenReturn(false);
    when(subject.isOwner(task.getAssignees())).thenReturn(true);

    final ResourceContextInterface aboutResource = mock(ResourceContextInterface.class);
    final VisibilityAccess access =
        new VisibilityAccess() {
          @Override
          public TaskRepository taskRepository() {
            return repository;
          }

          @Override
          public SubjectContext subjectContext(SecurityContext ignored) {
            return subject;
          }

          @Override
          public boolean isActiveRegistryReview(UUID id, UUID run, UUID asset) {
            return taskId.equals(id) && runId.equals(run) && assetId.equals(asset);
          }

          @Override
          public Map<UUID, List<EntityReference>> aboutEntities(List<Task> tasks) {
            return Map.of(taskId, List.of(about));
          }

          @Override
          public ResourceContextInterface aboutContext(EntityReference ignored) {
            return aboutResource;
          }

          @Override
          public boolean rowMayDiffer(SubjectContext ignored, String resourceType) {
            return Entity.AI_SKILL.equals(resourceType);
          }
        };

    final SecurityContext context = securityContext(VOTER);
    final TaskAboutVisibility visibility = new TaskAboutVisibility(authorizer, access);

    final Task single = visibility.readableTask(context, task, about);
    assertEquals(taskId, single.getId());
    assertEquals(assetId, single.getAbout().getId());
    assertNull(single.getPayload());

    final ResultList<Task> inbox =
        visibility.retainViewable(context, new ResultList<>(List.of(task), null, null, 1));
    assertEquals(1, inbox.getData().size());
    assertEquals(taskId, inbox.getData().getFirst().getId());
    assertNull(inbox.getData().getFirst().getPayload());

    doThrow(new AuthorizationException("Policy denies resolve"))
        .when(authorizer)
        .authorize(any(), argThat(op -> isOperation(op, Entity.TASK)), any());
    assertThrows(AuthorizationException.class, () -> visibility.readableTask(context, task, about));
    final ResultList<Task> deniedInbox =
        visibility.retainViewable(context, new ResultList<>(List.of(task), null, null, 1));
    assertTrue(deniedInbox.getData().isEmpty());
  }

  private static boolean isOperation(final OperationContext operation, final String resource) {
    return operation != null
        && resource.equals(operation.getResource())
        && (operation.getOperations(null).contains(MetadataOperation.VIEW_BASIC)
            || operation.getOperations(null).contains(MetadataOperation.RESOLVE_TASK));
  }

  private static SecurityContext securityContext(final String user) {
    final SecurityContext context = mock(SecurityContext.class);
    final Principal principal = () -> user;
    when(context.getUserPrincipal()).thenReturn(principal);
    return context;
  }
}

package org.openmetadata.service.resources.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.RestUtil;

class AIGovernanceResourceTest {

  @Test
  @SuppressWarnings("unchecked")
  void getIntakeChecksAuthorizesViewBeforeLoadingEntity() {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      EntityRepository<AIApplication> repository = mock(EntityRepository.class);
      Authorizer authorizer = mock(Authorizer.class);
      SecurityContext securityContext = securityContext("alice");
      AIApplication application =
          new AIApplication()
              .withId(UUID.randomUUID())
              .withName("churnRisk")
              .withFullyQualifiedName("churnRisk");

      entityMock
          .when(() -> Entity.getEntityRepository(Entity.AI_APPLICATION))
          .thenReturn(repository);
      when(repository.getFields(anyString())).thenReturn(EntityUtil.Fields.EMPTY_FIELDS);
      when(repository.getByName(any(), eq("churnRisk"), any())).thenReturn(application);

      AIGovernanceResource resource = new AIGovernanceResource(authorizer, mock(Limits.class));
      resource.getIntakeChecksByFqn(null, securityContext, Entity.AI_APPLICATION, "churnRisk");

      InOrder inOrder = inOrder(authorizer, repository);
      inOrder
          .verify(authorizer)
          .authorize(
              eq(securityContext),
              any(OperationContext.class),
              any(ResourceContextInterface.class));
      inOrder.verify(repository).getByName(any(), eq("churnRisk"), any());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @SuppressWarnings("unchecked")
  void submissionRequiresPatchPermissionBeforeCheckingForAnActiveWorkflow(boolean canPatch) {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      UUID id = UUID.randomUUID();
      EntityRepository<AIApplication> repository = mock(EntityRepository.class);
      Authorizer authorizer = mock(Authorizer.class);
      SecurityContext securityContext = securityContext("alice");
      when(authorizer.getPermission(
              eq(securityContext), any(), any(ResourceContextInterface.class)))
          .thenReturn(new ResourcePermission().withPermissions(List.of()));
      AIApplication application =
          new AIApplication()
              .withId(id)
              .withName("churnRisk")
              .withFullyQualifiedName("churnRisk")
              .withReviewers(
                  List.of(new EntityReference().withType(Entity.USER).withId(UUID.randomUUID())));

      entityMock
          .when(() -> Entity.getEntityRepository(Entity.AI_APPLICATION))
          .thenReturn(repository);
      when(repository.getFields(anyString())).thenReturn(EntityUtil.Fields.EMPTY_FIELDS);
      when(repository.get(any(), eq(id), any())).thenReturn(application);
      AIGovernanceResource resource = new AIGovernanceResource(authorizer, mock(Limits.class));
      if (canPatch) {
        ClientErrorException error =
            assertThrows(
                ClientErrorException.class,
                () ->
                    resource.submitForReview(
                        null, securityContext, Entity.AI_APPLICATION, id.toString(), null, null));
        assertEquals(409, error.getResponse().getStatus());
      } else {
        doThrow(new AuthorizationException("Edit permission denied"))
            .when(authorizer)
            .authorizeRequests(eq(securityContext), any(), eq(AuthorizationLogic.ANY));
        assertThrows(
            AuthorizationException.class,
            () ->
                resource.submitForReview(
                    null, securityContext, Entity.AI_APPLICATION, id.toString(), null, null));
      }
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void approvePreservesExistingApprovalMilestones() {
    try (MockedStatic<Entity> entityMock = mockStatic(Entity.class)) {
      UUID id = UUID.randomUUID();
      EntityRepository<AIApplication> repository = mock(EntityRepository.class);
      Authorizer authorizer = mock(Authorizer.class);
      SecurityContext securityContext = securityContext("bob");
      AIApplication application =
          new AIApplication()
              .withId(id)
              .withName("churnRisk")
              .withFullyQualifiedName("churnRisk")
              .withGovernanceMetadata(
                  new GovernanceMetadata().withApprovedBy("alice").withApprovedAt(123L));

      entityMock
          .when(() -> Entity.getEntityRepository(Entity.AI_APPLICATION))
          .thenReturn(repository);
      when(repository.getFields(anyString())).thenReturn(EntityUtil.Fields.EMPTY_FIELDS);
      when(repository.get(any(), eq(id), any())).thenReturn(application);
      when(repository.patch(any(), eq(id), eq("bob"), any(JsonPatch.class)))
          .thenReturn(
              new RestUtil.PatchResponse<>(
                  Response.Status.OK, application, EventType.ENTITY_UPDATED));

      AIGovernanceResource resource = new AIGovernanceResource(authorizer, mock(Limits.class));
      resource.approve(null, securityContext, Entity.AI_APPLICATION, id.toString(), null);

      assertEquals(EntityStatus.APPROVED, application.getEntityStatus());
      assertEquals(
          GovernanceMetadata.RegistrationStatus.APPROVED,
          application.getGovernanceMetadata().getRegistrationStatus());
      assertEquals("alice", application.getGovernanceMetadata().getApprovedBy());
      assertEquals(123L, application.getGovernanceMetadata().getApprovedAt());
    }
  }

  @Test
  void submissionResponseFiltersHiddenApplicationsOnConsumerAssets() {
    final var caller = securityContext("alice");
    final var permissions = mock(ViewPermissionFilter.class);
    final var service = new AIGovernanceWorkflowService(mock(Authorizer.class), permissions);
    final var hidden =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.AI_APPLICATION);
    final var visible =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.AI_APPLICATION);
    when(permissions.hiddenIds(eq(caller), anyList())).thenReturn(Set.of(hidden.getId()));

    final var model =
        (LLMModel)
            service.visibleEntity(
                new LLMModel().withId(UUID.randomUUID()).withUsedByAgents(List.of(hidden, visible)),
                caller);
    final var server =
        (McpServer)
            service.visibleEntity(
                new McpServer()
                    .withId(UUID.randomUUID())
                    .withUsedByApplications(List.of(hidden, visible)),
                caller);
    final var prompt =
        (PromptTemplate)
            service.visibleEntity(
                new PromptTemplate()
                    .withId(UUID.randomUUID())
                    .withUsedByAgents(List.of(hidden, visible)),
                caller);

    assertEquals(List.of(visible), model.getUsedByAgents());
    assertEquals(List.of(visible), server.getUsedByApplications());
    assertEquals(List.of(visible), prompt.getUsedByAgents());
  }

  private SecurityContext securityContext(String user) {
    Principal principal = mock(Principal.class);
    when(principal.getName()).thenReturn(user);
    SecurityContext securityContext = mock(SecurityContext.class);
    when(securityContext.getUserPrincipal()).thenReturn(principal);
    return securityContext;
  }
}

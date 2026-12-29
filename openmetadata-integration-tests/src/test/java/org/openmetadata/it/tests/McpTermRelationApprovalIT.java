package org.openmetadata.it.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ChangeRequestITSupport.awaitOpenApprovalTask;
import static org.openmetadata.it.tests.ChangeRequestITSupport.deployHookWorkflowFor;
import static org.openmetadata.it.tests.ChangeRequestITSupport.filterScopedTo;
import static org.openmetadata.it.tests.ChangeRequestITSupport.onlyPendingRequest;
import static org.openmetadata.it.tests.ChangeRequestITSupport.resolveAs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespace.EntityRoot;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** The MCP relation write must retain the canonical human approval hold and decision path. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class McpTermRelationApprovalIT extends McpTestBase {
  private User reviewer;
  private User requester;

  @BeforeEach
  void createParticipants(final TestNamespace namespace) {
    reviewer = UserTestFactory.createUser(namespace, "mcpReviewer");
    requester = UserTestFactory.createUser(namespace, "mcpRequester");
  }

  @AfterEach
  void cleanup(final TestNamespace namespace) {
    final List<EntityRoot> roots = namespace.drainTrackedRoots();
    try {
      for (final EntityRoot root : roots) {
        if (Entity.WORKFLOW_DEFINITION.equals(root.entityType())) {
          SdkClients.adminClient().workflowDefinitions().delete(root.id());
        }
      }
    } finally {
      NamespaceCleanup.deleteRoots(
          roots.stream()
              .filter(root -> !Entity.WORKFLOW_DEFINITION.equals(root.entityType()))
              .toList());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void heldRelationIsPublishedOnlyAfterItsAssignedReviewersApproval(
      final boolean approve, final TestNamespace namespace) throws Exception {
    final Glossary glossary = glossary(namespace);
    final GlossaryTerm source = term(glossary, "Source");
    final GlossaryTerm target = term(glossary, "Target");
    requireApproval(namespace, source);
    final ChangeRequest request = submitHeldRelation(source, target);
    reviewRelation(source, request, approve);
    awaitDecision(request, approve);
    assertDecision(source, target, approve);
  }

  private static void requireApproval(final TestNamespace namespace, final GlossaryTerm source)
      throws Exception {
    deployHookWorkflowFor(
        namespace,
        Entity.GLOSSARY_TERM,
        "\"relatedTerms\"",
        "",
        filterScopedTo(Entity.GLOSSARY_TERM, source.getFullyQualifiedName()));
  }

  private ChangeRequest submitHeldRelation(final GlossaryTerm source, final GlossaryTerm target)
      throws Exception {
    final JsonNode result = proposeRelation(source, target);
    final ChangeRequest request = onlyPendingRequest(source.getId());
    assertThat(result.path("_operation").asText()).isEqualTo("pendingApproval");
    assertThat(result.path("changeRequestId").asText()).isEqualTo(request.getId().toString());
    assertThat(result.has("changed")).isFalse();
    assertThat(request.getRequestedBy()).isEqualTo(requester.getName());
    assertUnpublished(source);

    return request;
  }

  private void reviewRelation(
      final GlossaryTerm source, final ChangeRequest request, final boolean approve)
      throws Exception {
    final Task task = awaitOpenApprovalTask(source.getFullyQualifiedName());
    assertThat(task.getId()).isEqualTo(stored(request).getTaskId());
    assertRequesterCannotApprove(task);
    resolveAs(
        SdkClients.createClient(reviewer.getEmail(), reviewer.getEmail(), new String[] {}),
        task,
        approve ? "approve" : "reject",
        approve ? TaskResolutionType.Approved : TaskResolutionType.Rejected,
        1);
  }

  private Glossary glossary(final TestNamespace namespace) {
    final Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(
                        GlossaryTestFactory.STATUS_TEST_GLOSSARY_PREFIX
                            + "__"
                            + namespace.shortPrefix())
                    .withDescription("MCP approval fixture")
                    .withReviewers(List.of(reviewer.getEntityReference())));
    return namespace.trackRoot(Entity.GLOSSARY, glossary);
  }

  private GlossaryTerm term(final Glossary glossary, final String name) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withGlossary(glossary.getFullyQualifiedName())
                .withName(name)
                .withOwners(List.of(requester.getEntityReference()))
                .withDescription("MCP approval fixture"));
  }

  private JsonNode proposeRelation(final GlossaryTerm source, final GlossaryTerm target)
      throws Exception {
    final String email = requester.getEmail();
    final String token = "Bearer " + JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
    final JsonNode response =
        executeMcpRequest(
            McpTestUtils.createToolCallRequest(
                "create_term_relation",
                Map.of(
                    "sourceTermFqn", source.getFullyQualifiedName(),
                    "targetTermFqn", target.getFullyQualifiedName(),
                    "relationType", "relatedTo")),
            token);
    assertThat(response.has("error")).as(response.toString()).isFalse();
    assertThat(response.path("result").path("isError").asBoolean())
        .as(response.toString())
        .isFalse();
    return response.path("result").path("structuredContent");
  }

  private void assertRequesterCannotApprove(final Task task) {
    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                resolveAs(
                    SdkClients.createClient(
                        requester.getEmail(), requester.getEmail(), new String[] {}),
                    task,
                    "approve",
                    TaskResolutionType.Approved,
                    1));
    assertThat(refused.getStatusCode()).isEqualTo(403);
  }

  private static void awaitDecision(final ChangeRequest request, final boolean approve) {
    final ChangeRequestStatus expected =
        approve ? ChangeRequestStatus.APPLIED : ChangeRequestStatus.REJECTED;
    Awaitility.await("reviewer decision completes the held relation")
        .atMost(Duration.ofSeconds(120))
        .untilAsserted(() -> assertThat(stored(request).getStatus()).isEqualTo(expected));
  }

  private static ChangeRequest stored(final ChangeRequest request) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET, "/v1/changeRequests/" + request.getId(), null, ChangeRequest.class);
  }

  private static void assertUnpublished(final GlossaryTerm source) {
    final GlossaryTerm current =
        SdkClients.adminClient().glossaryTerms().get(source.getId().toString(), "relatedTerms");
    assertThat(current.getRelatedTerms()).isNullOrEmpty();
    assertThat(current.getVersion()).isEqualTo(source.getVersion());
  }

  private void assertDecision(
      final GlossaryTerm source, final GlossaryTerm target, final boolean approve) {
    if (approve) {
      final GlossaryTerm current =
          SdkClients.adminClient().glossaryTerms().get(source.getId().toString(), "relatedTerms");
      assertThat(current.getRelatedTerms()).hasSize(1);
      final var relation = current.getRelatedTerms().getFirst();
      assertThat(relation.getTerm().getId()).isEqualTo(target.getId());
      assertThat(relation.getProvenance()).isEqualTo(RelationProvenance.AI_SUGGESTED);
      assertThat(relation.getCreatedBy()).isEqualTo(requester.getName());
    } else {
      assertUnpublished(source);
    }
  }
}

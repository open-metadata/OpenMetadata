package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RelationshipCardinality;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

class RelationshipTypeReadContractTest {
  private static final String SEARCH_METADATA = "search_metadata";
  private static final String GET_ENTITY_DETAILS = "get_entity_details";
  private static final String DENIED = "Relationship definition denied";
  private static final String TYPE_NAME = "customerOf";

  @ParameterizedTest
  @ValueSource(longs = {-1, -4294967296L, 4294967296L})
  void invalidPageValuesReturn400(final long value) {
    final String json = "{\"t\":\"o\",\"v\":" + value + "}";
    final String cursor =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    assertAll(
        () -> assertBadPage("size", value),
        () -> assertBadPage("from", value),
        () -> assertBadPage("size", Long.toString(value)),
        () -> assertBadPage("from", Long.toString(value)),
        () -> assertBadPage("cursor", cursor));
  }

  @Test
  void negativeLocalizedDigitsAreRejected() {
    assertBadPage("size", "-٢");
    assertBadPage("from", "-٣");
  }

  private static void assertBadPage(final String parameter, final Object value) {
    final McpSchema.CallToolResult result =
        new DefaultToolContext()
            .callTool(
                mock(Authorizer.class),
                null,
                SEARCH_METADATA,
                contextFor("alice"),
                new McpSchema.CallToolRequest(SEARCH_METADATA, Map.of(parameter, value)));

    assertThat(result.isError()).isTrue();
    final JsonNode error = JsonUtils.valueToTree(result.structuredContent());
    assertThat(error.path("statusCode").asInt()).isEqualTo(400);
    assertThat(error.path("error").asText()).contains("non-negative");
  }

  @ParameterizedTest
  @ValueSource(strings = {"alice", "bob"})
  void deniedCallerReceives403WithoutTheDefinition(final String caller) {
    final CatalogSecurityContext context = contextFor(caller);
    try (final MockedStatic<Entity> registry = mockStatic(Entity.class)) {
      final McpSchema.CallToolResult result =
          new DefaultToolContext()
              .callTool(
                  denyingAuthorizer(context),
                  null,
                  GET_ENTITY_DETAILS,
                  context,
                  new McpSchema.CallToolRequest(GET_ENTITY_DETAILS, definitionRequest()));
      assertThat(result.isError()).isTrue();
      final JsonNode error = JsonUtils.valueToTree(result.structuredContent());
      assertThat(error.path("statusCode").asInt()).isEqualTo(403);
      assertThat(error.path("error").asText()).contains(DENIED);
      assertThat(error.has("rdfPredicate")).isFalse();
    }
  }

  private static Authorizer denyingAuthorizer(final CatalogSecurityContext context) {
    final Authorizer authorizer = mock(Authorizer.class);
    doAnswer(
            invocation -> {
              assertThat(invocation.getArgument(0, CatalogSecurityContext.class)).isSameAs(context);
              assertDefinitionRead(invocation.getArgument(1), invocation.getArgument(2));
              throw new AuthorizationException(DENIED);
            })
        .when(authorizer)
        .authorize(any(), any(), any());
    return authorizer;
  }

  private static void assertDefinitionRead(
      final OperationContext operation, final ResourceContext<?> resource) {
    assertThat(operation.getResource()).isEqualTo(Entity.RELATIONSHIP_TYPE);
    assertThat(operation.getOperations(resource)).containsExactly(MetadataOperation.VIEW_ALL);
    assertThat(resource.getResource()).isEqualTo(Entity.RELATIONSHIP_TYPE);
    assertThat(resource.isEntityTypeLevel()).isFalse();
  }

  @Test
  void permittedNamedReadKeepsGovernedDefinitionFields() throws Exception {
    final RelationshipType definition = governedDefinition();
    try (final MockedStatic<Entity> registry = mockStatic(Entity.class)) {
      registry
          .when(() -> Entity.getEntityByName(Entity.RELATIONSHIP_TYPE, TYPE_NAME, "*", null))
          .thenReturn(definition);
      final JsonNode result =
          JsonUtils.valueToTree(
              new GetEntityTool()
                  .execute(mock(Authorizer.class), contextFor("alice"), definitionRequest()));
      assertThat(result.path("rdfPredicate").asText())
          .isEqualTo(definition.getRdfPredicate().toString());
      assertThat(result.at("/cardinality/sourceMax").asInt()).isEqualTo(1);
      assertThat(result.path("crossGlossaryAllowed").asBoolean()).isFalse();
      assertThat(result.path("entityStatus").asText()).isEqualTo("Approved");
    }
  }

  private static Map<String, Object> definitionRequest() {
    return Map.of("entityType", Entity.RELATIONSHIP_TYPE, "fqn", TYPE_NAME);
  }

  private static RelationshipType governedDefinition() {
    return new RelationshipType()
        .withId(UUID.randomUUID())
        .withName(TYPE_NAME)
        .withFullyQualifiedName(TYPE_NAME)
        .withRdfPredicate(URI.create("https://example.org/customerOf"))
        .withEntityStatus(EntityStatus.APPROVED)
        .withCardinality(new RelationshipCardinality().withSourceMax(1))
        .withCrossGlossaryAllowed(false);
  }

  private static CatalogSecurityContext contextFor(final String caller) {
    return new CatalogSecurityContext(() -> caller, "https", "Bearer", Set.of(), false);
  }
}

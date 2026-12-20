package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;

import jakarta.ws.rs.core.Response;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.util.RestUtil;

class CreateTermRelationToolTest {
  private static Map<String, Object> validRequest() {
    return new HashMap<>(
        Map.of(
            "sourceTermId",
            UUID.randomUUID().toString(),
            "targetTermId",
            UUID.randomUUID().toString(),
            "relationType",
            "relatedTo"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"provenance", "status", "createdBy", "unknown"})
  void refusesExtraInputBeforeAuthorization(final String field) {
    final Map<String, Object> values = validRequest();
    values.put(field, "Manual");
    assertThatThrownBy(() -> new CreateTermRelationTool().execute(null, null, values))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"sourceTermId", "targetTermId", "relationType"})
  void requiresAllThreeFields(final String field) {
    final Map<String, Object> values = validRequest();
    values.remove(field);
    assertThatThrownBy(() -> new CreateTermRelationTool().execute(null, null, values))
        .isInstanceOf(IllegalArgumentException.class);
    values.put(field, "1-1-1-1-1");
    assertThatThrownBy(() -> new CreateTermRelationTool().execute(null, null, values))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void missingPrincipalCannotFallBackToAnAdministrator() {
    final Authorizer authorizer = mock(Authorizer.class);
    final CatalogSecurityContext context = mock(CatalogSecurityContext.class);
    assertThatThrownBy(
            () -> new CreateTermRelationTool().execute(authorizer, context, validRequest()))
        .isInstanceOf(IllegalStateException.class);
    verifyNoInteractions(authorizer);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void successfulUpdatePublishesOnceEvenWithoutAChangeHeader(final boolean includeHeader) {
    final GlossaryTerm term = new GlossaryTerm().withId(UUID.randomUUID()).withVersion(1.1);
    final Response.ResponseBuilder builder = Response.ok(term);
    if (includeHeader) {
      builder.header(RestUtil.CHANGE_CUSTOM_HEADER, EventType.ENTITY_UPDATED);
    }
    try (final Response response = builder.build();
        final MockedStatic<McpChangeEventUtil> events = mockStatic(McpChangeEventUtil.class)) {
      assertThat(CreateTermRelationTool.confirmation(response, "user"))
          .containsEntry("_operation", "updated");
      events.verify(
          () -> McpChangeEventUtil.publishChangeEvent(term, EventType.ENTITY_UPDATED, "user"));
    }
  }

  @Test
  void duplicateDoesNotReportAnUpdate() {
    final GlossaryTerm term = new GlossaryTerm().withId(UUID.randomUUID()).withVersion(1.1);
    try (final Response response =
            Response.ok(term)
                .header(RestUtil.CHANGE_CUSTOM_HEADER, EventType.ENTITY_NO_CHANGE)
                .build();
        final MockedStatic<McpChangeEventUtil> events = mockStatic(McpChangeEventUtil.class)) {
      assertThat(CreateTermRelationTool.confirmation(response, "user"))
          .containsOnlyKeys("id", "version", "_operation")
          .containsEntry("_operation", "unchanged");
      events.verifyNoInteractions();
    }
  }
}

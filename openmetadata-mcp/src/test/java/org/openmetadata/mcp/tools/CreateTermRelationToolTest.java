package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.ws.rs.core.Response;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.util.RestUtil.PutResponse;

class CreateTermRelationToolTest {
  private static final String OPERATION = "_operation";

  private static Map<String, Object> validRequest() {
    return new HashMap<>(
        Map.of(
            "sourceTermFqn", "Finance.Revenue",
            "targetTermFqn", "Finance.Income",
            "relationType", "relatedTo"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"provenance", "status", "createdBy", "unknown"})
  void refusesExtraInputBeforeAuthorization(final String field) {
    final Map<String, Object> values = validRequest();
    values.put(field, "Manual");
    assertThatThrownBy(() -> new CreateTermRelationTool().execute(null, null, values))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(field);
  }

  @ParameterizedTest
  @ValueSource(strings = {"sourceTermFqn", "targetTermFqn", "relationType"})
  void requiresAllThreeFields(final String field) {
    final Map<String, Object> values = validRequest();
    values.put(field, " ");
    assertThatThrownBy(() -> new CreateTermRelationTool().execute(null, null, values))
        .isInstanceOf(IllegalArgumentException.class);
    values.remove(field);
    assertThatThrownBy(() -> new CreateTermRelationTool().execute(null, null, values))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void replyNamesTheSourceTermAndWhatHappenedToIt() {
    assertThat(CreateTermRelationTool.confirmation(response(EventType.ENTITY_UPDATED)))
        .containsOnlyKeys("id", "fullyQualifiedName", "version", OPERATION)
        .containsEntry(OPERATION, "updated");
    assertThat(CreateTermRelationTool.confirmation(response(EventType.ENTITY_NO_CHANGE)))
        .containsEntry(OPERATION, "unchanged");
  }

  @Test
  void aHeldWriteIsReportedAsPendingApproval() {
    final UUID request = UUID.randomUUID();
    assertThat(
            CreateTermRelationTool.confirmation(
                response(EventType.ENTITY_NO_CHANGE).withPendingChangeRequestId(request)))
        .containsEntry(OPERATION, "pendingApproval")
        .containsEntry("changeRequestId", request.toString());
  }

  private static PutResponse<GlossaryTerm> response(final EventType change) {
    final GlossaryTerm term =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withFullyQualifiedName("Finance.Revenue")
            .withVersion(1.1);
    return new PutResponse<>(Response.Status.OK, term, change);
  }
}

package org.openmetadata.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.LineageDetails;

class LineageToolTest {

  private static IllegalArgumentException rejects(Map<String, Object> params) {
    return assertThrows(
        IllegalArgumentException.class, () -> new LineageTool().execute(null, null, params));
  }

  @Test
  void rejectsAnEndpointWithNeitherFqnNorId() {
    Map<String, Object> params = new HashMap<>();
    params.put("fromEntity", Map.of("type", "table"));
    params.put("toEntity", Map.of("type", "table", "fqn", "svc.db.schema.target"));

    String message = rejects(params).getMessage();

    assertTrue(message.contains("fromEntity"), "the failing parameter must be named: " + message);
    assertTrue(
        message.contains("'fqn'") && message.contains("'id'"),
        "the message must name both accepted identifiers so the model can retry without guessing: "
            + message);
    assertTrue(
        message.contains("search results return"),
        "the message should point at the identifier the caller already has: " + message);
  }

  @Test
  void rejectsAnEndpointThatIsNotAnObject() {
    Map<String, Object> params = new HashMap<>();
    params.put("fromEntity", "svc.db.schema.source");
    params.put("toEntity", Map.of("type", "table", "fqn", "svc.db.schema.target"));

    String message = rejects(params).getMessage();

    assertTrue(
        message.contains("must be an object"),
        "a bare string endpoint must be explained, not cast-cast-crashed: " + message);
  }

  @Test
  void rejectsUnsupportedTopLevelArgumentsBeforeResolvingEndpoints() {
    String message = rejects(Map.of("lineageDetail", Map.of("sqlQuery", "SELECT 1"))).getMessage();

    assertTrue(message.contains("lineageDetail"), message);
  }

  @Test
  void rejectsLineageAttributionSuppliedByTheCaller() {
    String message =
        rejects(Map.of("lineageDetails", Map.of("createdBy", "another_user"))).getMessage();

    assertTrue(message.contains("createdBy"), message);
  }

  @Test
  void anEdgeNoSystemReported_isStoredAsAnAgents() {
    assertEquals(LineageDetails.Source.AI_LINEAGE, LineageTool.parseDetails(Map.of()).getSource());
    assertEquals(LineageDetails.Source.AI_LINEAGE, sourceStoredFor("Manual"));
    assertEquals(LineageDetails.Source.DBT_LINEAGE, sourceStoredFor("DbtLineage"));
  }

  private static LineageDetails.Source sourceStoredFor(final String source) {
    return LineageTool.parseDetails(Map.of("lineageDetails", Map.of("source", source))).getSource();
  }

  @Test
  void rejectsAnExplicitNullLineageSource() {
    Map<String, Object> details = new HashMap<>();
    details.put("source", null);
    String message = rejects(Map.of("lineageDetails", details)).getMessage();

    assertTrue(message.contains("lineageDetails.source"), message);
  }

  @Test
  void rejectsTheSourceReservedForRollups() {
    String message =
        rejects(Map.of("lineageDetails", Map.of("source", "ChildAssets"))).getMessage();

    assertTrue(message.contains("ChildAssets"), message);
  }

  @Test
  void rejectsAColumnMappingWithoutADestination() {
    String message =
        rejects(
                Map.of(
                    "lineageDetails",
                    Map.of("columnsLineage", List.of(Map.of("fromColumns", List.of("source.id"))))))
            .getMessage();

    assertTrue(message.contains("toColumn"), message);
  }
}

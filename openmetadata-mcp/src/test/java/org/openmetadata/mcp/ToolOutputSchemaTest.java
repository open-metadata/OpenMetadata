package org.openmetadata.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.mcp.util.McpResponseTrim;

/** ADR:2026-12-15-mcp-tool-output-schemas-name-fields-without-requiring-them */
class ToolOutputSchemaTest {
  private static final JsonSchemaValidator VALIDATOR = new DefaultJsonSchemaValidator();
  private static final List<McpSchema.Tool> TOOLS =
      McpUtils.getToolProperties("json/data/mcp/tools.json");

  @Test
  void everyToolDeclaresAnObjectSchemaThatRequiresNothing() {
    assertThat(TOOLS).isNotEmpty();
    for (McpSchema.Tool tool : TOOLS) {
      Map<String, Object> schema = tool.outputSchema();
      assertThat(schema).as(tool.name()).isNotNull().containsEntry("type", "object");
      assertThat(schema).as(tool.name()).doesNotContainKey("required");
      assertThat(schema.get("additionalProperties")).as(tool.name()).isNotEqualTo(false);
      assertThat(schema.get("properties")).as(tool.name()).isInstanceOf(Map.class);
      assertThat(VALIDATOR.validateSchema(schema).valid()).as(tool.name()).isTrue();
    }
  }

  @Test
  void aResultWithEveryDeclaredFieldNullMatchesEverySchema() {
    // Results are serialized with nulls kept, so a typed field must also accept null.
    for (McpSchema.Tool tool : TOOLS) {
      Map<String, Object> allNull = new HashMap<>();
      ((Map<?, ?>) tool.outputSchema().get("properties"))
          .keySet()
          .forEach(name -> allNull.put((String) name, null));

      JsonSchemaValidator.ValidationResponse validation =
          VALIDATOR.validate(tool.outputSchema(), allNull);

      assertThat(validation.valid()).as(tool.name() + ": " + validation.errorMessage()).isTrue();
    }
  }

  @Test
  void theTruncationEnvelopeMatchesEverySchema() {
    for (McpSchema.Tool tool : TOOLS) {
      Map<String, Object> envelope =
          McpResponseTrim.oversizedEnvelope(
              McpResponseTrim.maxResponseChars() + 1, Map.of("tool", tool.name()), "Narrow it.");

      JsonSchemaValidator.ValidationResponse validation =
          VALIDATOR.validate(tool.outputSchema(), envelope);

      assertThat(validation.valid()).as(tool.name() + ": " + validation.errorMessage()).isTrue();
    }
  }
}

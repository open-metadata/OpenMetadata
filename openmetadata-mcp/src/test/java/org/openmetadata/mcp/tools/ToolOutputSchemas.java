package org.openmetadata.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Map;
import java.util.stream.Collectors;
import org.openmetadata.mcp.McpUtils;

/**
 * Checks a result a tool really returned against the outputSchema it declares, as the SDK does
 * before answering: a result that does not match is sent as an error instead.
 * ADR:2026-12-15-mcp-tool-output-schemas-name-fields-without-requiring-them
 */
final class ToolOutputSchemas {
  private static final JsonSchemaValidator VALIDATOR = new DefaultJsonSchemaValidator();
  private static final Map<String, Map<String, Object>> SCHEMAS =
      McpUtils.getToolProperties("json/data/mcp/tools.json").stream()
          .collect(Collectors.toMap(McpSchema.Tool::name, McpSchema.Tool::outputSchema));

  private ToolOutputSchemas() {}

  static void assertMatchesOutputSchema(final String toolName, final Object result) {
    final Object sent = DefaultToolContext.buildSuccessResult(result, toolName).structuredContent();
    final JsonSchemaValidator.ValidationResponse validation =
        VALIDATOR.validate(SCHEMAS.get(toolName), sent);
    assertThat(validation.valid()).as(toolName + ": " + validation.errorMessage()).isTrue();
  }
}

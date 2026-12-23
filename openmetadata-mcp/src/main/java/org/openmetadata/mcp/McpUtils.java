package org.openmetadata.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.utils.JsonUtils;

@Slf4j
public class McpUtils {

  // tools.json parameters carry a top-level description and examples that clients have never
  // received. See ADR:2026-11-06-mcp-tool-schemas-leave-out-the-tools-json-doc-keys.
  // Tools can opt in to callable examples with a top-level inputSchemaExamples field.
  private static final Set<String> DOC_ONLY_SCHEMA_KEYS = Set.of("description", "examples");
  private static final Map<String, Object> NO_ARGUMENTS_SCHEMA = Map.of("type", "object");

  @SuppressWarnings("unchecked")
  public static List<Map<String, Object>> loadDefinitionsFromJson(String json) {
    try {
      LOG.info("Loaded definitions, content length: {}", json.length());

      JsonNode jsonNode = JsonUtils.readTree(json);
      JsonNode jsonArray = jsonNode.get("tools");

      if (jsonArray == null || !jsonArray.isArray()) {
        LOG.error("Invalid MCP tools file format. Expected 'tools' array.");
        return new ArrayList<>();
      }

      List<Map<String, Object>> toolOrPrompt = new ArrayList<>();
      for (JsonNode toolNode : jsonArray) {
        String name = toolNode.get("name").asText();
        Map<String, Object> toolDef = JsonUtils.convertValue(toolNode, Map.class);
        toolOrPrompt.add(toolDef);
        LOG.info("Tool/Prompt found: {} with definition: {}", name, toolDef);
      }

      LOG.info("Found {} tool/prompts definitions", toolOrPrompt.size());
      return toolOrPrompt;
    } catch (Exception e) {
      LOG.error("Error loading tool definitions: {}", e.getMessage(), e);
      throw e;
    }
  }

  public static String getJsonFromFile(String path) {
    try {
      return CommonUtil.getResourceAsStream(McpServer.class.getClassLoader(), path);
    } catch (Exception ex) {
      LOG.error("Error loading JSON file: {}", path, ex);
      return null;
    }
  }

  public static List<McpSchema.Tool> getToolProperties(String jsonFilePath) {
    try {
      List<McpSchema.Tool> result = new ArrayList<>();
      String json = getJsonFromFile(jsonFilePath);
      List<Map<String, Object>> cachedTools = loadDefinitionsFromJson(json);
      if (cachedTools == null || cachedTools.isEmpty()) {
        LOG.error("No tool definitions were loaded!");
        throw new RuntimeException("Failed to load tool definitions");
      }
      LOG.debug("Successfully loaded {} tool definitions", cachedTools.size());
      for (Map<String, Object> toolDef : cachedTools) {
        result.add(buildTool(toolDef));
      }
      return result;
    } catch (Exception e) {
      LOG.error("Error during server startup", e);
      throw new RuntimeException("Failed to start MCP server", e);
    }
  }

  private static McpSchema.Tool buildTool(Map<String, Object> toolDef) {
    String name = (String) toolDef.get("name");
    String title = (String) toolDef.get("title");
    String description = (String) toolDef.get("description");
    Map<String, Object> schema =
        new LinkedHashMap<>(
            Objects.requireNonNullElse(
                JsonUtils.getMap(toolDef.get("parameters")), NO_ARGUMENTS_SCHEMA));
    schema.keySet().removeAll(DOC_ONLY_SCHEMA_KEYS);
    Object examples = toolDef.get("inputSchemaExamples");
    if (examples != null) {
      schema.put("examples", examples);
    }
    // The SDK checks every successful result against outputSchema and replaces one that does not
    // match with an error.
    // ADR:2026-12-15-mcp-tool-output-schemas-name-fields-without-requiring-them
    McpSchema.Tool.Builder builder =
        McpSchema.Tool.builder(name, schema)
            .title(title)
            .description(description)
            .outputSchema(JsonUtils.getMap(toolDef.get("outputSchema")));
    McpSchema.ToolAnnotations annotations = buildToolAnnotations(toolDef, title);
    if (annotations != null) {
      builder.annotations(annotations);
    }
    return builder.build();
  }

  @SuppressWarnings("unchecked")
  private static McpSchema.ToolAnnotations buildToolAnnotations(
      Map<String, Object> toolDef, String title) {
    // openWorldHint defaults to true per the MCP spec when omitted, which would mislabel every
    // tool here as reaching external/public systems. All tools only read/write our own
    // OpenMetadata catalog, so tools.json sets it to false explicitly for each tool.
    McpSchema.ToolAnnotations result = null;
    Map<String, Object> annotations = (Map<String, Object>) toolDef.get("annotations");
    if (annotations != null) {
      result =
          new McpSchema.ToolAnnotations(
              title,
              (Boolean) annotations.get("readOnlyHint"),
              (Boolean) annotations.get("destructiveHint"),
              (Boolean) annotations.get("idempotentHint"),
              (Boolean) annotations.get("openWorldHint"),
              (Boolean) annotations.get("returnDirect"));
    }
    return result;
  }

  public static List<McpSchema.Prompt> getPrompts(String jsonFilePath) {
    try {
      String json = getJsonFromFile(jsonFilePath);
      if (json == null || json.isEmpty()) {
        LOG.error("No prompts definitions were loaded from file: {}", jsonFilePath);
      }
      List<Map<String, Object>> cachedPrompts = loadDefinitionsFromJson(json);

      return cachedPrompts.stream()
          .map(
              promptDef -> {
                String name = (String) promptDef.get("name");
                String description = (String) promptDef.get("description");
                List<McpSchema.PromptArgument> arguments =
                    JsonUtils.readOrConvertValues(
                        promptDef.get("arguments"), McpSchema.PromptArgument.class);
                return McpSchema.Prompt.builder(name)
                    .description(description)
                    .arguments(arguments)
                    .build();
              })
          .toList();
    } catch (Exception e) {
      LOG.error("Error during server startup", e);
      throw new RuntimeException("Failed to start MCP server", e);
    }
  }
}

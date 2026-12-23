package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.List;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Maps lifeCycle.{created,updated,accessed}.timestamp as dates in every index, so a range such as
 * {@code now-30d} finds stale assets. It is declared here, once, instead of in each mapping file of
 * each language, so no index can miss it; the mapping files do not show it. Runs whether or not
 * field hardening is on, and before the drift hash, so a change here triggers a reindex.
 * ADR:2026-12-01-mcp-returns-and-filters-source-lifecycle-times
 */
public final class LifeCycleIndexMapping {
  private static final String LIFE_CYCLE = "lifeCycle";
  private static final String PROPERTIES = "properties";
  private static final String TYPE = "type";
  private static final String TIMESTAMP = "timestamp";
  private static final List<String> STAGES = List.of("created", "updated", "accessed");

  private LifeCycleIndexMapping() {}

  public static String withDateTimestamps(String mappingContent) {
    String result = mappingContent;
    if (!nullOrEmpty(mappingContent)) {
      JsonNode root = JsonUtils.readTree(mappingContent);
      if (root.path("mappings").path(PROPERTIES) instanceof ObjectNode properties) {
        declare(properties);
        result = JsonUtils.pojoToJson(root);
      }
    }
    return result;
  }

  /** Adds what is missing and never overwrites a type a mapping file already declares. */
  private static void declare(ObjectNode properties) {
    boolean undeclared = !properties.has(LIFE_CYCLE);
    ObjectNode lifeCycle = properties.withObjectProperty(LIFE_CYCLE);
    if (undeclared) {
      lifeCycle.put(TYPE, "object").put("dynamic", false);
    }
    ObjectNode stages = lifeCycle.withObjectProperty(PROPERTIES);
    STAGES.forEach(
        stage ->
            stages
                .withObjectProperty(stage)
                .withObjectProperty(PROPERTIES)
                .withObjectProperty(TIMESTAMP)
                .putIfAbsent(TYPE, TextNode.valueOf("date")));
  }
}

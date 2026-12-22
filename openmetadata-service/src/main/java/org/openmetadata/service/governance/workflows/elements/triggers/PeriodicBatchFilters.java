/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.governance.workflows.elements.triggers;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Reads the search filters of a periodic batch trigger in every form they have been stored in: an
 * object of entity type to search query, a search query stored as a string, or the object of
 * entity type to search query stored as a string (left by migrations of older workflows). A blank
 * value, an empty string and {@code {}} mean no filter. A search query is a JSON object with a
 * top-level {@code query}: the search engine ignores any other object, so the run would take every
 * entity of the type. ADR:2026-12-18-a-periodic-batch-filter-is-a-search-query-checked-on-save
 */
@Slf4j
public final class PeriodicBatchFilters {
  static final String DEFAULT_KEY = "default";
  static final String QUERY_KEY = "query";

  private PeriodicBatchFilters() {}

  /** The search query the trigger runs for {@code entityType}, or null when it has none. */
  public static String filterFor(Object filters, String entityType) {
    Map<String, String> byEntityType = entityFilters(filters);
    String filter = null;
    if (byEntityType != null) {
      filter = forEntityType(byEntityType, entityType);
    } else if (filters instanceof String text) {
      // Jackson binds the schema's oneOf (string | object) to Object; any other shape (an array)
      // is rejected on save by invalidFilters, and runs with no filter rather than failing to
      // deploy.
      filter = WorkflowTriggerFilters.sanitizeFilterValue(text);
    }
    return filter;
  }

  /**
   * One line per filter value that is not a search query, naming where it is ({@code filters}
   * itself, or the entity type it is stored for). Empty when every value is valid or blank.
   */
  public static List<String> invalidFilters(Object filters) {
    List<String> invalid = new ArrayList<>();
    if (filters != null && !isStringifiedQueryOrBlank(filters)) {
      Map<String, String> byEntityType = entityFilters(filters);
      if (byEntityType == null) {
        invalid.add("filters");
      } else {
        byEntityType.entrySet().stream()
            .filter(entry -> !isQueryOrBlank(entry.getValue()))
            .forEach(entry -> invalid.add("filters.%s".formatted(entry.getKey())));
      }
    }
    return List.copyOf(invalid);
  }

  /**
   * The filters as entity type to search query, or null when they are one search query for every
   * type. A stored string that is not an object of strings is kept as one query, so a run sends
   * it to search as it is, and the search engine reports what is wrong with it.
   */
  static Map<String, String> entityFilters(Object filters) {
    // Jackson binds the schema's oneOf (string | object) to Object: a String or a Map.
    Map<String, String> byEntityType = null;
    if (filters instanceof Map<?, ?> map) {
      byEntityType = textValues(JsonUtils.valueToTree(map));
    } else if (filters instanceof String text) {
      JsonNode parsed = parseOrNull(text);
      // Told apart by value shape, not by a "query" key: "query" is also an entity type, and a
      // search query's top-level "query" is an object while an entity map holds only text.
      boolean isEntityMap = parsed != null && parsed.isObject() && !parsed.isEmpty();
      byEntityType = isEntityMap && allText(parsed) ? textValues(parsed) : null;
    }
    return byEntityType;
  }

  // An entity type with no value falls back to the default; one set to "{}" runs unfiltered.
  private static String forEntityType(Map<String, String> byEntityType, String entityType) {
    String specific = byEntityType.get(entityType);
    return WorkflowTriggerFilters.sanitizeFilterValue(
        nullOrEmpty(specific) ? byEntityType.get(DEFAULT_KEY) : specific);
  }

  private static boolean isStringifiedQueryOrBlank(Object filters) {
    return filters instanceof String text && entityFilters(text) == null && isQueryOrBlank(text);
  }

  /** Blank, or a JSON object whose top-level {@code query} is an object. */
  static boolean isQueryOrBlank(String filter) {
    String sanitized = WorkflowTriggerFilters.sanitizeFilterValue(filter);
    JsonNode parsed = sanitized == null ? null : parseOrNull(sanitized);
    return sanitized == null
        || (parsed != null && parsed.isObject() && parsed.path(QUERY_KEY).isObject());
  }

  private static boolean allText(JsonNode object) {
    boolean isAllText = true;
    for (JsonNode value : object) {
      isAllText = isAllText && (value.isTextual() || value.isNull());
    }
    return isAllText;
  }

  // A value that is not text is kept as its JSON, so the save-time check reports it.
  private static Map<String, String> textValues(JsonNode object) {
    Map<String, String> values = new LinkedHashMap<>();
    object.fields().forEachRemaining(entry -> values.put(entry.getKey(), textOf(entry.getValue())));
    return values;
  }

  private static String textOf(JsonNode value) {
    String text = null;
    if (value.isTextual()) {
      text = value.asText();
    } else if (!value.isNull()) {
      text = value.toString();
    }
    return text;
  }

  private static JsonNode parseOrNull(String text) {
    JsonNode parsed = null;
    try {
      parsed = JsonUtils.readTree(text);
    } catch (JsonParsingException e) {
      LOG.debug("Periodic batch filter is not JSON: {}", e.getMessage());
    }
    return parsed;
  }
}

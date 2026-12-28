package org.openmetadata.service.glossary;

import static org.openmetadata.service.glossary.GlossaryPropertyPatchOperations.DEFINITIONS_FIELD;
import static org.openmetadata.service.glossary.GlossaryPropertyPatchOperations.VALUES_FIELD;

import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonPatch;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import java.util.LinkedHashMap;
import java.util.Map;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;

/**
 * A glossary or term stores no empty property container, so a client adds the first definition or
 * value under a container it was not shown. Writing the whole container instead would replace one
 * that another editor wrote since that read, so the patch is applied as if the absent container
 * were empty: an append or a single key then keeps what is there
 * (ADR:2026-11-12-glossary-terms-declare-their-own-properties-and-values).
 */
public final class GlossaryPropertyContainers {
  private static final String OP = "op";
  private static final String PATH = "path";
  private static final String VALUE = "value";
  private static final String ADD = "add";

  private GlossaryPropertyContainers() {}

  /** {@code patch} with the term's absent containers it writes into created empty first. */
  public static JsonPatch forTerm(final GlossaryTerm stored, final JsonPatch patch) {
    final Map<String, JsonValue> absent = new LinkedHashMap<>();
    if (stored.getPropertyDefinitions() == null) {
      absent.put(DEFINITIONS_FIELD, JsonValue.EMPTY_JSON_ARRAY);
    }
    if (stored.getPropertyValues() == null) {
      absent.put(VALUES_FIELD, JsonValue.EMPTY_JSON_OBJECT);
    }
    return withContainers(patch, absent);
  }

  /** {@code patch} with the glossary's definition list created empty first when it is absent. */
  public static JsonPatch forGlossary(final Glossary stored, final JsonPatch patch) {
    final Map<String, JsonValue> absent =
        stored.getPropertyDefinitions() == null
            ? Map.of(DEFINITIONS_FIELD, JsonValue.EMPTY_JSON_ARRAY)
            : Map.of();
    return withContainers(patch, absent);
  }

  static JsonPatch withContainers(final JsonPatch patch, final Map<String, JsonValue> absent) {
    final JsonArrayBuilder operations = Json.createArrayBuilder();
    boolean created = false;
    for (final Map.Entry<String, JsonValue> container : absent.entrySet()) {
      if (writesInside(patch, container.getKey())) {
        operations.add(
            Json.createObjectBuilder()
                .add(OP, ADD)
                .add(PATH, "/" + container.getKey())
                .add(VALUE, container.getValue()));
        created = true;
      }
    }
    patch.toJsonArray().forEach(operations::add);
    return created ? Json.createPatch(operations.build()) : patch;
  }

  private static boolean writesInside(final JsonPatch patch, final String field) {
    final String inside = "/" + field + "/";
    return patch.toJsonArray().stream()
        .map(JsonValue::asJsonObject)
        .map(operation -> operation.get(PATH))
        .anyMatch(path -> path instanceof JsonString text && text.getString().startsWith(inside));
  }
}

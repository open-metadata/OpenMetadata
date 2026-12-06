/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.ontology;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.StreamSupport;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * The content digest of a definition, as a declined-definition record keys it.
 *
 * <p>The digest is the SHA-256 of the definition's canonical JSON, which {@link #canonicalJson}
 * builds in these steps:
 *
 * <ol>
 *   <li>The definition is written to JSON and read back into its own class, the round trip a stored
 *       draft takes. A field sent as {@code null} and a field left out both end as the schema's
 *       default.
 *   <li>The fields in {@link #DROPPED_FIELDS} are removed: the ones a tool or the server sets afresh
 *       on every run, and the ones the schema marks read only.
 *   <li>The {@code ontology} reference and each owner are reduced to their id and type.
 *   <li>Null fields and empty arrays are removed at every depth.
 *   <li>Object keys are sorted, numbers lose their trailing zeros, and each array the schema marks
 *       as a set ({@code uniqueItems}) is sorted by the text of its elements and stripped of
 *       duplicates.
 *   <li>The result is written as compact JSON in UTF-8 and hashed.
 * </ol>
 */
public final class OntologyDefinitionDigest {
  /**
   * The fields that leave the canonical form. The first seven are set by the tool that proposes the
   * definition or by the server on every write. The last three the schema marks {@code readOnly}
   * and derives from other rows ({@code superClasses} and {@code subClasses} from the subclass
   * axioms, {@code lifecycleStatus} from the ontology's releases).
   */
  static final Set<String> DROPPED_FIELDS =
      Set.of(
          "id",
          "version",
          "updatedAt",
          "updatedBy",
          "href",
          "changeDescription",
          "incrementalChangeDescription",
          "impersonatedBy",
          "lifecycleStatus",
          "superClasses",
          "subClasses");

  private static final List<String> BINDING_KEY_FIELDS =
      List.of("tableId", "role", "subjectKey", "rowFilter");
  private static final String SCHEMA_FOLDER = "/json/schema/entity/data/";
  private static final Map<Class<?>, String> SCHEMAS =
      Map.of(
          OntologyConcept.class, "ontologyConcept.json",
          OntologyProperty.class, "ontologyProperty.json",
          OntologyAxiom.class, "ontologyAxiom.json");
  private static final Map<Class<?>, Set<String>> SET_FIELDS = new ConcurrentHashMap<>();

  private OntologyDefinitionDigest() {}

  public static String of(final OntologyDefinition definition) {
    return DigestUtils.sha256Hex(canonicalJson(definition));
  }

  /**
   * The digest of a table binding, which a record keys by what a reviewer rejects: the table, the
   * role, the subject key and the row filter. The class stays out, because a record keeps it as its
   * IRI, and so do the columns and their joins, so a binding that maps fewer columns is the same
   * declined binding. The subject key keeps its order, because a contributing table pairs its key
   * with the identity table's by position.
   */
  public static String ofBinding(final OntologyBindingChange binding) {
    final JsonNode tree =
        JsonUtils.valueToTree(
            JsonUtils.readValue(JsonUtils.pojoToJson(binding), OntologyBindingChange.class));
    final ObjectNode content = JsonUtils.getObjectNode();
    BINDING_KEY_FIELDS.stream()
        .filter(tree::has)
        .forEach(field -> content.set(field, tree.get(field).deepCopy()));
    return DigestUtils.sha256Hex(OntologyJson.canonical(withoutEmpty(content)).toString());
  }

  /** The digest of a shape's constraints, in the order they were authored. */
  public static String ofShapeConstraints(final OntologyShape shape) {
    final JsonNode tree =
        JsonUtils.valueToTree(
            JsonUtils.readValue(JsonUtils.pojoToJson(shape), OntologyShape.class));
    final ObjectNode content = JsonUtils.getObjectNode();
    content.set("constraints", tree.path("constraints").deepCopy());
    return DigestUtils.sha256Hex(OntologyJson.canonical(withoutEmpty(content)).toString());
  }

  static String canonicalJson(final OntologyDefinition definition) {
    final JsonNode tree =
        JsonUtils.valueToTree(
            JsonUtils.readValue(JsonUtils.pojoToJson(definition), definition.getClass()));
    final ObjectNode content = tree.deepCopy();
    DROPPED_FIELDS.forEach(content::remove);
    reduceReferences(content);
    final JsonNode canonical = OntologyJson.canonical(withoutEmpty(content));
    setFieldsOf(definition.getClass()).forEach(field -> sortAsSet(canonical, field));
    return canonical.toString();
  }

  /** The names of the arrays that the definition's schema marks {@code uniqueItems}. */
  static Set<String> setFieldsOf(final Class<?> definitionClass) {
    return SET_FIELDS.computeIfAbsent(definitionClass, OntologyDefinitionDigest::readSetFields);
  }

  private static Set<String> readSetFields(final Class<?> definitionClass) {
    final String schema = SCHEMAS.get(definitionClass);
    final Set<String> fields = new TreeSet<>();
    if (schema == null) {
      return fields;
    }
    try (InputStream stream =
        OntologyDefinitionDigest.class.getResourceAsStream(SCHEMA_FOLDER + schema)) {
      if (stream == null) {
        throw new IllegalStateException("Schema " + SCHEMA_FOLDER + schema + " is not packaged");
      }
      final JsonNode properties =
          JsonUtils.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
              .get("properties");
      properties
          .properties()
          .forEach(
              property -> {
                if (property.getValue().path("uniqueItems").asBoolean(false)) {
                  fields.add(property.getKey());
                }
              });
      return fields;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void reduceReferences(final ObjectNode content) {
    if (content.path("ontology").isObject()) {
      content.set("ontology", idAndType(content.get("ontology")));
    }
    if (content.path("owners").isArray()) {
      final ArrayNode owners = JsonUtils.getObjectMapper().createArrayNode();
      content.get("owners").forEach(owner -> owners.add(idAndType(owner)));
      content.set("owners", owners);
    }
  }

  private static ObjectNode idAndType(final JsonNode reference) {
    final ObjectNode reduced = JsonUtils.getObjectNode();
    reduced.set("id", reference.get("id"));
    reduced.set("type", reference.get("type"));
    return reduced;
  }

  private static JsonNode withoutEmpty(final JsonNode value) {
    if (value instanceof ObjectNode object) {
      final ObjectNode kept = JsonUtils.getObjectNode();
      object
          .properties()
          .forEach(
              entry -> {
                final JsonNode child = withoutEmpty(entry.getValue());
                if (!child.isNull() && !(child.isArray() && child.isEmpty())) {
                  kept.set(entry.getKey(), child);
                }
              });
      return kept;
    }
    if (value.isArray()) {
      final ArrayNode items = JsonUtils.getObjectMapper().createArrayNode();
      value.forEach(item -> items.add(withoutEmpty(item)));
      return items;
    }
    return value;
  }

  private static void sortAsSet(final JsonNode canonical, final String field) {
    if (canonical.get(field) instanceof ArrayNode array) {
      final List<JsonNode> ordered =
          StreamSupport.stream(array.spliterator(), false)
              .sorted(Comparator.comparing(JsonNode::toString))
              .distinct()
              .toList();
      ((ObjectNode) canonical)
          .set(field, JsonUtils.getObjectMapper().createArrayNode().addAll(ordered));
    }
  }
}

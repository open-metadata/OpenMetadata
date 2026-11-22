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
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * The content digest of a definition, as a declined-definition record keys it.
 *
 * <p>The digest is the SHA-256 of the definition's canonical JSON: keys sorted, null fields left
 * out, the {@code ontology} reference reduced to its id and type, and the fields the server or a
 * generator sets afresh on every run left out ({@link #VOLATILE_FIELDS}). Two runs that propose the
 * same definition therefore agree, and a changed label, domain or range does not.
 */
public final class OntologyDefinitionDigest {
  static final Set<String> VOLATILE_FIELDS =
      Set.of("id", "version", "updatedAt", "updatedBy", "href", "changeDescription");

  private OntologyDefinitionDigest() {}

  public static String of(final OntologyDefinition definition) {
    return DigestUtils.sha256Hex(canonicalJson(definition));
  }

  static String canonicalJson(final OntologyDefinition definition) {
    final JsonNode tree = JsonUtils.valueToTree(definition);
    final ObjectNode content = tree.deepCopy();
    VOLATILE_FIELDS.forEach(content::remove);
    if (content.has("ontology") && content.get("ontology").isObject()) {
      final ObjectNode reference = JsonUtils.getObjectNode();
      reference.set("id", content.get("ontology").get("id"));
      reference.set("type", content.get("ontology").get("type"));
      content.set("ontology", reference);
    }
    return OntologyJson.canonical(withoutNulls(content)).toString();
  }

  private static JsonNode withoutNulls(final JsonNode value) {
    if (value instanceof ObjectNode object) {
      final ObjectNode kept = JsonUtils.getObjectNode();
      object
          .properties()
          .forEach(
              entry -> {
                if (!entry.getValue().isNull()) {
                  kept.set(entry.getKey(), withoutNulls(entry.getValue()));
                }
              });
      return kept;
    }
    if (value.isArray()) {
      final var items = JsonUtils.getObjectMapper().createArrayNode();
      value.forEach(item -> items.add(withoutNulls(item)));
      return items;
    }
    return value;
  }
}

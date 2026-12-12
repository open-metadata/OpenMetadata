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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.utils.JsonUtils;

class OntologyDefinitionDigestTest {
  private static final UUID ONTOLOGY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final String ONTOLOGY_JSON =
      "{\"id\":\"00000000-0000-0000-0000-0000000000a1\",\"type\":\"ontology\"}";
  private static final String ORDER_CANONICAL =
      "{\"abstract\":false,\"conceptType\":\"OWL_CLASS\",\"deleted\":false,\"deprecated\":false,\"description\":\"A purchase a customer placed\",\"displayName\":\"Order\",\"fullyQualifiedName\":\"sales.Order\",\"iri\":\"https://example.org/sales/Order\",\"name\":\"Order\",\"ontology\":{\"id\":\"00000000-0000-0000-0000-0000000000a1\",\"type\":\"ontology\"},\"provider\":\"user\"}";
  private static final String ORDER_DIGEST =
      "d1bef0ebba86898d77e8b761c7d6c1c67a6de316a2d48a8e1595a714077b991b";
  private static final String TOTAL_CANONICAL =
      "{\"deleted\":false,\"deprecated\":false,\"domain\":[\"https://example.org/sales/Order\"],\"fullyQualifiedName\":\"sales.total\",\"iri\":\"https://example.org/sales/total\",\"isIdentifier\":false,\"kind\":\"DATA\",\"name\":\"total\",\"ontology\":{\"id\":\"00000000-0000-0000-0000-0000000000a1\",\"type\":\"ontology\"},\"provider\":\"user\",\"range\":[\"http://www.w3.org/2001/XMLSchema#decimal\"]}";
  private static final String TOTAL_DIGEST =
      "dede90b4844e19579b0fc16accf3937493626d37d4cc668960eb95bdece30d10";

  /** The 21 fields that carry a schema default in a concept, a property or an axiom. */
  private static Stream<Arguments> fieldsWithADefault() {
    return Stream.concat(
        Stream.of(
                "synonyms",
                "conceptMappings",
                "deleted",
                "provider",
                "abstract",
                "deprecated",
                "superClasses",
                "subClasses")
            .map(field -> Arguments.of(OntologyConcept.class, ORDER_JSON, field)),
        Stream.concat(
            Stream.of(
                    "deleted",
                    "provider",
                    "domain",
                    "range",
                    "enumValues",
                    "isIdentifier",
                    "characteristics",
                    "propertyChain",
                    "disjointWith",
                    "superProperties",
                    "deprecated")
                .map(field -> Arguments.of(OntologyProperty.class, TOTAL_JSON, field)),
            Stream.of("deleted", "provider")
                .map(field -> Arguments.of(OntologyAxiom.class, AXIOM_JSON, field))));
  }

  private static final String ORDER_JSON =
      "{\"name\":\"Order\",\"fullyQualifiedName\":\"sales.Order\",\"displayName\":\"Order\","
          + "\"description\":\"A purchase a customer placed\","
          + "\"iri\":\"https://example.org/sales/Order\",\"conceptType\":\"OWL_CLASS\","
          + "\"ontology\":"
          + ONTOLOGY_JSON
          + "}";
  private static final String TOTAL_JSON =
      "{\"name\":\"total\",\"fullyQualifiedName\":\"sales.total\","
          + "\"iri\":\"https://example.org/sales/total\",\"kind\":\"DATA\","
          + "\"domain\":[\"https://example.org/sales/Order\"],"
          + "\"range\":[\"http://www.w3.org/2001/XMLSchema#decimal\"],\"ontology\":"
          + ONTOLOGY_JSON
          + "}";
  private static final String AXIOM_JSON =
      "{\"name\":\"orderIsAThing\",\"axiomType\":\"SUBCLASS_OF\","
          + "\"subjectIri\":\"https://example.org/sales/Order\","
          + "\"targetIri\":\"https://example.org/sales/Thing\",\"ontology\":"
          + ONTOLOGY_JSON
          + "}";

  @Test
  void aClassHasTheDigestOfItsCanonicalContent() {
    assertEquals(ORDER_CANONICAL, OntologyDefinitionDigest.canonicalJson(order()));
    assertEquals(ORDER_DIGEST, OntologyDefinitionDigest.of(order()));
  }

  @Test
  void aPropertyHasTheDigestOfItsCanonicalContent() {
    assertEquals(TOTAL_CANONICAL, OntologyDefinitionDigest.canonicalJson(total()));
    assertEquals(TOTAL_DIGEST, OntologyDefinitionDigest.of(total()));
  }

  @Test
  void theDigestIsTheSha256OfTheCompactUtf8Text() {
    final OntologyConcept accented = order().withDisplayName("Commande été");
    final String canonical = OntologyDefinitionDigest.canonicalJson(accented);

    assertTrue(canonical.contains("\"displayName\":\"Commande été\""), canonical);
    assertFalse(canonical.contains("\\u00e9"), canonical);
    assertFalse(canonical.contains(": ") || canonical.contains(", "), canonical);
    assertEquals(
        DigestUtils.sha256Hex(canonical.getBytes(StandardCharsets.UTF_8)),
        OntologyDefinitionDigest.of(accented));
  }

  @Test
  void aNumberKeepsNoTrailingZerosSoTenIsWrittenAsOneETen() {
    final OntologyAxiom restricted =
        JsonUtils.readValue(
            "{\"name\":\"r\",\"axiomType\":\"SUBCLASS_OF\","
                + "\"subjectIri\":\"https://example.org/sales/Order\",\"expressions\":["
                + "{\"kind\":\"RESTRICTION\",\"propertyIri\":\"https://example.org/sales/line\","
                + "\"restrictionKind\":\"MIN\",\"cardinality\":10}]}",
            OntologyAxiom.class);

    assertTrue(
        OntologyDefinitionDigest.canonicalJson(restricted).contains("\"cardinality\":1E+1"),
        OntologyDefinitionDigest.canonicalJson(restricted));
  }

  @Test
  void aFreshIdVersionAndAuthorshipDoNotChangeTheDigest() {
    final OntologyConcept again =
        order()
            .withId(UUID.randomUUID())
            .withVersion(0.7)
            .withUpdatedAt(1_763_800_000_000L)
            .withUpdatedBy("a generator")
            .withHref(URI.create("https://example.org/api/v1/ontologyConcepts/1"));

    assertEquals(ORDER_DIGEST, OntologyDefinitionDigest.of(again));
  }

  @Test
  void theOntologyReferenceCountsOnlyThroughItsId() {
    final OntologyConcept described =
        order()
            .withOntology(
                new EntityReference()
                    .withId(ONTOLOGY)
                    .withType("ontology")
                    .withName("sales")
                    .withDisplayName("Sales model")
                    .withDescription("Renamed since the last run"));

    assertEquals(ORDER_DIGEST, OntologyDefinitionDigest.of(described));
  }

  @Test
  void aChangedLabelOrDomainGivesANewDigest() {
    final String relabeled = OntologyDefinitionDigest.of(order().withDisplayName("Purchase"));
    final String redomained =
        OntologyDefinitionDigest.of(
            total().withDomain(List.of(URI.create("https://example.org/sales/Invoice"))));

    assertNotEquals(ORDER_DIGEST, relabeled);
    assertNotEquals(TOTAL_DIGEST, redomained);
    assertNotEquals(relabeled, redomained);
  }

  @Test
  void aChangedRangeParentClassOrOwnerGivesANewDigest() {
    final String range =
        OntologyDefinitionDigest.of(
            total().withRange(List.of(URI.create("http://www.w3.org/2001/XMLSchema#string"))));
    final String parent =
        OntologyDefinitionDigest.of(
            JsonUtils.readValue(AXIOM_JSON, OntologyAxiom.class)
                .withTargetIri(URI.create("https://example.org/sales/Other")));
    final String owned =
        OntologyDefinitionDigest.of(
            order().withOwners(List.of(reference(UUID.randomUUID(), "user"))));

    assertNotEquals(TOTAL_DIGEST, range);
    assertNotEquals(
        OntologyDefinitionDigest.of(JsonUtils.readValue(AXIOM_JSON, OntologyAxiom.class)), parent);
    assertNotEquals(ORDER_DIGEST, owned);
  }

  @Test
  void theOrderOfKeysInTheJsonDoesNotMatter() {
    final String forward =
        "{\"name\":\"Order\",\"iri\":\"https://example.org/sales/Order\",\"id\":\"%s\"}"
            .formatted(UUID.randomUUID());
    final String backward =
        "{\"id\":\"%s\",\"iri\":\"https://example.org/sales/Order\",\"name\":\"Order\"}"
            .formatted(UUID.randomUUID());

    assertEquals(
        OntologyDefinitionDigest.of(JsonUtils.readValue(forward, OntologyConcept.class)),
        OntologyDefinitionDigest.of(JsonUtils.readValue(backward, OntologyConcept.class)));
  }

  @ParameterizedTest(name = "{1} of {0}")
  @MethodSource("fieldsWithADefault")
  void aFieldSentAsNullAndTheSameFieldLeftOutGiveOneDigest(
      final Class<? extends OntologyDefinition> type, final String json, final String field) {
    final JsonNode withoutIt = JsonUtils.readTree(json);
    ((com.fasterxml.jackson.databind.node.ObjectNode) withoutIt).remove(field);
    final JsonNode withNull = withoutIt.deepCopy();
    ((com.fasterxml.jackson.databind.node.ObjectNode) withNull).putNull(field);

    assertEquals(
        OntologyDefinitionDigest.of(JsonUtils.readValue(withoutIt.toString(), type)),
        OntologyDefinitionDigest.of(JsonUtils.readValue(withNull.toString(), type)),
        field);
  }

  @Test
  void aNullThatTurnsOffADefaultedFieldStillMatchesTheDefaultedDefinition() {
    final OntologyConcept sentAsNulls =
        JsonUtils.readValue(
            ORDER_JSON.substring(0, ORDER_JSON.length() - 1)
                + ",\"synonyms\":null,\"deleted\":null,\"provider\":null,\"abstract\":null}",
            OntologyConcept.class);

    assertEquals(ORDER_DIGEST, OntologyDefinitionDigest.of(sentAsNulls));
  }

  @Test
  void aConceptWithoutATypeTakesTheSchemaDefaultAndAnAxiomItsProvenance() {
    final String concept =
        OntologyDefinitionDigest.canonicalJson(
            JsonUtils.readValue(
                "{\"name\":\"Order\",\"iri\":\"https://example.org/sales/Order\"}",
                OntologyConcept.class));
    final String axiom =
        OntologyDefinitionDigest.canonicalJson(
            JsonUtils.readValue(AXIOM_JSON, OntologyAxiom.class));

    assertEquals(
        "{\"abstract\":false,\"conceptType\":\"BOTH\",\"deleted\":false,\"deprecated\":false,"
            + "\"iri\":\"https://example.org/sales/Order\",\"name\":\"Order\",\"provider\":\"user\"}",
        concept);
    assertEquals(
        "{\"axiomType\":\"SUBCLASS_OF\",\"deleted\":false,\"name\":\"orderIsAThing\","
            + "\"ontology\":"
            + ONTOLOGY_JSON
            + ",\"provenance\":\"Manual\",\"provider\":\"user\","
            + "\"subjectIri\":\"https://example.org/sales/Order\","
            + "\"targetIri\":\"https://example.org/sales/Thing\"}",
        axiom);
  }

  @Test
  void theOrderOfAnArrayTheSchemaTreatsAsASetDoesNotMatter() {
    final OntologyProperty forward =
        total()
            .withDomain(
                List.of(
                    URI.create("https://example.org/sales/Order"),
                    URI.create("https://example.org/sales/Invoice")))
            .withRange(
                List.of(
                    URI.create("http://www.w3.org/2001/XMLSchema#string"),
                    URI.create("http://www.w3.org/2001/XMLSchema#decimal")));
    final OntologyProperty backward =
        total()
            .withDomain(
                List.of(
                    URI.create("https://example.org/sales/Invoice"),
                    URI.create("https://example.org/sales/Order")))
            .withRange(
                List.of(
                    URI.create("http://www.w3.org/2001/XMLSchema#decimal"),
                    URI.create("http://www.w3.org/2001/XMLSchema#string")));
    final OntologyConcept synonymsForward =
        order().withSynonyms(new java.util.LinkedHashSet<>(List.of("Purchase", "Sale")));
    final OntologyConcept synonymsBackward =
        order().withSynonyms(new java.util.LinkedHashSet<>(List.of("Sale", "Purchase")));

    assertEquals(OntologyDefinitionDigest.of(forward), OntologyDefinitionDigest.of(backward));
    assertEquals(
        OntologyDefinitionDigest.of(synonymsForward),
        OntologyDefinitionDigest.of(synonymsBackward));
  }

  @Test
  void theOrderOfAnOrderedArrayDoesMatter() {
    final OntologyProperty chain =
        total()
            .withPropertyChain(
                List.of(
                    URI.create("https://example.org/sales/a"),
                    URI.create("https://example.org/sales/b")));
    final OntologyProperty reversed =
        total()
            .withPropertyChain(
                List.of(
                    URI.create("https://example.org/sales/b"),
                    URI.create("https://example.org/sales/a")));

    assertNotEquals(OntologyDefinitionDigest.of(chain), OntologyDefinitionDigest.of(reversed));
  }

  @Test
  void everyArrayTheSchemasMarkUniqueIsASetField() throws IOException {
    assertEquals(
        Set.of("synonyms", "textAnnotations"),
        OntologyDefinitionDigest.setFieldsOf(OntologyConcept.class));
    assertEquals(
        Set.of(
            "domain",
            "range",
            "enumValues",
            "characteristics",
            "disjointWith",
            "superProperties",
            "textAnnotations"),
        OntologyDefinitionDigest.setFieldsOf(OntologyProperty.class));
    assertEquals(Set.of(), OntologyDefinitionDigest.setFieldsOf(OntologyAxiom.class));
    for (final String schema : List.of("ontologyConcept", "ontologyProperty", "ontologyAxiom")) {
      final Set<String> unique = new TreeSet<>();
      schemaProperties(schema)
          .properties()
          .forEach(
              property -> {
                if (property.getValue().path("uniqueItems").asBoolean(false)) {
                  unique.add(property.getKey());
                }
              });
      final Class<?> type =
          switch (schema) {
            case "ontologyConcept" -> OntologyConcept.class;
            case "ontologyProperty" -> OntologyProperty.class;
            default -> OntologyAxiom.class;
          };
      assertEquals(unique, OntologyDefinitionDigest.setFieldsOf(type), schema);
    }
  }

  @Test
  void anEmptyArrayAndAnAbsentFieldGiveOneDigest() {
    final OntologyConcept withEmpty = order().withOwners(List.of());
    final OntologyConcept without = order().withOwners(null);

    assertEquals(OntologyDefinitionDigest.of(without), OntologyDefinitionDigest.of(withEmpty));
    assertEquals(ORDER_DIGEST, OntologyDefinitionDigest.of(withEmpty));
  }

  @Test
  void aServerDerivedFieldDoesNotChangeTheDigest() {
    final OntologyConcept read =
        JsonUtils.readValue(
            ORDER_JSON.substring(0, ORDER_JSON.length() - 1)
                + ",\"impersonatedBy\":\"ingestion-bot\","
                + "\"incrementalChangeDescription\":{\"fieldsAdded\":[{\"name\":\"description\"}]},"
                + "\"lifecycleStatus\":\"InReview\","
                + "\"superClasses\":[\"https://example.org/sales/Thing\"],"
                + "\"subClasses\":[\"https://example.org/sales/Rush\"],"
                + "\"owners\":[{\"id\":\"%s\",\"type\":\"team\",\"name\":\"sales\","
                    .formatted(OWNER)
                + "\"displayName\":\"Sales\",\"href\":\"https://example.org/api/v1/teams/x\"}]}",
            OntologyConcept.class);
    final OntologyConcept owned = order().withOwners(List.of(reference(OWNER, "team")));

    assertEquals(OntologyDefinitionDigest.of(owned), OntologyDefinitionDigest.of(read));
    assertNotEquals(ORDER_DIGEST, OntologyDefinitionDigest.of(read));
  }

  @Test
  void everyFieldTheSchemasMarkReadOnlyLeavesTheCanonicalForm() throws IOException {
    for (final String schema : List.of("ontologyConcept", "ontologyProperty", "ontologyAxiom")) {
      schemaProperties(schema)
          .properties()
          .forEach(
              property -> {
                if (property.getValue().path("readOnly").asBoolean(false)) {
                  assertTrue(
                      OntologyDefinitionDigest.DROPPED_FIELDS.contains(property.getKey()),
                      schema + "." + property.getKey());
                }
              });
    }
  }

  @Test
  void theDroppedFieldsAreExactlyTheServerDerivedOnes() {
    assertEquals(
        new TreeSet<>(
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
                "subClasses")),
        new TreeSet<>(OntologyDefinitionDigest.DROPPED_FIELDS));
  }

  private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

  private static EntityReference reference(final UUID id, final String type) {
    return new EntityReference().withId(id).withType(type);
  }

  private static JsonNode schemaProperties(final String schema) throws IOException {
    try (InputStream stream =
        OntologyDefinitionDigestTest.class.getResourceAsStream(
            "/json/schema/entity/data/" + schema + ".json")) {
      return JsonUtils.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
          .get("properties");
    }
  }

  private static OntologyConcept order() {
    return new OntologyConcept()
        .withId(UUID.randomUUID())
        .withName("Order")
        .withFullyQualifiedName("sales.Order")
        .withDisplayName("Order")
        .withDescription("A purchase a customer placed")
        .withOntology(new EntityReference().withId(ONTOLOGY).withType("ontology"))
        .withIri(URI.create("https://example.org/sales/Order"))
        .withConceptType(OntologyConceptType.OWL_CLASS)
        .withVersion(0.1);
  }

  private static OntologyProperty total() {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName("total")
        .withFullyQualifiedName("sales.total")
        .withOntology(new EntityReference().withId(ONTOLOGY).withType("ontology"))
        .withIri(URI.create("https://example.org/sales/total"))
        .withKind(OntologyPropertyKind.DATA)
        .withDomain(List.of(URI.create("https://example.org/sales/Order")))
        .withRange(List.of(URI.create("http://www.w3.org/2001/XMLSchema#decimal")))
        .withVersion(0.1);
  }
}

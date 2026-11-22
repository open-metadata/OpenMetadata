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
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.utils.JsonUtils;

class OntologyDefinitionDigestTest {
  private static final UUID ONTOLOGY = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final String ORDER_CANONICAL =
      "{\"abstract\":false,\"conceptMappings\":[],\"conceptType\":\"OWL_CLASS\",\"deleted\":false,\"deprecated\":false,\"description\":\"A purchase a customer placed\",\"displayName\":\"Order\",\"fullyQualifiedName\":\"sales.Order\",\"iri\":\"https://example.org/sales/Order\",\"name\":\"Order\",\"ontology\":{\"id\":\"00000000-0000-0000-0000-0000000000a1\",\"type\":\"ontology\"},\"provider\":\"user\",\"subClasses\":[],\"superClasses\":[],\"synonyms\":[]}";
  private static final String ORDER_DIGEST =
      "2bddd94468d56041502ca0270cce671e8eaf4dfdfdcd25234c158ca44e163ca5";
  private static final String TOTAL_CANONICAL =
      "{\"characteristics\":[],\"deleted\":false,\"deprecated\":false,\"disjointWith\":[],\"domain\":[\"https://example.org/sales/Order\"],\"enumValues\":[],\"fullyQualifiedName\":\"sales.total\",\"iri\":\"https://example.org/sales/total\",\"isIdentifier\":false,\"kind\":\"DATA\",\"name\":\"total\",\"ontology\":{\"id\":\"00000000-0000-0000-0000-0000000000a1\",\"type\":\"ontology\"},\"propertyChain\":[],\"provider\":\"user\",\"range\":[\"http://www.w3.org/2001/XMLSchema#decimal\"],\"superProperties\":[]}";
  private static final String TOTAL_DIGEST =
      "6db5fca8db27d39290783c57df6eb0b991c5b1b8826728e221581455bfba6470";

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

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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;

/** A class or property that a live shape names cannot be deleted; a shape save stays lenient. */
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyShapeDeleteImpactIT extends BaseOntologyApprovalIT {

  @Test
  void deletingAClassAShapeNamesIsRefusedAndListsTheShapeAsABlocker(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept person = declareClass(ontology, "Person", model("Person"));
    final OntologyConcept address = declareClass(ontology, "Address", model("Address"));
    final OntologyConcept unrelated = declareClass(ontology, "Unrelated", model("Unrelated"));
    declareProperty(ontology, "livesAt", OntologyPropertyKind.OBJECT);
    final OntologyShape shape =
        SdkClients.adminClient().ontologyShapes().create(request(ontology, "PersonShape"));

    assertEquals(List.of("PersonShape"), blockers(person.getId()));
    assertEquals(List.of("PersonShape"), blockers(address.getId()));
    assertEquals(List.of(), blockers(unrelated.getId()));
    for (final OntologyConcept named : List.of(person, address)) {
      final OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () -> SdkClients.adminClient().ontologyConcepts().delete(named.getId()));
      assertEquals(400, refused.getStatusCode());
      assertTrue(refused.getMessage().contains("'PersonShape'"), refused.getMessage());
      assertFalse(
          Boolean.TRUE.equals(
              SdkClients.adminClient().ontologyConcepts().get(named.getId()).getDeleted()));
    }
    SdkClients.adminClient().ontologyConcepts().delete(unrelated.getId());

    SdkClients.adminClient().ontologyShapes().delete(shape.getId());
    assertEquals(List.of(), blockers(person.getId()));
    SdkClients.adminClient().ontologyConcepts().delete(person.getId());
    SdkClients.adminClient().ontologyConcepts().delete(address.getId());
  }

  @Test
  void deletingAPropertyAShapeConstrainsIsRefusedUntilTheShapeIsDeleted(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Person", model("Person"));
    declareClass(ontology, "Address", model("Address"));
    final OntologyProperty livesAt =
        declareProperty(ontology, "livesAt", OntologyPropertyKind.OBJECT);
    final OntologyShape shape =
        SdkClients.adminClient().ontologyShapes().create(request(ontology, "PersonShape"));

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().ontologyProperties().delete(livesAt.getId()));

    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("'PersonShape'"), refused.getMessage());
    SdkClients.adminClient().ontologyShapes().delete(shape.getId());
    SdkClients.adminClient().ontologyProperties().delete(livesAt.getId());
  }

  @Test
  void aShapeNamingTwoMissingClassesDoesNotBlockDeclaringOneOfThem(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyShape shape =
        SdkClients.adminClient()
            .ontologyShapes()
            .create(
                request(ontology, "AheadOfItsModel")
                    .withTargetConcept(model("Ghost"))
                    .withConstraints(
                        new ArrayList<>(
                            List.of(
                                new OntologyShapeConstraint()
                                    .withId("lives-at")
                                    .withPath(model("livesAt"))
                                    .withClassIri(model("Phantom"))))));

    final OntologyConcept ghost = declareClass(ontology, "Ghost", model("Ghost"));

    assertEquals(model("Ghost"), ghost.getIri());
    assertEquals(
        shape.getId(),
        SdkClients.adminClient().ontologyShapes().get(shape.getId().toString()).getId());
  }

  @Test
  void deletingTheOntologyThatHoldsTheShapeAndItsClassesStillWorks(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Person", model("Person"));
    declareClass(ontology, "Address", model("Address"));
    declareProperty(ontology, "livesAt", OntologyPropertyKind.OBJECT);
    final OntologyShape shape =
        SdkClients.adminClient().ontologyShapes().create(request(ontology, "PersonShape"));

    SdkClients.adminClient()
        .ontologies()
        .delete(ontology.getId().toString(), Map.of("recursive", "true"));

    final OpenMetadataException gone =
        assertThrows(
            OpenMetadataException.class,
            () -> SdkClients.adminClient().ontologyShapes().get(shape.getId().toString()));
    assertEquals(404, gone.getStatusCode());
  }

  private static List<String> blockers(final UUID conceptId) {
    final JsonNode impact =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                "/v1/ontologyConcepts/" + conceptId + "/deleteImpact",
                null,
                JsonNode.class);
    final List<String> names = new ArrayList<>();
    impact.path("blockers").forEach(blocker -> names.add(blocker.path("name").asText()));
    return names;
  }

  private static OntologyProperty declareProperty(
      final Ontology ontology, final String name, final OntologyPropertyKind kind) {
    return SdkClients.adminClient()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withIri(model(name))
                .withKind(kind));
  }

  private static CreateOntologyShape request(final Ontology ontology, final String name) {
    return new CreateOntologyShape()
        .withName(name)
        .withDisplayName(name)
        .withDescription("Shape of a person")
        .withOntology(ontology.getFullyQualifiedName())
        .withTargetConcept(model("Person"))
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withConstraints(
            new ArrayList<>(
                List.of(
                    new OntologyShapeConstraint()
                        .withId("lives-at")
                        .withPath(model("livesAt"))
                        .withClassIri(model("Address")))));
  }

  private static URI model(final String name) {
    return URI.create("https://example.org/model/" + name);
  }
}

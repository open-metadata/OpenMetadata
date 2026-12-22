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

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyConcept;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyConceptType;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** A release lists, to each reader, only the members that reader may view. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyReleaseMemberReadIT extends BaseOntologyApprovalIT {
  private record Members(
      Ontology ontology,
      OntologyRelease release,
      List<OntologyConcept> classes,
      List<OntologyProperty> properties) {}

  @Test
  void aReaderDeniedMembersOwnedByOthersListsOnlyTheMembersItMayView(final TestNamespace ns) {
    final Members members = members(ns);
    ownBy(members, SharedEntities.get().USER1.getEntityReference());
    try (RdfAccessFixtures concepts = new RdfAccessFixtures("ownC" + ns.shortPrefix());
        RdfAccessFixtures properties = new RdfAccessFixtures("ownP" + ns.shortPrefix())) {
      assertReaderSeesOnlyViewable(members, reader(concepts, properties, "!noOwner()"));
    }
  }

  @Test
  void aReaderDeniedMembersItOwnsListsOnlyTheMembersItMayView(final TestNamespace ns) {
    final Members members = members(ns);
    try (RdfAccessFixtures concepts = new RdfAccessFixtures("mineC" + ns.shortPrefix());
        RdfAccessFixtures properties = new RdfAccessFixtures("mineP" + ns.shortPrefix())) {
      final OpenMetadataClient reader = reader(concepts, properties, "isOwner()");
      final String userName =
          ("mineC" + ns.shortPrefix() + "reader" + concepts.suffix()).toLowerCase(Locale.ROOT);
      ownBy(members, SdkClients.adminClient().users().getByName(userName).getEntityReference());
      assertReaderSeesOnlyViewable(members, reader);
    }
  }

  @Test
  void aReaderDeniedTheOntologyStillGetsForbidden(final TestNamespace ns) {
    final Members members = members(ns);
    try (RdfAccessFixtures fixtures = new RdfAccessFixtures("noOnt" + ns.shortPrefix())) {
      final var role = fixtures.denyRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_RELEASE);
      final OpenMetadataClient denied = client(fixtures.userToken("reader", List.of(role.getId())));
      assertEquals(
          403,
          assertThrows(
                  OpenMetadataException.class,
                  () -> page(denied, members.release(), "CONCEPT", 50, null))
              .getStatusCode());
    }
  }

  private static void assertReaderSeesOnlyViewable(
      final Members members, final OpenMetadataClient reader) {
    final List<String> hidden = List.of(hiddenClass(members), hiddenProperty(members));
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () -> reader.ontologyConcepts().get(hiddenClass(members)))
            .getStatusCode());
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () -> reader.ontologyProperties().get(hiddenProperty(members)))
            .getStatusCode());
    final List<UUID> viewableClasses = idsExcept(members.classes(), hiddenClass(members));
    final List<UUID> viewableProperties = idsExcept(members.properties(), hiddenProperty(members));
    assertEquals(viewableClasses, walk(reader, members.release(), "CONCEPT", 1, hidden));
    assertEquals(viewableProperties, walk(reader, members.release(), "PROPERTY", 1, hidden));
    assertEquals(
        viewableClasses.size(),
        page(reader, members.release(), "CONCEPT", 50, null).path("paging").path("total").asInt());
    assertEquals(
        viewableProperties.size(),
        page(reader, members.release(), "PROPERTY", 50, null).path("paging").path("total").asInt());
    assertEquals(
        members.classes().size(),
        page(SdkClients.adminClient(), members.release(), "CONCEPT", 50, null).path("data").size());
    assertEquals(
        members.properties().size(),
        page(SdkClients.adminClient(), members.release(), "PROPERTY", 50, null)
            .path("data")
            .size());
    assertEquals(
        403,
        assertThrows(
                OpenMetadataException.class,
                () ->
                    reader
                        .getHttpClient()
                        .execute(
                            HttpMethod.GET,
                            "/v1/ontologyReleases/"
                                + members.release().getId()
                                + "/members/CONCEPT/"
                                + hiddenClass(members),
                            null,
                            JsonNode.class))
            .getStatusCode());
  }

  private static List<UUID> walk(
      final OpenMetadataClient reader,
      final OntologyRelease release,
      final String kind,
      final int limit,
      final List<String> hidden) {
    final List<UUID> seen = new ArrayList<>();
    String after = null;
    do {
      final JsonNode body = page(reader, release, kind, limit, after);
      final String text = body.toString();
      hidden.forEach(secret -> assertFalse(text.contains(secret), text));
      body.path("data")
          .forEach(member -> seen.add(UUID.fromString(member.path("memberId").asText())));
      after = textOrNull(body);
    } while (after != null);
    return seen.stream().sorted().toList();
  }

  private static String textOrNull(final JsonNode body) {
    final String after = body.path("paging").path("after").asText("");
    return after.isEmpty() ? null : after;
  }

  private static JsonNode page(
      final OpenMetadataClient client,
      final OntologyRelease release,
      final String kind,
      final int limit,
      final String after) {
    final String cursor = after == null ? "" : "&after=" + after;
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologyReleases/"
                + release.getId()
                + "/members/"
                + kind
                + "?limit="
                + limit
                + cursor,
            null,
            JsonNode.class);
  }

  private static String hiddenClass(final Members members) {
    return members.classes().get(1).getId().toString();
  }

  private static String hiddenProperty(final Members members) {
    return members.properties().get(1).getId().toString();
  }

  private static <T extends org.openmetadata.schema.EntityInterface<?>> List<UUID> idsExcept(
      final List<T> all, final String hiddenId) {
    return all.stream()
        .map(T::getId)
        .filter(id -> !id.toString().equals(hiddenId))
        .sorted()
        .toList();
  }

  private static OpenMetadataClient reader(
      final RdfAccessFixtures concepts,
      final RdfAccessFixtures properties,
      final String condition) {
    final var conceptRole =
        concepts.denyRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_CONCEPT, condition);
    final var propertyRole =
        properties.denyRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_PROPERTY, condition);
    return client(concepts.userToken("reader", List.of(conceptRole.getId(), propertyRole.getId())));
  }

  private static OpenMetadataClient client(final String token) {
    return new OpenMetadataClient(
        OpenMetadataConfig.builder().serverUrl(SdkClients.baseUrl()).accessToken(token).build());
  }

  /** Three classes and two properties; the second of each is the one a test hides. */
  private static Members members(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final var admin = SdkClients.adminClient();
    final List<OntologyConcept> classes = new ArrayList<>();
    for (int index = 0; index < 3; index++) {
      classes.add(
          admin
              .ontologyConcepts()
              .create(
                  new CreateOntologyConcept()
                      .withOntology(ontology.getFullyQualifiedName())
                      .withName("Class" + index)
                      .withConceptType(OntologyConceptType.OWL_CLASS)));
    }
    final List<OntologyProperty> properties = new ArrayList<>();
    for (int index = 0; index < 2; index++) {
      properties.add(
          admin
              .ontologyProperties()
              .create(
                  new CreateOntologyProperty()
                      .withOntology(ontology.getFullyQualifiedName())
                      .withName("property" + index)
                      .withKind(OntologyPropertyKind.OBJECT)));
    }
    return new Members(ontology, capture(ontology), classes, properties);
  }

  private static void ownBy(final Members members, final EntityReference owner) {
    final var concepts = SdkClients.adminClient().ontologyConcepts();
    final String conceptId = members.classes().get(1).getId().toString();
    final OntologyConcept concept = concepts.get(conceptId);
    concept.setOwners(List.of(owner));
    concepts.update(conceptId, concept);
    final var properties = SdkClients.adminClient().ontologyProperties();
    final String propertyId = members.properties().get(1).getId().toString();
    final OntologyProperty property = properties.get(propertyId);
    property.setOwners(List.of(owner));
    properties.update(propertyId, property);
  }
}

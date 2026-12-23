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
import static org.openmetadata.it.tests.OntologyDraftFixtures.CHANGE_SETS;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Declining answers with the IRIs of a draft's operations and stores a record for each, so it asks
 * the right that reading the draft asks, and asks it before the change set is matched to the
 * ontology in the path.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyDeclinedDefinitionReadIT extends BaseOntologyApprovalIT {
  private static final int FORBIDDEN = 403;
  private static final String HIDDEN_IRI_PREFIX = "urn:declined:Hidden";

  private record Scene(
      Ontology ontology,
      OntologyChangeSet draft,
      String operationId,
      String iri,
      OpenMetadataClient editor) {
    String draftPath() {
      return CHANGE_SETS + "/" + draft.getId();
    }

    String declinePath(final Ontology target) {
      return "/v1/ontologies/" + target.getId() + "/declinedDefinitions";
    }

    Map<String, Object> request() {
      return Map.of(
          "changeSetId", draft.getId().toString(),
          "operationIds", List.of(operationId),
          "reason", "out of scope");
    }
  }

  @Test
  void anEditorWhoMayNotReadTheDraftIsRefusedAsTheReadIsAndStoresNoRecord(final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("decRead" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final OpenMetadataException read =
          assertThrows(
              OpenMetadataException.class,
              () -> send(scene.editor(), HttpMethod.GET, scene.draftPath(), null));
      assertEquals(FORBIDDEN, read.getStatusCode());

      final OpenMetadataException declined =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  send(
                      scene.editor(),
                      HttpMethod.POST,
                      scene.declinePath(scene.ontology()),
                      scene.request()));

      assertEquals(FORBIDDEN, declined.getStatusCode());
      assertEquals(read.getMessage(), declined.getMessage());
      assertFalse(declined.getMessage().contains(scene.iri()), declined.getMessage());
      assertEquals(0, records(scene.ontology()).size());
    }
  }

  @Test
  void aCallerWhoMayNotReadTheDraftIsRefusedBeforeBeingToldItBelongsToAnotherOntology(
      final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("decOther" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);
      final Ontology other = createOntology(ns, "elsewhere");
      final OpenMetadataException read =
          assertThrows(
              OpenMetadataException.class,
              () -> send(scene.editor(), HttpMethod.GET, scene.draftPath(), null));

      final OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  send(scene.editor(), HttpMethod.POST, scene.declinePath(other), scene.request()));
      final OpenMetadataException mismatch =
          assertThrows(
              OpenMetadataException.class,
              () -> send(admin(), HttpMethod.POST, scene.declinePath(other), scene.request()));

      assertEquals(FORBIDDEN, refused.getStatusCode());
      assertEquals(read.getMessage(), refused.getMessage());
      assertEquals(400, mismatch.getStatusCode());
      assertTrue(mismatch.getMessage().contains("does not belong"), mismatch.getMessage());
      assertEquals(0, records(other).size());
      assertEquals(0, records(scene.ontology()).size());
    }
  }

  @Test
  void anAdminWhoMayReadTheDraftStillDeclinesItsOperation(final TestNamespace ns) {
    try (var fixtures = new RdfAccessFixtures("decAdmin" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures);

      final String declined =
          send(admin(), HttpMethod.POST, scene.declinePath(scene.ontology()), scene.request());

      assertTrue(declined.contains(scene.iri()), declined);
      assertEquals(1, records(scene.ontology()).size());
    }
  }

  private static JsonNode records(final Ontology ontology) {
    return JsonUtils.readTree(
            send(
                admin(),
                HttpMethod.GET,
                "/v1/ontologies/" + ontology.getId() + "/declinedDefinitions",
                null))
        .path("records");
  }

  /** The editor may edit change sets and holds no right on the ontology, so it may not read. */
  private static Scene scene(final TestNamespace ns, final RdfAccessFixtures fixtures) {
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Order", ORDER);
    final var edit = fixtures.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CHANGE_SET);
    final OpenMetadataClient editor =
        OntologyBindingFixtures.client(fixtures.userToken("editor", List.of(edit.getId())));
    final URI iri = URI.create(HIDDEN_IRI_PREFIX + ns.shortPrefix());
    final OntologyChangeSet draft =
        OntologyDraftFixtures.draft(
            admin(),
            ns,
            ontology,
            OntologyDraftFixtures.creates(
                OntologyDraftFixtures.proposedClass(ontology, "Hidden", iri)));
    final JsonNode stored =
        JsonUtils.readTree(
            send(
                admin(),
                HttpMethod.GET,
                CHANGE_SETS + "/" + draft.getId() + "?fields=operations",
                null));
    return new Scene(
        ontology,
        draft,
        stored.path("operations").get(0).path("id").asText(),
        iri.toString(),
        editor);
  }

  private static String send(
      final OpenMetadataClient caller,
      final HttpMethod method,
      final String path,
      final Object body) {
    return caller.getHttpClient().executeForString(method, path, body);
  }
}

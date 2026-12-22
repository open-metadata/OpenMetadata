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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.data.ImportOntologyShapes;
import org.openmetadata.schema.api.data.OntologyValidationError;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.OntologyProfileViolationCode;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/** A shape through capture, review, activation, export and release validation. */
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyShapeReleaseIT extends BaseOntologyApprovalIT {
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @Test
  void aShapeSurvivesCaptureReviewAndActivationWithTheSameConstraintIds(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    declareModel(ontology);
    final OntologyShape draft = client.ontologyShapes().create(shape(ontology, "PersonShape"));

    final OntologyRelease release = activate(ns, ontology);

    final JsonNode sealed = sealedShapes(release);
    assertEquals(1, sealed.size());
    final JsonNode member = sealed.get(0);
    assertEquals(draft.getId().toString(), member.path("memberId").asText());
    assertEquals(draft.getId().toString(), member.path("payload").path("id").asText());
    assertEquals(
        List.of("has-name", "address-class"), ids(member.path("payload").path("constraints")));
    assertEquals(
        model("Person"), URI.create(member.path("payload").path("targetConcept").asText()));
    assertEquals("Info", member.path("payload").path("severity").asText());
    assertTrue(client.ontologyReleases().structure(release.getId()).getValid());
    assertEquals(
        EntityStatus.APPROVED, client.ontologyReleases().get(release.getId()).getEntityStatus());
  }

  @Test
  void editingTheWorkingShapeAfterActivationDoesNotChangeTheSealedOne(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    declareModel(ontology);
    final CreateOntologyShape request = shape(ontology, "PersonShape");
    client.ontologyShapes().create(request);
    final OntologyRelease release = activate(ns, ontology);

    request.getConstraints().getFirst().setId("renamed");
    client.ontologyShapes().upsert(request);

    assertEquals(
        List.of("has-name", "address-class"),
        ids(sealedShapes(release).get(0).path("payload").path("constraints")));
  }

  @Test
  void aShapeNamingADefinitionTheOntologyLacksBlocksCaptureUntilItIsDeclared(
      final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    declareClass(ontology, "Person", model("Person"));
    client
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName("name")
                .withOntology(ontology.getFullyQualifiedName())
                .withIri(model("name"))
                .withKind(OntologyPropertyKind.DATA));
    final CreateOntologyShape request = shape(ontology, "PersonShape");
    final OntologyShape stored = client.ontologyShapes().create(request);

    final OntologyValidationError error = refusedCapture(ontology);

    assertEquals(
        List.of(
            OntologyProfileViolationCode.UNDECLARED_PROPERTY + " /constraints/1/path",
            OntologyProfileViolationCode.UNDECLARED_CLASS + " /constraints/1/classIri"),
        error.getViolations().stream()
            .map(issue -> issue.getViolation().getCode() + " " + issue.getViolation().getPath())
            .toList());
    assertEquals(stored.getId(), error.getViolations().getFirst().getMemberId());

    declareClass(ontology, "Address", model("Address"));
    client
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName("livesAt")
                .withOntology(ontology.getFullyQualifiedName())
                .withIri(model("livesAt"))
                .withKind(OntologyPropertyKind.OBJECT));
    assertNotNull(capture(ontology).getId());
  }

  @Test
  void aShapeTargetingAClassTheOntologyLacksBlocksCapture(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    declareModel(ontology);
    final CreateOntologyShape request =
        shape(ontology, "GhostShape").withTargetConcept(model("Ghost"));
    client.ontologyShapes().create(request);

    final OntologyValidationError error = refusedCapture(ontology);

    assertEquals(
        List.of(OntologyProfileViolationCode.UNDECLARED_CLASS + " /targetConcept"),
        error.getViolations().stream()
            .map(issue -> issue.getViolation().getCode() + " " + issue.getViolation().getPath())
            .toList());
  }

  @Test
  void aSealedReleaseExportsItsShapesAsShaclThatImportsBackWithEveryId(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns, "shapeExportSource");
    final Ontology fresh = createOntology(ns, "shapeExportFresh");
    declareModel(ontology);
    client.ontologyShapes().create(shape(ontology, "PersonShape"));
    final OntologyRelease release = activate(ns, ontology);

    final String shacl =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/ontologyReleases/" + release.getId() + "/export?format=shacl",
                null,
                RequestOptions.builder().header("Accept", "*/*").build());
    final var imported =
        client
            .ontologyShapes()
            .importShapes(
                new ImportOntologyShapes()
                    .withOntology(fresh.getFullyQualifiedName())
                    .withContent(shacl));

    assertEquals(List.of(), imported.getUnsupported());
    assertEquals(
        List.of("has-name", "address-class"), imported.getShapes().getFirst().getConstraintIds());
    final String turtle =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/ontologyReleases/" + release.getId() + "/export?format=turtle",
                null,
                RequestOptions.builder().header("Accept", "*/*").build());
    assertTrue(!turtle.contains("NodeShape"), "the OWL graph does not carry shapes");
  }

  @Test
  void aConsumerReadsTheSealedShapesAndNoWorkingDraftOnes(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    declareModel(ontology);
    client.ontologyShapes().create(shape(ontology, "PersonShape"));
    final OntologyRelease release = activate(ns, ontology);
    final String name = ns.shortPrefix("shapeReleaseConsumer");
    final User consumer =
        ns.trackRoot(
            Entity.USER,
            client
                .users()
                .create(
                    new CreateUser()
                        .withName(name)
                        .withEmail(name + "@test.om.org")
                        .withDescription("v7 user")
                        .withRoles(List.of(client.roles().getByName("DataConsumer").getId()))));

    assertEquals(
        200, status(consumer, "/v1/ontologyReleases/" + release.getId() + "/members/shape"));
    assertEquals(
        200, status(consumer, "/v1/ontologyReleases/" + release.getId() + "/export?format=shacl"));
    assertEquals(403, status(consumer, "/v1/ontologyShapes?ontologyId=" + ontology.getId()));
    assertEquals(
        403, status(consumer, "/v1/ontologies/" + ontology.getId() + "/export?format=shacl"));
  }

  private static JsonNode sealedShapes(final OntologyRelease release) {
    final String body =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/ontologyReleases/" + release.getId() + "/members/shape",
                null,
                RequestOptions.builder().header("Accept", "application/json").build());
    return JsonUtils.readTree(body).path("data");
  }

  private static List<String> ids(final JsonNode constraints) {
    final List<String> ids = new ArrayList<>();
    constraints.forEach(constraint -> ids.add(constraint.path("id").asText()));
    return ids;
  }

  private static void declareModel(final Ontology ontology) {
    declareClass(ontology, "Person", model("Person"));
    declareClass(ontology, "Address", model("Address"));
    SdkClients.adminClient()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName("name")
                .withOntology(ontology.getFullyQualifiedName())
                .withIri(model("name"))
                .withKind(OntologyPropertyKind.DATA));
    SdkClients.adminClient()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName("livesAt")
                .withOntology(ontology.getFullyQualifiedName())
                .withIri(model("livesAt"))
                .withKind(OntologyPropertyKind.OBJECT));
  }

  private static CreateOntologyShape shape(final Ontology ontology, final String name) {
    return new CreateOntologyShape()
        .withName(name)
        .withDisplayName(name)
        .withDescription("Shape of a person")
        .withOntology(ontology.getFullyQualifiedName())
        .withTargetConcept(model("Person"))
        .withSeverity(OntologyShapeSeverity.INFO)
        .withConstraints(
            new ArrayList<>(
                List.of(
                    new OntologyShapeConstraint()
                        .withId("has-name")
                        .withPath(model("name"))
                        .withMinCount(1),
                    new OntologyShapeConstraint()
                        .withId("address-class")
                        .withPath(model("livesAt"))
                        .withClassIri(model("Address")))));
  }

  private static URI model(final String name) {
    return URI.create("https://example.org/model/" + name);
  }

  private static OntologyValidationError refusedCapture(final Ontology ontology) {
    final long revision =
        SdkClients.adminClient().ontologies().state(ontology.getId()).getWorkingRevision();
    try {
      final HttpResponse<String> response =
          HTTP.send(
              HttpRequest.newBuilder()
                  .uri(
                      URI.create(
                          SdkClients.getServerUrl()
                              + "/v1/ontologies/"
                              + ontology.getId()
                              + "/releases"))
                  .header("Authorization", "Bearer " + SdkClients.getAdminToken())
                  .header("Content-Type", "application/json")
                  .POST(
                      HttpRequest.BodyPublishers.ofString(
                          "{\"expectedWorkingRevision\":" + revision + "}"))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertEquals(400, response.statusCode(), response.body());
      return JsonUtils.readValue(response.body(), OntologyValidationError.class);
    } catch (java.io.IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static int status(final User user, final String path) {
    final String token =
        JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 600);
    try {
      return HTTP.send(
              HttpRequest.newBuilder()
                  .uri(URI.create(SdkClients.getServerUrl() + path))
                  .header("Authorization", "Bearer " + token)
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString())
          .statusCode();
    } catch (java.io.IOException | InterruptedException e) {
      throw new IllegalStateException(path, e);
    }
  }
}

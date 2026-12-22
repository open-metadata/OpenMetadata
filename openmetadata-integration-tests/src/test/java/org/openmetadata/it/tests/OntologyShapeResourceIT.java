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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.data.ImportOntologyShapes;
import org.openmetadata.schema.api.data.OntologyShapeImportAction;
import org.openmetadata.schema.api.data.OntologyShapeImportResult;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyRepository;
import org.openmetadata.service.jdbi3.OntologyShapeRepository;
import org.openmetadata.service.resources.ontology.OntologyShapeMapper;

/** Persistence, SHACL exchange and authorization of ontology shapes in a working draft. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyShapeResourceIT extends BaseOntologyApprovalIT {
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final String MODEL = "https://example.org/model/";
  private static final URI PERSON = URI.create(MODEL + "Person");
  private static final URI NAME = URI.create(MODEL + "name");
  private static final URI AGE = URI.create(MODEL + "age");
  private static final URI XSD_INTEGER = URI.create("http://www.w3.org/2001/XMLSchema#integer");

  @Test
  void aShapeIsCreatedReadUpdatedAndDeletedWithItsConstraintsIntact(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    final CreateOntologyShape request = shapeRequest(ontology, "PersonShape");

    final OntologyShape created = client.ontologyShapes().create(request);
    final OntologyShape stored = client.ontologyShapes().get(created.getId().toString());

    assertEquals(PERSON, stored.getTargetConcept());
    assertEquals(OntologyShapeSeverity.VIOLATION, stored.getSeverity());
    assertEquals(
        List.of("name-count", "age-range", "name-values"),
        stored.getConstraints().stream().map(OntologyShapeConstraint::getId).toList());
    assertEquals(
        JsonUtils.pojoToJson(request.getConstraints()),
        JsonUtils.pojoToJson(stored.getConstraints()));
    assertEquals(ontology.getFullyQualifiedName() + ".PersonShape", stored.getFullyQualifiedName());

    request.setSeverity(OntologyShapeSeverity.WARNING);
    request.getConstraints().getFirst().setMaxCount(2);
    final OntologyShape updated = client.ontologyShapes().upsert(request);

    assertEquals(created.getId(), updated.getId());
    assertEquals(OntologyShapeSeverity.WARNING, updated.getSeverity());
    assertEquals("name-count", updated.getConstraints().getFirst().getId());
    assertEquals(Integer.valueOf(2), updated.getConstraints().getFirst().getMaxCount());

    client.ontologyShapes().delete(created.getId().toString());
    assertTrue(client.ontologyShapes().get(created.getId().toString(), null, "all").getDeleted());
  }

  @Test
  void aShapeThatCanNeverBeSatisfiedIsRefusedWhenItIsSaved(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);

    final var cardinality = shapeRequest(ontology, "Cardinality");
    cardinality.getConstraints().getFirst().withMinCount(3).withMaxCount(2);
    final var emptyList = shapeRequest(ontology, "EmptyList");
    emptyList.getConstraints().get(2).setIn(List.of());
    final var repeatedId = shapeRequest(ontology, "RepeatedId");
    repeatedId.getConstraints().get(1).setId("name-count");
    final var relative = shapeRequest(ontology, "Relative");
    relative.getConstraints().getFirst().setPath(URI.create("name"));

    assertRefused(client, cardinality, "minCount 3 is above maxCount 2");
    assertRefused(client, emptyList, "An in list names at least one value");
    assertRefused(client, repeatedId, "A constraint id is unique within its shape: name-count");
    assertRefused(client, relative, "An IRI must be absolute: name");
    assertEquals(
        0,
        client
            .ontologyShapes()
            .list(new ListParams().addFilter("ontologyId", ontology.getId().toString()))
            .getData()
            .size());
  }

  @Test
  void exportedShaclImportsIntoAFreshOntologyWithEveryShapeAndConstraintId(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology source = createOntology(ns, "shapeSource");
    final Ontology target = createOntology(ns, "shapeTarget");
    final var first = client.ontologyShapes().create(shapeRequest(source, "PersonShape"));
    final var second =
        client
            .ontologyShapes()
            .create(
                new CreateOntologyShape()
                    .withName("EmptyShape")
                    .withDisplayName("EmptyShape")
                    .withDescription("No constraints yet")
                    .withOntology(source.getFullyQualifiedName())
                    .withTargetConcept(URI.create(MODEL + "Other"))
                    .withSeverity(OntologyShapeSeverity.INFO));

    final String shacl = exportDraft(source);
    final OntologyShapeImportResult imported =
        client
            .ontologyShapes()
            .importShapes(
                new ImportOntologyShapes()
                    .withOntology(target.getFullyQualifiedName())
                    .withContent(shacl));

    assertEquals(List.of(), imported.getUnsupported());
    assertEquals(
        List.of("EmptyShape", "PersonShape"),
        imported.getShapes().stream().map(shape -> shape.getName()).toList());
    assertTrue(
        imported.getShapes().stream()
            .allMatch(s -> s.getAction() == OntologyShapeImportAction.CREATED));
    final OntologyShape copy =
        client.ontologyShapes().getByName(target.getFullyQualifiedName() + ".PersonShape");
    assertEquals(
        JsonUtils.pojoToJson(first.getConstraints()), JsonUtils.pojoToJson(copy.getConstraints()));
    assertEquals(first.getTargetConcept(), copy.getTargetConcept());
    assertEquals(first.getSeverity(), copy.getSeverity());
    final OntologyShape copyOfSecond =
        client.ontologyShapes().getByName(target.getFullyQualifiedName() + ".EmptyShape");
    assertEquals(second.getTargetConcept(), copyOfSecond.getTargetConcept());
    assertEquals(OntologyShapeSeverity.INFO, copyOfSecond.getSeverity());

    final OntologyShapeImportResult again =
        client
            .ontologyShapes()
            .importShapes(
                new ImportOntologyShapes()
                    .withOntology(target.getFullyQualifiedName())
                    .withContent(shacl));
    assertTrue(
        again.getShapes().stream()
            .allMatch(s -> s.getAction() == OntologyShapeImportAction.UPDATED),
        "importing the same file again updates by name");
  }

  @Test
  void aFileWithUnsupportedConstructsImportsItsSupportedPartsAndNamesTheRest(
      final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    final String file =
        """
        @prefix sh: <http://www.w3.org/ns/shacl#> .
        @prefix ex: <https://example.org/model/> .

        ex:PersonShape a sh:NodeShape ;
          sh:targetClass ex:Person ;
          sh:closed true ;
          sh:property [ sh:path ex:name ; sh:minCount 1 ; sh:maxCount 1 ; sh:minLength 2 ] ;
          sh:property [ sh:path [ sh:inversePath ex:knows ] ; sh:minCount 1 ] ;
          sh:or ( [ sh:class ex:A ] [ sh:class ex:B ] ) .
        """;

    final OntologyShapeImportResult result =
        client
            .ontologyShapes()
            .importShapes(
                new ImportOntologyShapes()
                    .withOntology(ontology.getFullyQualifiedName())
                    .withContent(file));

    assertEquals(
        List.of("sh:closed", "sh:minLength", "sh:or", "sh:path"),
        result.getUnsupported().stream()
            .map(item -> item.getConstruct())
            .distinct()
            .sorted()
            .toList());
    final OntologyShape stored =
        client.ontologyShapes().getByName(ontology.getFullyQualifiedName() + ".PersonShape");
    assertEquals(1, stored.getConstraints().size());
    assertEquals(NAME, stored.getConstraints().getFirst().getPath());
    assertEquals(Integer.valueOf(1), stored.getConstraints().getFirst().getMinCount());
    assertEquals(Integer.valueOf(1), stored.getConstraints().getFirst().getMaxCount());
    assertEquals(List.of("c1"), result.getShapes().getFirst().getConstraintIds());
  }

  @Test
  void aDryRunImportWritesNothingAndAnUnsatisfiableFileWritesNothing(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    final String valid =
        """
        @prefix sh: <http://www.w3.org/ns/shacl#> .
        @prefix ex: <https://example.org/model/> .
        ex:A a sh:NodeShape ; sh:targetClass ex:Person ; sh:property [ sh:path ex:name ; sh:minCount 1 ] .
        """;
    final String refused =
        """
        @prefix sh: <http://www.w3.org/ns/shacl#> .
        @prefix ex: <https://example.org/model/> .
        ex:A a sh:NodeShape ; sh:targetClass ex:Person ; sh:property [ sh:path ex:name ; sh:minCount 1 ] .
        ex:B a sh:NodeShape ; sh:targetClass ex:Person ; sh:property [ sh:path ex:name ; sh:minCount 3 ; sh:maxCount 2 ] .
        """;

    final var dry =
        client
            .ontologyShapes()
            .importShapes(
                new ImportOntologyShapes()
                    .withOntology(ontology.getFullyQualifiedName())
                    .withContent(valid)
                    .withDryRun(true));
    final OpenMetadataException failure =
        assertThrows(
            OpenMetadataException.class,
            () ->
                client
                    .ontologyShapes()
                    .importShapes(
                        new ImportOntologyShapes()
                            .withOntology(ontology.getFullyQualifiedName())
                            .withContent(refused)));

    assertTrue(dry.getDryRun());
    assertEquals(
        List.of("A:CREATED"),
        dry.getShapes().stream().map(s -> s.getName() + ":" + s.getAction()).toList());
    assertEquals(400, failure.getStatusCode());
    assertTrue(failure.getMessage().contains("minCount 3 is above maxCount 2"));
    assertEquals(
        0,
        client
            .ontologyShapes()
            .list(new ListParams().addFilter("ontologyId", ontology.getId().toString()))
            .getData()
            .size());
  }

  @Test
  void aFileWithAShapeNameTheNameRulesRefuseWritesNothing(final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Ontology ontology = createOntology(ns);
    final String fine =
        "ex:Fine a sh:NodeShape ; sh:targetClass ex:Person ; sh:property [ sh:path ex:name ; sh:minCount 1 ] .\n";
    final String prefixes =
        "@prefix sh: <http://www.w3.org/ns/shacl#> .\n@prefix ex: <https://example.org/model/> .\n";
    final String tooLong =
        prefixes
            + fine
            + "ex:Long a sh:NodeShape ; sh:name \""
            + "n".repeat(300)
            + "\" ; sh:targetClass ex:Person ; sh:property [ sh:path ex:name ; sh:minCount 1 ] .\n";
    final String invalid =
        prefixes
            + fine
            + "ex:Bad a sh:NodeShape ; sh:name \"bad\\\"quote>\" ; sh:targetClass ex:Person ; sh:property [ sh:path ex:name ; sh:minCount 1 ] .\n";

    for (final String file : List.of(tooLong, invalid)) {
      final OpenMetadataException refused =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  client
                      .ontologyShapes()
                      .importShapes(
                          new ImportOntologyShapes()
                              .withOntology(ontology.getFullyQualifiedName())
                              .withContent(file)));
      assertEquals(400, refused.getStatusCode(), refused.getMessage());
      assertTrue(refused.getMessage().contains("cannot be imported"), refused.getMessage());
    }
    assertEquals(0, shapeCount(ontology));
  }

  @Test
  void aFileOverTheShapeCapWritesNothing(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final StringBuilder file =
        new StringBuilder(
            "@prefix sh: <http://www.w3.org/ns/shacl#> .\n@prefix ex: <https://example.org/model/> .\n");
    for (int shape = 0; shape <= 1000; shape++) {
      file.append("ex:S").append(shape).append(" a sh:NodeShape ; sh:targetClass ex:Person .\n");
    }

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .ontologyShapes()
                    .importShapes(
                        new ImportOntologyShapes()
                            .withOntology(ontology.getFullyQualifiedName())
                            .withContent(file.toString())));

    assertEquals(400, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("at most 1000 shapes"), refused.getMessage());
    assertEquals(0, shapeCount(ontology));
  }

  @Test
  void writesMadeUnderTheDraftLockAreKeptOrDroppedTogether(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyRepository ontologies =
        (OntologyRepository) Entity.getEntityRepository(Entity.ONTOLOGY);
    final OntologyShapeRepository shapes =
        (OntologyShapeRepository) Entity.getEntityRepository(Entity.ONTOLOGY_SHAPE);
    final OntologyShape first =
        new OntologyShapeMapper().createToEntity(shapeRequest(ontology, "First"), "admin");
    final OntologyShape second =
        new OntologyShapeMapper().createToEntity(shapeRequest(ontology, "Second"), "admin");

    shapes.prepareInternal(first, false);
    shapes.prepareInternal(second, false);

    assertThrows(
        IllegalStateException.class,
        () ->
            ontologies.writeWorkingDraft(
                ontology.getId(),
                () -> {
                  shapes.createOrUpdate(null, first, "admin");
                  shapes.createOrUpdate(null, second, "admin");
                  throw new IllegalStateException("the import fails after both writes");
                }));
    assertEquals(0, shapeCount(ontology));

    ontologies.writeWorkingDraft(
        ontology.getId(),
        () -> {
          shapes.createOrUpdate(null, first, "admin");
          return shapes.createOrUpdate(null, second, "admin");
        });
    assertEquals(2, shapeCount(ontology));
  }

  private static int shapeCount(final Ontology ontology) {
    return SdkClients.adminClient()
        .ontologyShapes()
        .list(new ListParams().addFilter("ontologyId", ontology.getId().toString()))
        .getData()
        .size();
  }

  @Test
  void textThatIsNotTurtleIsRefused(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);

    final OpenMetadataException failure =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .ontologyShapes()
                    .importShapes(
                        new ImportOntologyShapes()
                            .withOntology(ontology.getFullyQualifiedName())
                            .withContent("this is { not turtle")));

    assertEquals(400, failure.getStatusCode());
  }

  @Test
  void aConsumerCannotWriteOrReadTheWorkingDraftShapesAndAnAuthorCan(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyShape shape =
        SdkClients.adminClient().ontologyShapes().create(shapeRequest(ontology, "PersonShape"));
    final User consumer = createUser(ns, "shapeConsumer", "DataConsumer");
    final User author = createUser(ns, "shapeAuthor", "OntologyAuthor");
    final String id = ontology.getId().toString();
    final String body = JsonUtils.pojoToJson(shapeRequest(ontology, "ByCaller"));
    final String importBody =
        JsonUtils.pojoToJson(
            new ImportOntologyShapes()
                .withOntology(ontology.getFullyQualifiedName())
                .withContent(
                    "@prefix sh: <http://www.w3.org/ns/shacl#> . "
                        + "<urn:s> a sh:NodeShape ; sh:targetClass <urn:C> ; "
                        + "sh:property [ sh:path <urn:p> ; sh:minCount 1 ] ."));

    assertEquals(403, status(consumer, "GET", "/v1/ontologyShapes?ontologyId=" + id, null));
    assertEquals(403, status(consumer, "GET", "/v1/ontologyShapes", null));
    assertEquals(
        403, status(consumer, "GET", "/v1/ontologies/" + id + "/export?format=shacl", null));
    assertEquals(403, status(consumer, "POST", "/v1/ontologyShapes", body));
    assertEquals(403, status(consumer, "PUT", "/v1/ontologyShapes", body));
    assertEquals(403, status(consumer, "POST", "/v1/ontologyShapes/import", importBody));
    assertEquals(
        403,
        status(
            consumer,
            "PATCH",
            "/v1/ontologyShapes/" + shape.getId(),
            "[{\"op\":\"replace\",\"path\":\"/description\",\"value\":\"changed\"}]"));
    assertEquals(403, status(consumer, "DELETE", "/v1/ontologyShapes/" + shape.getId(), null));

    assertEquals(200, status(author, "GET", "/v1/ontologyShapes?ontologyId=" + id, null));
    assertEquals(200, status(author, "GET", "/v1/ontologies/" + id + "/export?format=shacl", null));
    assertEquals(201, status(author, "POST", "/v1/ontologyShapes", body));
    assertEquals(200, status(author, "POST", "/v1/ontologyShapes/import", importBody));
    assertEquals(
        200,
        status(SdkClients.getAdminToken(), "GET", "/v1/ontologyShapes?ontologyId=" + id, null));

    SdkClients.adminClient().ontologyShapes().delete(shape.getId().toString());
    final String restore = "{\"id\":\"" + shape.getId() + "\"}";
    assertEquals(403, status(consumer, "PUT", "/v1/ontologyShapes/restore", restore));
    assertEquals(200, status(author, "PUT", "/v1/ontologyShapes/restore", restore));
    assertEquals(403, status(consumer, "PUT", "/v1/ontologyShapes/restore", restore));
    SdkClients.adminClient().ontologyShapes().delete(shape.getId().toString());
    assertEquals(
        200, status(SdkClients.getAdminToken(), "PUT", "/v1/ontologyShapes/restore", restore));
  }

  private static void assertRefused(
      final OpenMetadataClient client, final CreateOntologyShape request, final String message) {
    final OpenMetadataException failure =
        assertThrows(OpenMetadataException.class, () -> client.ontologyShapes().create(request));
    assertEquals(400, failure.getStatusCode(), failure.getMessage());
    assertTrue(failure.getMessage().contains(message), failure.getMessage());
    assertFalse(failure.getMessage().isBlank());
  }

  private static CreateOntologyShape shapeRequest(final Ontology ontology, final String name) {
    return new CreateOntologyShape()
        .withName(name)
        .withDisplayName(name)
        .withDescription("A person has one name and a sensible age")
        .withOntology(ontology.getFullyQualifiedName())
        .withTargetConcept(PERSON)
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withConstraints(
            new java.util.ArrayList<>(
                List.of(
                    new OntologyShapeConstraint()
                        .withId("name-count")
                        .withPath(NAME)
                        .withMinCount(1)
                        .withMaxCount(1),
                    new OntologyShapeConstraint()
                        .withId("age-range")
                        .withPath(AGE)
                        .withDatatypeIri(XSD_INTEGER)
                        .withMinInclusive(
                            new OntologyLiteral().withValue("0").withDatatypeIri(XSD_INTEGER))
                        .withMaxInclusive(
                            new OntologyLiteral().withValue("150").withDatatypeIri(XSD_INTEGER)),
                    new OntologyShapeConstraint()
                        .withId("name-values")
                        .withPath(NAME)
                        .withPattern("^[A-Z]")
                        .withIn(
                            List.of(
                                new OntologyShapeValue()
                                    .withLiteral(new OntologyLiteral().withValue("Alice")),
                                new OntologyShapeValue()
                                    .withLiteral(new OntologyLiteral().withValue("Bob")))))));
  }

  private static String exportDraft(final Ontology ontology) {
    return SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/ontologies/" + ontology.getId() + "/export?format=shacl",
            null,
            RequestOptions.builder().header("Accept", "*/*").build());
  }

  private static User createUser(final TestNamespace ns, final String base, final String role) {
    final String name = ns.shortPrefix(base);
    return ns.trackRoot(
        Entity.USER,
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.om.org")
                    .withDescription("v7 user")
                    .withRoles(List.of(SdkClients.adminClient().roles().getByName(role).getId()))));
  }

  private static int status(
      final User user, final String method, final String path, final String body) {
    return status(
        JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 600),
        method,
        path,
        body);
  }

  private static int status(
      final String token, final String method, final String path, final String body) {
    final String contentType =
        "PATCH".equals(method) ? "application/json-patch+json" : "application/json";
    try {
      return HTTP.send(
              HttpRequest.newBuilder()
                  .uri(URI.create(SdkClients.getServerUrl() + path))
                  .header("Authorization", "Bearer " + token)
                  .header("Content-Type", contentType)
                  .timeout(Duration.ofSeconds(60))
                  .method(
                      method,
                      body == null
                          ? HttpRequest.BodyPublishers.noBody()
                          : HttpRequest.BodyPublishers.ofString(body))
                  .build(),
              HttpResponse.BodyHandlers.ofString())
          .statusCode();
    } catch (java.io.IOException | InterruptedException e) {
      throw new IllegalStateException(method + " " + path, e);
    }
  }
}

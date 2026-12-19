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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.OntologyImportResult;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.rdf.OntologySparqlQueryService;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;

/** Cross-cutting integration coverage for database-primary ontology governance APIs. */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class OntologyGovernanceIT {
  private static final String FORMAT_JSON_LD = "jsonld";
  private static final String FORMAT_TURTLE = "turtle";
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  @AfterEach
  void cleanup(TestNamespace ns) {
    NamespaceCleanup.deleteRoots(ns.drainTrackedRoots());
  }

  @Test
  void importsSafeInlineJsonLdAndRejectsRemoteContexts(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String inlineJsonLd =
        """
        {
          "@context": {
            "Concept": "http://www.w3.org/2004/02/skos/core#Concept",
            "prefLabel": "http://www.w3.org/2004/02/skos/core#prefLabel"
          },
          "@id": "https://example.org/safe#JsonLdConcept",
          "@type": "Concept",
          "prefLabel": "JSON-LD Concept"
        }
        """;

    OntologyImportResult imported = importJsonLd(glossary, inlineJsonLd, false);

    assertEquals(1, imported.getTermsCreated());
    GlossaryTerm term =
        SdkClients.adminClient()
            .glossaryTerms()
            .getByName(glossary.getFullyQualifiedName() + ".JsonLdConcept");
    assertEquals(URI.create("https://example.org/safe#JsonLdConcept"), term.getIri());

    String remoteContext =
        """
        {"@context":"https://untrusted.invalid/context.jsonld",
         "@id":"https://example.org/unsafe#RemoteContext"}
        """;
    HttpResponse<String> rejected = sendImport(glossary, remoteContext, "jsonld", true);
    assertEquals(400, rejected.statusCode(), rejected.body());
    assertTrue(rejected.body().contains("context"), rejected.body());
  }

  @Test
  void preservesMultiDomainDatatypePropertyInTheImportedRdf(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String ontology =
        """
        @prefix ex: <https://example.org/multi-domain#> .
        @prefix owl: <http://www.w3.org/2002/07/owl#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

        ex:Customer a owl:Class .
        ex:Supplier a owl:Class .
        ex:rating a owl:DatatypeProperty ;
          rdfs:domain ex:Customer, ex:Supplier ;
          rdfs:range xsd:decimal .
        """;

    OntologyImportResult result = importTurtle(glossary, ontology);
    assertEquals(1, result.getCustomPropertiesCreated());
    Model expected = RDFParser.fromString(ontology, Lang.TURTLE).toModel();
    Model exported =
        RDFParser.fromString(exportOntology(glossary, FORMAT_TURTLE), Lang.TURTLE).toModel();
    try {
      assertTrue(
          exported.containsAll(expected),
          "Imported classes, domains and range must survive export");
    } finally {
      expected.close();
      exported.close();
    }
  }

  @Test
  void preservesAnonymousOwlRestrictionThroughDatabaseExport(TestNamespace ns) throws Exception {
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    String ontology =
        """
        @prefix ex: <https://example.org/restrictions#> .
        @prefix owl: <http://www.w3.org/2002/07/owl#> .
        @prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .
        @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

        ex:Part a owl:Class .
        ex:Product a owl:Class ;
          rdfs:subClassOf [
            a owl:Restriction ;
            owl:onProperty ex:hasPart ;
            owl:minQualifiedCardinality "1"^^xsd:nonNegativeInteger ;
            owl:onClass ex:Part
          ] .
        ex:hasPart a owl:ObjectProperty .
        """;
    importTurtle(glossary, ontology);

    String nTriples = exportOntology(glossary, "ntriples");

    assertTrue(nTriples.contains("http://www.w3.org/2002/07/owl#Restriction"), nTriples);
    assertTrue(
        nTriples.contains("http://www.w3.org/2002/07/owl#minQualifiedCardinality"), nTriples);
    assertTrue(nTriples.contains("https://example.org/restrictions#hasPart"), nTriples);
  }

  @Test
  @ResourceLock("ontology-sparql-worker")
  void scopedSparqlCannotObserveAnotherGlossaryOrSelectExternalGraphs(TestNamespace ns)
      throws Exception {
    Glossary visibleGlossary = GlossaryTestFactory.createWithName(ns, "visibleGlossary");
    Glossary isolatedGlossary = GlossaryTestFactory.createWithName(ns, "isolatedGlossary");
    URI visibleIri = URI.create("https://example.org/scoped#VisibleConcept");
    URI isolatedIri = URI.create("https://example.org/scoped#IsolatedConcept");
    createTerm(visibleGlossary, "VisibleConcept", visibleIri);
    createTerm(isolatedGlossary, "IsolatedConcept", isolatedIri);
    SparqlQuery query =
        new SparqlQuery()
            .withQuery("SELECT ?subject WHERE { ?subject ?predicate ?object }")
            .withFormat(SparqlQuery.Format.JSON);

    HttpResponse<String> response = queryOntology(visibleGlossary, query);

    assertEquals(200, response.statusCode(), response.body());
    assertTrue(response.body().contains(visibleIri.toString()), response.body());
    assertFalse(response.body().contains(isolatedIri.toString()), response.body());

    SparqlQuery external =
        new SparqlQuery()
            .withQuery("SELECT * FROM <https://example.org/external> WHERE { ?s ?p ?o }");
    HttpResponse<String> rejected = queryOntology(visibleGlossary, external);
    assertEquals(400, rejected.statusCode(), rejected.body());
  }

  @Test
  @ResourceLock("ontology-sparql-worker")
  void rejectsMemoryExhaustionForANonAdminAndServesTheNextQuery(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final String path = "/v1/glossaries/" + glossary.getId() + "/sparql";
    final var http = SdkClients.user2Client().getHttpClient();
    final StringBuilder query = new StringBuilder("SELECT ?s27 WHERE { BIND(\"12345678\" AS ?s0) ");
    for (int index = 1; index <= 27; index++) {
      query.append("BIND(CONCAT(?s%d, ?s%d) AS ?s%d) ".formatted(index - 1, index - 1, index));
    }
    query.append('}');

    final OpenMetadataException failure =
        assertThrows(
            OpenMetadataException.class,
            () ->
                http.execute(
                    HttpMethod.POST,
                    path,
                    new SparqlQuery().withQuery(query.toString()),
                    JsonNode.class));

    assertEquals(400, failure.getStatusCode());
    assertTrue(failure.getMessage().contains("memory"), failure.getMessage());
    final JsonNode result =
        http.execute(HttpMethod.POST, path, new SparqlQuery().withQuery("ASK {}"), JsonNode.class);
    assertTrue(result.path("boolean").asBoolean());
  }

  @Test
  @ResourceLock("ontology-sparql-worker")
  void servesConcurrentAskQueriesFromDifferentPrincipals(TestNamespace ns) throws Exception {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final String firstToken = SdkClients.user1Client().getConfig().getAccessToken();
    final String secondToken = SdkClients.user2Client().getConfig().getAccessToken();
    final CountDownLatch ready = new CountDownLatch(2);
    try (final var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      final var first = executor.submit(() -> askTogether(glossary, firstToken, ready));
      final var second = executor.submit(() -> askTogether(glossary, secondToken, ready));
      for (final var pending : List.of(first, second)) {
        final HttpResponse<String> response = pending.get(60, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(OBJECT_MAPPER.readTree(response.body()).path("boolean").asBoolean());
      }
    }
  }

  @Test
  @ResourceLock("ontology-sparql-worker")
  void validatesBeforeWorkerAdmissionAndSuggestsRetryForSaturation(TestNamespace ns)
      throws Exception {
    assumeFalse(OssTestServer.isExternalMode(), "Requires the embedded server's worker admission");
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CountDownLatch materializing = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final var holder =
        new OntologySparqlQueryService(
            (id, includeRelations) -> {
              materializing.countDown();
              try {
                assertTrue(release.await(20, TimeUnit.SECONDS));
              } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
              }
              return ModelFactory.createDefaultModel();
            },
            new SparqlFederationGuard(null));
    try (final var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      final var running =
          executor.submit(
              () -> holder.query(glossary.getId(), new SparqlQuery().withQuery("ASK {}")));
      try {
        assertTrue(materializing.await(10, TimeUnit.SECONDS));
        final HttpResponse<String> invalid =
            queryOntology(glossary, new SparqlQuery().withQuery("not sparql"));
        assertEquals(400, invalid.statusCode(), invalid.body());
        final HttpResponse<String> saturated =
            queryOntology(glossary, new SparqlQuery().withQuery("ASK {}"));
        assertEquals(429, saturated.statusCode(), saturated.body());
        assertTrue(
            Integer.parseInt(saturated.headers().firstValue("Retry-After").orElseThrow()) > 0);
      } finally {
        release.countDown();
      }
      assertTrue(
          OBJECT_MAPPER
              .readTree(running.get(30, TimeUnit.SECONDS).body())
              .path("boolean")
              .asBoolean());
    }
  }

  private static HttpResponse<String> askTogether(
      final Glossary glossary, final String token, final CountDownLatch ready) throws Exception {
    ready.countDown();
    assertTrue(ready.await(10, TimeUnit.SECONDS));
    final String path = "/v1/glossaries/" + glossary.getId() + "/sparql";
    final String body = OBJECT_MAPPER.writeValueAsString(new SparqlQuery().withQuery("ASK {}"));
    // One worker serves at a time; a waiter queues for at most 5s and is then refused with 429 and
    // Retry-After: 1 (ADR:2026-11-04-ontology-sparql-runs-in-a-bounded-worker). A client retries.
    final AtomicReference<HttpResponse<String>> response = new AtomicReference<>();
    try {
      await()
          .atMost(Duration.ofSeconds(25))
          .pollDelay(Duration.ZERO)
          .pollInterval(Duration.ofSeconds(1))
          .until(
              () -> {
                response.set(send("POST", path, body, "application/json", token));
                return response.get().statusCode() != 429;
              });
    } catch (ConditionTimeoutException stillRefused) {
      // Return the last refusal so the caller's assertion reports its status and body.
    }
    return response.get();
  }

  private static OntologyImportResult importTurtle(Glossary glossary, String body)
      throws Exception {
    HttpResponse<String> response = sendImport(glossary, body, FORMAT_TURTLE, false);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readValue(response.body(), OntologyImportResult.class);
  }

  private static OntologyImportResult importJsonLd(Glossary glossary, String body, boolean dryRun)
      throws Exception {
    HttpResponse<String> response = sendImport(glossary, body, FORMAT_JSON_LD, dryRun);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readValue(response.body(), OntologyImportResult.class);
  }

  private static HttpResponse<String> sendImport(
      Glossary glossary, String body, String format, boolean dryRun) throws Exception {
    String path =
        "/v1/glossaries/name/"
            + glossary.getName()
            + "/importRdf?format="
            + format
            + "&dryRun="
            + dryRun;
    return send("PUT", path, body, contentType(format));
  }

  private static String contentType(String format) {
    return FORMAT_JSON_LD.equals(format) ? "application/ld+json" : "text/turtle";
  }

  private static GlossaryTerm term(Glossary glossary, String name) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .getByName(glossary.getFullyQualifiedName() + "." + name, "");
  }

  private static void createTerm(Glossary glossary, String name, URI iri) {
    SdkClients.adminClient()
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withIri(iri));
  }

  private static String exportOntology(Glossary glossary, String format) throws Exception {
    String path = "/v1/glossaries/" + glossary.getId() + "/exportOntology?format=" + format;
    HttpResponse<String> response = send("GET", path, "", "application/json");
    assertEquals(200, response.statusCode(), response.body());
    return response.body();
  }

  private static HttpResponse<String> queryOntology(Glossary glossary, SparqlQuery query)
      throws Exception {
    String path = "/v1/glossaries/" + glossary.getId() + "/sparql";
    return send("POST", path, OBJECT_MAPPER.writeValueAsString(query), "application/json");
  }

  private static HttpResponse<String> send(
      String method, String path, String body, String contentType) throws Exception {
    return send(method, path, body, contentType, SdkClients.getAdminToken());
  }

  private static HttpResponse<String> send(
      String method, String path, String body, String contentType, String token) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", contentType)
            .timeout(Duration.ofSeconds(60))
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .build();
    return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
  }
}

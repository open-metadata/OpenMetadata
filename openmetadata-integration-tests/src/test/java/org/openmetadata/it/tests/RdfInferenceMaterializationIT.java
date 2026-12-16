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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.data.OntologyInferenceExplanation;
import org.openmetadata.schema.api.data.OntologyInferenceExplanationRequest;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.type.RdfObjectKind;
import org.openmetadata.schema.type.RdfStatement;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.rdf.RdfRepository;

/** Compatibility of previously materialized RDF facts after retirement of the rule API. */
@Tag("rdf")
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@EnabledIfSystemProperty(named = "enableRdf", matches = "true")
public class RdfInferenceMaterializationIT {
  private static final String BASE_URI = "https://open-metadata.org/";
  private static final String INFERRED_GRAPH_BASE = BASE_URI + "graph/inferred/";
  private static final String KNOWLEDGE_GRAPH = BASE_URI + "graph/knowledge";
  private static final String BELONGS_TO_GLOSSARY = BASE_URI + "ontology/belongsToGlossary";
  private static final String BELONGS_TO_DOMAIN = BASE_URI + "ontology/belongsToDomain";
  private static final String INFERRED_PREDICATE = "urn:ontology-test:inferred";
  private static final String TEST_RESOURCE_BASE = "urn:ontology-test:";
  private static final long LAST_MATERIALIZED_AT = 1_750_000_000_000L;
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  @AfterEach
  void cleanup(final TestNamespace namespace) {
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @ParameterizedTest
  @CsvSource({
    "GET, /v1/rdf/rules",
    "GET, /v1/rdf/rules/{name}",
    "PUT, /v1/rdf/rules/{name}",
    "DELETE, /v1/rdf/rules/{name}",
    "POST, /v1/rdf/rules/validate",
    "POST, /v1/rdf/rules/materialize"
  })
  void retiredRuleRoutesReturn404(
      final String method, final String path, final TestNamespace namespace) throws Exception {
    final String name = "retired-" + namespace.uniqueShortId();
    insertStoredRule(name);
    try {
      final HttpResponse<String> response =
          adminRequest(method, path.replace("{name}", name), null);
      assertEquals(404, response.statusCode(), response.body());
    } finally {
      removeStoredRule(name);
    }
  }

  @Test
  void explainsOnlyMaterializedStatementsInTheAuthorizedGlossary(final TestNamespace namespace) {
    final Glossary glossary = GlossaryTestFactory.createSimple(namespace);
    final Glossary otherGlossary = GlossaryTestFactory.createWithName(namespace, "otherGlossary");
    final String suffix = namespace.uniqueShortId();
    final String name = "explain-" + suffix;
    final String graph = INFERRED_GRAPH_BASE + name;
    final String subject = TEST_RESOURCE_BASE + "concept:" + suffix;
    final String object = TEST_RESOURCE_BASE + "parent:" + suffix;

    try {
      insertExplanationFacts(glossary, graph, subject, object);
      insertStoredRule(name);
      assertExplanation(glossary, otherGlossary, name, subject, object);
    } finally {
      try {
        removeFixtureGraph(graph, subject);
      } finally {
        removeStoredRule(name);
      }
    }
  }

  @Test
  void inferenceLevelNoneLeavesOutMaterializedConclusions(final TestNamespace namespace)
      throws Exception {
    final String suffix = namespace.uniqueShortId();
    final String table = TEST_RESOURCE_BASE + "table:" + suffix;
    final String column = TEST_RESOURCE_BASE + "column:" + suffix;
    final String domain = TEST_RESOURCE_BASE + "domain:" + suffix;
    final String graph = INFERRED_GRAPH_BASE + "domain-" + suffix;
    final String inherited = "ASK { <%s> <%s> <%s> }".formatted(column, BELONGS_TO_DOMAIN, domain);
    final String asserted = "ASK { <%s> <%s> <%s> }".formatted(table, BELONGS_TO_DOMAIN, domain);
    try {
      insertDomainFacts(graph, table, column, domain);
      assertTrue(ask(inherited, SparqlQuery.Inference.CUSTOM));
      assertFalse(ask(inherited, SparqlQuery.Inference.NONE));
      assertTrue(ask(asserted, SparqlQuery.Inference.NONE));
    } finally {
      removeFixtureGraph(graph, table);
    }
  }

  private static void assertExplanation(
      final Glossary glossary,
      final Glossary otherGlossary,
      final String name,
      final String subject,
      final String object) {
    final var reasoning = SdkClients.adminClient().ontologyReasoning();
    final OntologyInferenceExplanation explanation =
        reasoning.explain(explanationRequest(glossary, subject, object));
    final OntologyInferenceExplanation isolated =
        reasoning.explain(explanationRequest(otherGlossary, subject, object));

    assertTrue(explanation.getInferred());
    assertFalse(explanation.getAsserted());
    assertEquals(1, explanation.getExplanations().size());
    final var rule = explanation.getExplanations().getFirst();
    assertEquals(name, rule.getRule().getName());
    assertEquals(LAST_MATERIALIZED_AT, rule.getLastMaterializedAt());
    assertEquals(1L, rule.getTripleCount());
    assertFalse(isolated.getInferred());
    assertTrue(isolated.getExplanations().isEmpty());
  }

  private static void insertStoredRule(final String name) {
    final String rule =
        JsonUtils.pojoToJson(
            new InferenceRule()
                .withName(name)
                .withRuleBody(
                    "CONSTRUCT { ?s <urn:ontology-test:inferred> ?o } WHERE { ?s <urn:source> ?o }"));
    final String json =
        TestSuiteBootstrap.getConnectionType() == ConnectionType.POSTGRES
            ? "CAST(:json AS JSONB)"
            : ":json";
    final String sql =
        """
        INSERT INTO rdf_inference_rule (name, json, dirty, updatedAt, lastMaterializedAt, lastTripleCount)
        VALUES (:name, %s, FALSE, :materializedAt, :materializedAt, 1)
        """
            .formatted(json);
    Entity.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate(sql)
                    .bind("name", name)
                    .bind("json", rule)
                    .bind("materializedAt", LAST_MATERIALIZED_AT)
                    .execute());
  }

  private static void removeStoredRule(final String name) {
    Entity.getJdbi()
        .useHandle(handle -> handle.execute("DELETE FROM rdf_inference_rule WHERE name = ?", name));
  }

  private static void insertExplanationFacts(
      final Glossary glossary, final String graph, final String subject, final String object) {
    final String glossaryUri = BASE_URI + "entity/glossary/" + glossary.getId();
    RdfRepository.getInstance()
        .executeSparqlUpdate(
            """
        INSERT DATA {
          GRAPH <%s> { <%s> <%s> <%s> . }
          GRAPH <%s> { <%s> <%s> <%s> . }
        }
        """
                .formatted(
                    KNOWLEDGE_GRAPH,
                    subject,
                    BELONGS_TO_GLOSSARY,
                    glossaryUri,
                    graph,
                    subject,
                    INFERRED_PREDICATE,
                    object));
  }

  private static void insertDomainFacts(
      final String graph, final String table, final String column, final String domain) {
    RdfRepository.getInstance()
        .executeSparqlUpdate(
            """
        INSERT DATA {
          GRAPH <%s> { <%s> <%s> <%s> . }
          GRAPH <%s> { <%s> <%s> <%s> . }
        }
        """
                .formatted(
                    KNOWLEDGE_GRAPH,
                    table,
                    BELONGS_TO_DOMAIN,
                    domain,
                    graph,
                    column,
                    BELONGS_TO_DOMAIN,
                    domain));
  }

  private static void removeFixtureGraph(final String graph, final String subject) {
    RdfRepository.getInstance()
        .executeSparqlUpdate(
            """
        DROP SILENT GRAPH <%s>;
        DELETE WHERE { GRAPH <%s> { <%s> ?predicate ?object } }
        """
                .formatted(graph, KNOWLEDGE_GRAPH, subject));
  }

  private static OntologyInferenceExplanationRequest explanationRequest(
      final Glossary glossary, final String subject, final String object) {
    final RdfStatement statement =
        new RdfStatement()
            .withSubjectIri(URI.create(subject))
            .withPredicateIri(URI.create(INFERRED_PREDICATE))
            .withObjectKind(RdfObjectKind.IRI)
            .withObjectIri(URI.create(object));
    return new OntologyInferenceExplanationRequest()
        .withGlossaryId(glossary.getId())
        .withStatement(statement);
  }

  private static boolean ask(final String query, final SparqlQuery.Inference inference)
      throws Exception {
    final String body =
        OBJECT_MAPPER.writeValueAsString(
            new SparqlQuery().withQuery(query).withInference(inference));
    final HttpResponse<String> response = adminRequest("POST", "/v1/rdf/sparql", body);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(response.body()).path("boolean").asBoolean();
  }

  private static HttpResponse<String> adminRequest(
      final String method, final String path, final String body) throws Exception {
    final HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .timeout(Duration.ofSeconds(30));
    if (body != null) {
      request.header("Content-Type", "application/json");
    }
    final HttpRequest.BodyPublisher publisher =
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body);
    return HTTP_CLIENT.send(
        request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
  }
}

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.RdfInferenceRuns;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.data.OntologyInferenceExplanation;
import org.openmetadata.schema.api.data.OntologyInferenceExplanationRequest;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.type.RdfObjectKind;
import org.openmetadata.schema.type.RdfStatement;
import org.openmetadata.sdk.services.ontology.InferenceRuleService;

@Tag(TestTags.RDF)
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@EnabledIfSystemProperty(named = "enableRdf", matches = "true")
public class RdfInferenceMaterializationIT {
  private static final String KNOWLEDGE_GRAPH = "https://open-metadata.org/graph/knowledge";
  private static final String BELONGS_TO_GLOSSARY =
      "https://open-metadata.org/ontology/belongsToGlossary";
  private static final String OM_TABLE = "https://open-metadata.org/ontology/Table";
  private static final String BELONGS_TO_DOMAIN =
      "https://open-metadata.org/ontology/belongsToDomain";
  private static final String HAS_COLUMN = "https://open-metadata.org/ontology/hasColumn";
  private static final String DOMAIN_MEMBERSHIP_RULE = "domain-membership-inheritance";
  private static final String SPARQL_PATH = "/v1/rdf/sparql";
  private static final String TEST_RESOURCE_BASE = "urn:ontology-test:";
  private static final String SOURCE_PREDICATE = TEST_RESOURCE_BASE + "source";
  private static final String INFERRED_PREDICATE = TEST_RESOURCE_BASE + "inferred";
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private static final String RULES_PATH = "/v1/rdf/rules";
  private static final String VALIDATE_PATH = RULES_PATH + "/validate";
  private static final String MATERIALIZE_PATH = RULES_PATH + "/materialize";
  private static final String DATA_CONSUMER_EMAIL = "data-consumer@open-metadata.org";
  private static final int TOKEN_TTL_SECONDS = 3600;

  @BeforeAll
  static void ensureDataConsumerUser() {
    UserTestFactory.getDataConsumer(null);
  }

  @AfterEach
  void cleanup(final TestNamespace namespace) {
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  void validateAcceptsCanonicalConstructRule(final TestNamespace namespace) throws Exception {
    final ValidationOutcome outcome = validateRule(rule("valid-" + namespace.uniqueShortId()));

    assertTrue(outcome.valid(), () -> "expected valid rule, errors=" + outcome.errors());
    assertTrue(outcome.errors().isEmpty());
  }

  @Test
  void validateRejectsNonConstructQuery(final TestNamespace namespace) throws Exception {
    final ValidationOutcome outcome =
        validateRule(
            ruleWithBody(
                "select-" + namespace.uniqueShortId(), "SELECT ?subject WHERE { ?subject ?p ?o }"));

    assertFalse(outcome.valid());
    assertTrue(outcome.hasError("must be a SPARQL CONSTRUCT query"));
  }

  @Test
  void validateRejectsServiceClause(final TestNamespace namespace) throws Exception {
    final String body =
        "CONSTRUCT { ?s <urn:x:p> ?o } WHERE { SERVICE <urn:x:remote> { ?s <urn:x:src> ?o } }";
    final ValidationOutcome outcome =
        validateRule(ruleWithBody("svc-" + namespace.uniqueShortId(), body));

    assertFalse(outcome.valid());
    assertTrue(outcome.hasError("must not contain SERVICE clauses"));
  }

  @Test
  void validateRejectsDatasetClause(final TestNamespace namespace) throws Exception {
    final String body =
        "CONSTRUCT { ?s <urn:x:p> ?o } FROM <urn:x:graph> WHERE { ?s <urn:x:src> ?o }";
    final ValidationOutcome outcome =
        validateRule(ruleWithBody("ds-" + namespace.uniqueShortId(), body));

    assertFalse(outcome.valid());
    assertTrue(outcome.hasError("FROM or FROM NAMED dataset clauses"));
  }

  @Test
  void validateRejectsResultModifiers(final TestNamespace namespace) throws Exception {
    final String body =
        "CONSTRUCT { ?s <urn:x:p> ?o } WHERE { ?s <urn:x:src> ?o } ORDER BY ?s LIMIT 10";
    final ValidationOutcome outcome =
        validateRule(ruleWithBody("mod-" + namespace.uniqueShortId(), body));

    assertFalse(outcome.valid());
    assertTrue(outcome.hasError("LIMIT, OFFSET, or ORDER BY modifiers"));
  }

  @Test
  void upsertRejectsInvalidRuleBodyWith400(final TestNamespace namespace) throws Exception {
    final String name = "bad-" + namespace.uniqueShortId();
    final InferenceRule invalid = ruleWithBody(name, "SELECT ?subject WHERE { ?subject ?p ?o }");
    final HttpResponse<String> response =
        adminRequest("PUT", RULES_PATH + "/" + name, json(invalid));

    assertEquals(400, response.statusCode(), response.body());
  }

  @Test
  void deleteSystemRuleReturns400() throws Exception {
    final String systemRule = firstSystemRuleName();
    final HttpResponse<String> response =
        adminRequest("DELETE", RULES_PATH + "/" + systemRule, null);

    assertEquals(400, response.statusCode(), response.body());
  }

  @Test
  void getUnknownRuleReturns404(final TestNamespace namespace) throws Exception {
    final HttpResponse<String> response =
        adminRequest("GET", RULES_PATH + "/missing-" + namespace.uniqueShortId(), null);

    assertEquals(404, response.statusCode(), response.body());
  }

  @Test
  void getRuleAsNonAdminReturns403(final TestNamespace namespace) throws Exception {
    assertEquals(403, nonAdminRequest("GET", RULES_PATH + "/anything", null).statusCode());
  }

  @Test
  void upsertRuleAsNonAdminReturns403(final TestNamespace namespace) throws Exception {
    final String name = "denied-" + namespace.uniqueShortId();
    assertEquals(
        403, nonAdminRequest("PUT", RULES_PATH + "/" + name, json(rule(name))).statusCode());
  }

  @Test
  void deleteRuleAsNonAdminReturns403(final TestNamespace namespace) throws Exception {
    assertEquals(403, nonAdminRequest("DELETE", RULES_PATH + "/anything", null).statusCode());
  }

  @Test
  void validateRuleAsNonAdminReturns403(final TestNamespace namespace) throws Exception {
    final String name = "denied-" + namespace.uniqueShortId();
    assertEquals(403, nonAdminRequest("POST", VALIDATE_PATH, json(rule(name))).statusCode());
  }

  @Test
  void materializeRulesAsNonAdminReturns403(final TestNamespace namespace) throws Exception {
    assertEquals(403, nonAdminRequest("POST", MATERIALIZE_PATH, null).statusCode());
  }

  @Test
  void explainsOnlyMaterializedStatementsInTheAuthorizedGlossary(final TestNamespace namespace)
      throws Exception {
    final Glossary glossary = GlossaryTestFactory.createSimple(namespace);
    final Glossary otherGlossary = GlossaryTestFactory.createWithName(namespace, "otherGlossary");
    final String suffix = namespace.uniqueShortId();
    final String ruleName = "explain-" + suffix;
    final String subject = TEST_RESOURCE_BASE + "concept:" + suffix;
    final String object = TEST_RESOURCE_BASE + "parent:" + suffix;
    final InferenceRuleService rules = SdkClients.adminClient().inferenceRules();
    rules.upsert(ruleName, rule(ruleName));
    try {
      insertScopedSource(glossary, subject, object);
      RdfInferenceRuns.materializeWhenIdle(true, ruleName);

      // A scheduled run empties rule graphs before recomputing them, so wait for it to settle.
      final OntologyInferenceExplanation explanation =
          Awaitility.await("materialized explanation")
              .atMost(Duration.ofMinutes(3))
              .pollInterval(Duration.ofSeconds(1))
              .until(
                  () ->
                      SdkClients.adminClient()
                          .ontologyReasoning()
                          .explain(explanationRequest(glossary, subject, object)),
                  candidate -> Boolean.TRUE.equals(candidate.getInferred()));
      final OntologyInferenceExplanation isolated =
          SdkClients.adminClient()
              .ontologyReasoning()
              .explain(explanationRequest(otherGlossary, subject, object));

      assertTrue(explanation.getInferred());
      assertFalse(explanation.getAsserted());
      assertEquals(ruleName, explanation.getExplanations().getFirst().getRule().getName());
      assertFalse(isolated.getInferred());
      assertTrue(isolated.getExplanations().isEmpty());
    } finally {
      cleanupRule(rules, ruleName);
      deleteScopedSource(subject);
    }
  }

  @Test
  void inferenceLevelNoneLeavesOutMaterializedConclusions(final TestNamespace namespace)
      throws Exception {
    final String suffix = namespace.uniqueShortId();
    final String table = TEST_RESOURCE_BASE + "table:" + suffix;
    final String column = TEST_RESOURCE_BASE + "column:" + suffix;
    final String domain = TEST_RESOURCE_BASE + "domain:" + suffix;
    final String inherited = "ASK { <%s> <%s> <%s> }".formatted(column, BELONGS_TO_DOMAIN, domain);
    final String asserted = "ASK { <%s> <%s> <%s> }".formatted(table, BELONGS_TO_DOMAIN, domain);
    insertTableInDomain(table, column, domain);
    try {
      RdfInferenceRuns.materializeWhenIdle(true, DOMAIN_MEMBERSHIP_RULE);

      // A scheduled run empties rule graphs before recomputing them, so wait for it to settle.
      Awaitility.await("materialized domain membership of the column")
          .atMost(Duration.ofMinutes(3))
          .pollInterval(Duration.ofSeconds(1))
          .until(() -> ask(inherited, SparqlQuery.Inference.CUSTOM));
      assertFalse(ask(inherited, SparqlQuery.Inference.NONE));
      assertTrue(ask(asserted, SparqlQuery.Inference.NONE));
    } finally {
      deleteScopedSource(table);
    }
  }

  private static void insertTableInDomain(
      final String table, final String column, final String domain) throws Exception {
    update(
        "INSERT DATA { GRAPH <%s> { <%s> a <%s> ; <%s> <%s> ; <%s> <%s> . } }"
            .formatted(
                KNOWLEDGE_GRAPH, table, OM_TABLE, BELONGS_TO_DOMAIN, domain, HAS_COLUMN, column));
  }

  private static boolean ask(final String query, final SparqlQuery.Inference inference)
      throws Exception {
    final String body =
        OBJECT_MAPPER.writeValueAsString(
            new SparqlQuery().withQuery(query).withInference(inference));
    final HttpResponse<String> response = adminRequest("POST", SPARQL_PATH, body);
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(response.body()).path("boolean").asBoolean();
  }

  private static InferenceRule rule(final String name) {
    return new InferenceRule()
        .withName(name)
        .withDisplayName("Integration test rule")
        .withEnabled(true)
        .withPriority(9000)
        .withRuleBody(
            "CONSTRUCT { ?subject <%s> ?object } WHERE { ?subject <%s> ?object }"
                .formatted(INFERRED_PREDICATE, SOURCE_PREDICATE));
  }

  private static InferenceRule ruleWithBody(final String name, final String body) {
    return rule(name).withRuleBody(body);
  }

  private static ValidationOutcome validateRule(final InferenceRule rule) throws Exception {
    final HttpResponse<String> response = adminRequest("POST", VALIDATE_PATH, json(rule));
    assertEquals(200, response.statusCode(), response.body());
    final JsonNode result = OBJECT_MAPPER.readTree(response.body());
    final List<String> errors = new ArrayList<>();
    result.path("errors").forEach(error -> errors.add(error.asText()));
    return new ValidationOutcome(result.path("valid").asBoolean(), errors);
  }

  private static String firstSystemRuleName() {
    return SdkClients.adminClient().inferenceRules().list().getRules().stream()
        .filter(status -> Boolean.TRUE.equals(status.getSystemRule()))
        .map(status -> status.getRule().getName())
        .findFirst()
        .orElseThrow(() -> new AssertionError("No system inference rule is available"));
  }

  private static String json(final InferenceRule rule) throws Exception {
    return OBJECT_MAPPER.writeValueAsString(rule);
  }

  private static HttpResponse<String> adminRequest(
      final String method, final String path, final String body) throws Exception {
    return request(SdkClients.getAdminToken(), method, path, body);
  }

  private static HttpResponse<String> nonAdminRequest(
      final String method, final String path, final String body) throws Exception {
    return request(dataConsumerToken(), method, path, body);
  }

  private static HttpResponse<String> request(
      final String token, final String method, final String path, final String body)
      throws Exception {
    final HttpRequest.BodyPublisher publisher =
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body);
    final HttpRequest.Builder builder =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .header("Authorization", "Bearer " + token)
            .timeout(Duration.ofSeconds(30));
    if (body != null) {
      builder.header("Content-Type", "application/json");
    }
    return HTTP_CLIENT.send(
        builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String dataConsumerToken() {
    return JwtAuthProvider.tokenFor(
        DATA_CONSUMER_EMAIL, DATA_CONSUMER_EMAIL, new String[] {"DataConsumer"}, TOKEN_TTL_SECONDS);
  }

  private static void insertScopedSource(
      final Glossary glossary, final String subject, final String object) throws Exception {
    final String glossaryUri = "https://open-metadata.org/entity/glossary/" + glossary.getId();
    update(
        "INSERT DATA { GRAPH <%s> { <%s> <%s> <%s> . <%s> <%s> <%s> . } }"
            .formatted(
                KNOWLEDGE_GRAPH,
                subject,
                SOURCE_PREDICATE,
                object,
                subject,
                BELONGS_TO_GLOSSARY,
                glossaryUri));
  }

  private static void deleteScopedSource(final String subject) throws Exception {
    update(
        "DELETE WHERE { GRAPH <%s> { <%s> ?predicate ?object } }"
            .formatted(KNOWLEDGE_GRAPH, subject));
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

  private static void cleanupRule(final InferenceRuleService service, final String ruleName) {
    final boolean exists =
        service.list().getRules().stream()
            .anyMatch(status -> ruleName.equals(status.getRule().getName()));
    if (exists) {
      service.delete(ruleName);
    }
  }

  private static void update(final String update) throws Exception {
    final String body = OBJECT_MAPPER.writeValueAsString(new SparqlQuery().withQuery(update));
    final HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + "/v1/rdf/sparql/update"))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    final HttpResponse<String> response =
        HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
  }

  private record ValidationOutcome(boolean valid, List<String> errors) {
    private ValidationOutcome {
      errors = List.copyOf(errors);
    }

    private boolean hasError(final String expectedMessage) {
      return errors.stream().anyMatch(error -> error.contains(expectedMessage));
    }
  }
}

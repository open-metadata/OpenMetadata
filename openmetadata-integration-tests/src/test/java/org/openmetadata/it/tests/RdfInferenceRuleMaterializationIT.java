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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.util.RdfInferenceRuns;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.configuration.rdf.InferenceMaterializationResult;
import org.openmetadata.schema.api.configuration.rdf.InferenceRule;
import org.openmetadata.schema.api.configuration.rdf.InferenceRuleStatus;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.sdk.services.ontology.InferenceRuleService;

/**
 * The lifecycle of a custom inference rule: stored, marked dirty, materialized, invalidated and
 * cleared. Every RDF write through the server marks all rules dirty, so the clean state right after
 * materializing is only observable while no other test is writing.
 */
@Tag(TestTags.RDF)
@Isolated("Asserts the clean rule state that any concurrent RDF write would mark dirty")
@ExtendWith(TestNamespaceExtension.class)
@EnabledIfSystemProperty(named = "enableRdf", matches = "true")
public class RdfInferenceRuleMaterializationIT {
  private static final String INFERRED_GRAPH_BASE = "https://open-metadata.org/graph/inferred/";
  private static final String TEST_RESOURCE_BASE = "urn:ontology-test:";
  private static final String SOURCE_PREDICATE = TEST_RESOURCE_BASE + "source";
  private static final String INVALIDATION_PREDICATE = TEST_RESOURCE_BASE + "source-2";
  private static final String INFERRED_PREDICATE = TEST_RESOURCE_BASE + "inferred";
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  @Test
  void persistsInvalidatesMaterializesAndClearsCustomRules(final TestNamespace namespace)
      throws Exception {
    final String suffix = namespace.uniqueShortId();
    final String ruleName = "it-" + suffix;
    final MaterializationFixture fixture =
        new MaterializationFixture(
            ruleName,
            TEST_RESOURCE_BASE + "subject:" + suffix,
            TEST_RESOURCE_BASE + "object:" + suffix,
            INFERRED_GRAPH_BASE + ruleName,
            TEST_RESOURCE_BASE + "graph:" + suffix,
            SOURCE_PREDICATE + ":" + suffix);
    final InferenceRuleService service = SdkClients.adminClient().inferenceRules();

    service.upsert(ruleName, fixtureRule(fixture));
    try {
      verifyMaterializationLifecycle(service, fixture);
    } finally {
      cleanupRule(service, ruleName);
      deleteSourceTriples(fixture);
    }
  }

  // A source predicate of its own keeps this rule from matching the sources of other tests.
  private static InferenceRule fixtureRule(final MaterializationFixture fixture) {
    return new InferenceRule()
        .withName(fixture.ruleName())
        .withDisplayName("Integration test rule")
        .withEnabled(true)
        .withPriority(9000)
        .withRuleBody(
            "CONSTRUCT { ?subject <%s> ?object } WHERE { ?subject <%s> ?object }"
                .formatted(INFERRED_PREDICATE, fixture.sourcePredicate()));
  }

  private static void verifyMaterializationLifecycle(
      final InferenceRuleService service, final MaterializationFixture fixture) throws Exception {
    insertSourceTriple(fixture);
    assertSuccessfulMaterialization(service, fixture);
    insertInvalidatingTriple(fixture);
    assertTrue(service.get(fixture.ruleName()).getDirty());
    service.delete(fixture.ruleName());
    // A scheduled run in progress during the delete leaves the graph for the next run to empty.
    RdfInferenceRuns.materializeWhenIdle(false, null);
    assertFalse(hasInferredTriple(fixture));
  }

  private static void assertSuccessfulMaterialization(
      final InferenceRuleService service, final MaterializationFixture fixture) {
    final InferenceRuleStatus dirty = service.get(fixture.ruleName());
    final InferenceMaterializationResult result =
        RdfInferenceRuns.materializeWhenIdle(true, fixture.ruleName());
    final InferenceRuleStatus materialized = service.get(fixture.ruleName());

    assertTrue(dirty.getDirty());
    assertEquals(0, result.getFailedRules(), () -> "Failed rules: " + result.getProcessedRules());
    assertTrue(
        result.getProcessedRules().stream()
            .anyMatch(status -> fixture.ruleName().equals(status.getRule().getName())));
    assertFalse(materialized.getDirty());
    assertEquals(1, materialized.getTripleCount());
    assertTrue(hasInferredTriple(fixture));
  }

  private static boolean hasInferredTriple(final MaterializationFixture fixture) {
    final String ask =
        "ASK { GRAPH <%s> { <%s> <%s> <%s> } }"
            .formatted(fixture.graphUri(), fixture.subject(), INFERRED_PREDICATE, fixture.object());
    return RdfTestUtils.executeSparqlAsk(ask);
  }

  // The store's default graph is the union of its named graphs, so a triple
  // written without GRAPH is invisible to rules; sources go in a named graph.
  private static void insertSourceTriple(final MaterializationFixture fixture) throws Exception {
    update(
        "INSERT DATA { GRAPH <%s> { <%s> <%s> <%s> } }"
            .formatted(
                fixture.sourceGraph(),
                fixture.subject(),
                fixture.sourcePredicate(),
                fixture.object()));
  }

  private static void insertInvalidatingTriple(final MaterializationFixture fixture)
      throws Exception {
    update(
        "INSERT DATA { GRAPH <%s> { <%s> <%s> <%s> } }"
            .formatted(
                fixture.sourceGraph(),
                fixture.subject(),
                INVALIDATION_PREDICATE,
                fixture.object()));
  }

  private static void deleteSourceTriples(final MaterializationFixture fixture) throws Exception {
    update(
        "DELETE WHERE { GRAPH <%s> { <%s> ?predicate <%s> } }"
            .formatted(fixture.sourceGraph(), fixture.subject(), fixture.object()));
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

  private record MaterializationFixture(
      String ruleName,
      String subject,
      String object,
      String graphUri,
      String sourceGraph,
      String sourcePredicate) {}
}

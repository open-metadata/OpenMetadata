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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.OntologyShapePolicyRules;
import org.openmetadata.service.security.policyevaluator.SubjectCache;

/**
 * Exercises the 2.2.0 step that adds the shape resource to the seeded author and reviewer
 * policies, against the real database. A policy created by an earlier release keeps its old rule,
 * because seeding creates a policy only when it is missing.
 */
// rewrites seeded policies that every user of the shared server is evaluated against
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapePolicyMigrationIT extends BaseOntologyApprovalIT {
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final String RESOURCE = "ontologyShape";
  private static final String AUTHOR_POLICY = "OntologyAuthorPolicy";
  private static final String AUTHOR_RULE = "OntologyAuthorPolicy-AuthorRule";
  private static final String REVIEWER_POLICY = "OntologyReviewerPolicy";
  private static final String REVIEWER_RULE = "OntologyReviewerPolicy-ViewRule";

  @Test
  void upgradeGivesAuthorsTheShapeRightOnceAndLeavesTheOtherRulesAlone(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final User author = createAuthor(ns);
    final String body = JsonUtils.pojoToJson(shape(ontology, "UpgradedAuthorShape"));
    removeResource(AUTHOR_POLICY, AUTHOR_RULE);
    removeResource(REVIEWER_POLICY, REVIEWER_RULE);
    final List<String> releaseRuleBefore =
        resources(AUTHOR_POLICY, "OntologyAuthorPolicy-ReleaseRule");
    assertEquals(403, createShape(author, body), "an upgraded install starts without the right");

    try {
      step();
      step();

      assertEquals(
          1, resources(AUTHOR_POLICY, AUTHOR_RULE).stream().filter(RESOURCE::equals).count());
      assertEquals(
          1, resources(REVIEWER_POLICY, REVIEWER_RULE).stream().filter(RESOURCE::equals).count());
      assertEquals(
          List.of(
              "ontology",
              "ontologyAxiom",
              "ontologyChangeSet",
              "ontologyConcept",
              "ontologyProperty",
              RESOURCE),
          resources(AUTHOR_POLICY, AUTHOR_RULE).stream().sorted().toList());
      assertEquals(releaseRuleBefore, resources(AUTHOR_POLICY, "OntologyAuthorPolicy-ReleaseRule"));
      assertEquals(201, createShape(author, body));
    } finally {
      step();
    }
  }

  private static void step() {
    final ConnectionType engine =
        "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
            ? ConnectionType.MYSQL
            : ConnectionType.POSTGRES;
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> OntologyShapePolicyRules.addShapeResource(handle, engine));
    evictPolicies();
  }

  /** Writes the rule as a release before this resource existed listed it. */
  private static void removeResource(final String policy, final String rule) {
    final JsonNode stored = readPolicy(policy);
    final ArrayNode resources = (ArrayNode) ruleOf(stored, rule).get("resources");
    for (int index = resources.size() - 1; index >= 0; index--) {
      if (RESOURCE.equals(resources.get(index).asText())) {
        resources.remove(index);
      }
    }
    final String json = stored.toString();
    final String cast =
        "mysql".equalsIgnoreCase(System.getProperty("databaseType", "postgres"))
            ? ":json"
            : "CAST(:json AS jsonb)";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle ->
                handle
                    .createUpdate("UPDATE policy_entity SET json = " + cast + " WHERE name = :name")
                    .bind("json", json)
                    .bind("name", policy)
                    .execute());
    evictPolicies();
  }

  private static List<String> resources(final String policy, final String rule) {
    final List<String> names = new ArrayList<>();
    ruleOf(readPolicy(policy), rule).get("resources").forEach(node -> names.add(node.asText()));
    return names;
  }

  private static JsonNode ruleOf(final JsonNode policy, final String rule) {
    for (final JsonNode candidate : policy.get("rules")) {
      if (rule.equals(candidate.get("name").asText())) {
        return candidate;
      }
    }
    throw new IllegalStateException("No rule " + rule);
  }

  private static JsonNode readPolicy(final String policy) {
    return JsonUtils.readTree(
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery("SELECT json FROM policy_entity WHERE name = :name")
                        .bind("name", policy)
                        .mapTo(String.class)
                        .one()));
  }

  /** A restart reads the rows again; this server keeps the policies it already loaded. */
  private static void evictPolicies() {
    for (final String name : List.of(AUTHOR_POLICY, REVIEWER_POLICY)) {
      final var policy = SdkClients.adminClient().policies().getByName(name);
      EntityRepository.invalidateCacheForEntity(
          Entity.POLICY, policy.getId(), policy.getFullyQualifiedName());
    }
    SubjectCache.invalidateAll();
  }

  private static CreateOntologyShape shape(final Ontology ontology, final String name) {
    return new CreateOntologyShape()
        .withName(name)
        .withDisplayName(name)
        .withDescription("A shape created by an author of an upgraded install")
        .withOntology(ontology.getFullyQualifiedName())
        .withTargetConcept(URI.create("https://example.org/model/Person"))
        .withSeverity(OntologyShapeSeverity.VIOLATION)
        .withConstraints(
            List.of(
                new OntologyShapeConstraint()
                    .withId("name-count")
                    .withPath(URI.create("https://example.org/model/name"))
                    .withMinCount(1)));
  }

  private static User createAuthor(final TestNamespace ns) {
    final String name = ns.shortPrefix("upgradedAuthor");
    return ns.trackRoot(
        Entity.USER,
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.om.org")
                    .withDescription("author of an upgraded install")
                    .withRoles(
                        List.of(
                            SdkClients.adminClient()
                                .roles()
                                .getByName("OntologyAuthor")
                                .getId()))));
  }

  private static int createShape(final User user, final String body) {
    final String token =
        JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 600);
    try {
      return HTTP.send(
              HttpRequest.newBuilder()
                  .uri(URI.create(SdkClients.getServerUrl() + "/v1/ontologyShapes"))
                  .header("Authorization", "Bearer " + token)
                  .header("Content-Type", "application/json")
                  .timeout(Duration.ofSeconds(60))
                  .POST(HttpRequest.BodyPublishers.ofString(body))
                  .build(),
              HttpResponse.BodyHandlers.ofString())
          .statusCode();
    } catch (java.io.IOException | InterruptedException e) {
      throw new IllegalStateException("POST /v1/ontologyShapes", e);
    }
  }
}

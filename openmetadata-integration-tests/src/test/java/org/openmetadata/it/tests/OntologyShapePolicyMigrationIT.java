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
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.OntologyShapePolicyRules;

/**
 * Exercises the 2.2.0 step that adds the shape resource to the seeded author and reviewer
 * policies. A policy created by an earlier release keeps its old rule, because seeding creates a
 * policy only when it is missing.
 *
 * <p>The seeded policies stay as they are: the test makes its own copies of them as an earlier
 * release stored them, and runs the step on a scratch database where those copies carry the
 * seeded names. It then gives its own author policy the migrated rules through the API, and an
 * author holding only that policy can create a shape.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapePolicyMigrationIT extends BaseOntologyApprovalIT {
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final String POLICIES = "policy_entity";
  private static final String RESOURCE = "ontologyShape";
  private static final String AUTHOR_POLICY = "OntologyAuthorPolicy";
  private static final String AUTHOR_RULE = "OntologyAuthorPolicy-AuthorRule";
  private static final String RELEASE_RULE = "OntologyAuthorPolicy-ReleaseRule";
  private static final String REVIEWER_POLICY = "OntologyReviewerPolicy";
  private static final String REVIEWER_RULE = "OntologyReviewerPolicy-ViewRule";

  @Test
  void upgradeGivesAuthorsTheShapeRightOnceAndLeavesTheOtherRulesAlone(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final Policy author = createAsEarlierRelease(ns, AUTHOR_POLICY, AUTHOR_RULE);
    final Policy reviewer = createAsEarlierRelease(ns, REVIEWER_POLICY, REVIEWER_RULE);
    final User user = createAuthor(ns, author);
    final String body = JsonUtils.pojoToJson(shape(ontology, "UpgradedAuthorShape"));
    assertEquals(403, createShape(user, body), "an upgraded install starts without the right");

    final AtomicReference<String> migratedRules = new AtomicReference<>();
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, POLICIES);
          ScratchTables.copyRows(
              handle,
              POLICIES,
              "id",
              List.of(author.getId().toString(), reviewer.getId().toString()));
          rename(handle, author, AUTHOR_POLICY);
          rename(handle, reviewer, REVIEWER_POLICY);
          final List<String> releaseRuleBefore = resources(handle, AUTHOR_POLICY, RELEASE_RULE);

          step(handle);
          step(handle);

          assertEquals(
              1,
              resources(handle, AUTHOR_POLICY, AUTHOR_RULE).stream()
                  .filter(RESOURCE::equals)
                  .count());
          assertEquals(
              1,
              resources(handle, REVIEWER_POLICY, REVIEWER_RULE).stream()
                  .filter(RESOURCE::equals)
                  .count());
          assertEquals(
              List.of(
                  "ontology",
                  "ontologyAxiom",
                  "ontologyChangeSet",
                  "ontologyConcept",
                  "ontologyProperty",
                  RESOURCE),
              resources(handle, AUTHOR_POLICY, AUTHOR_RULE).stream().sorted().toList());
          assertEquals(releaseRuleBefore, resources(handle, AUTHOR_POLICY, RELEASE_RULE));
          migratedRules.set(readPolicy(handle, AUTHOR_POLICY).get("rules").toString());
        });

    author.setRules(JsonUtils.readObjects(migratedRules.get(), Rule.class));
    SdkClients.adminClient().policies().update(author.getId(), author);
    assertEquals(201, createShape(user, body));
  }

  private static void step(final Handle handle) {
    OntologyShapePolicyRules.addShapeResource(handle, ScratchDatabase.dialect());
  }

  /** A copy of a seeded policy whose rule does not list the resource, as an earlier release had. */
  private static Policy createAsEarlierRelease(
      final TestNamespace ns, final String seeded, final String rule) {
    final List<Rule> rules =
        SdkClients.adminClient().policies().getByName(seeded, "rules").getRules();
    rules.stream()
        .filter(candidate -> rule.equals(candidate.getName()))
        .forEach(candidate -> candidate.getResources().remove(RESOURCE));
    return ns.trackRoot(
        Entity.POLICY,
        SdkClients.adminClient()
            .policies()
            .create(new CreatePolicy().withName(ns.shortPrefix(seeded)).withRules(rules)));
  }

  /** Gives the scratch copy the seeded name the step looks the policy up by. */
  private static void rename(final Handle handle, final Policy policy, final String name) {
    final ObjectNode json =
        (ObjectNode)
            JsonUtils.readTree(
                handle
                    .createQuery("SELECT json FROM policy_entity WHERE id = :id")
                    .bind("id", policy.getId().toString())
                    .mapTo(String.class)
                    .one());
    json.put("name", name);
    final String cast =
        ScratchDatabase.dialect() == ConnectionType.MYSQL ? ":json" : "CAST(:json AS jsonb)";
    handle
        .createUpdate("UPDATE policy_entity SET json = " + cast + " WHERE id = :id")
        .bind("json", json.toString())
        .bind("id", policy.getId().toString())
        .execute();
  }

  private static List<String> resources(
      final Handle handle, final String policy, final String rule) {
    final List<String> names = new ArrayList<>();
    ruleOf(readPolicy(handle, policy), rule)
        .get("resources")
        .forEach(node -> names.add(node.asText()));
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

  private static JsonNode readPolicy(final Handle handle, final String policy) {
    return JsonUtils.readTree(
        handle
            .createQuery("SELECT json FROM policy_entity WHERE name = :name")
            .bind("name", policy)
            .mapTo(String.class)
            .one());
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

  private static User createAuthor(final TestNamespace ns, final Policy policy) {
    final String name = ns.shortPrefix("upgradedAuthor");
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            SdkClients.adminClient()
                .roles()
                .create(
                    new CreateRole()
                        .withName(name)
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    return ns.trackRoot(
        Entity.USER,
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.om.org")
                    .withDescription("author of an upgraded install")
                    .withRoles(List.of(role.getId()))));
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
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException("POST /v1/ontologyShapes", e);
    }
  }
}

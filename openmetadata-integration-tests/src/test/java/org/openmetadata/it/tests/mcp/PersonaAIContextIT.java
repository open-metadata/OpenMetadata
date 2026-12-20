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
package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.QueuedSearchWrites;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreatePersona;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.PersonaContextDefinition;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.personaContext.ContextRule;
import org.openmetadata.schema.type.personaContext.ContextSection;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.PersonaRepository;
import org.openmetadata.service.resources.events.EventResource.EventList;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PersonaAIContextIT extends McpTestBase {
  private static final String ACTIVE_PERSONA_HEADER = "X-OpenMetadata-Persona";
  private static Persona persona;
  private static Table table;
  private static Metric metric;
  private static String directMemberToken;
  private static String inheritedMemberToken;
  private static String nonMemberToken;
  private static String botToken;

  @BeforeAll
  static void setup() throws Exception {
    initAuth();
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    table = createServiceDatabaseSchemaTable("persona_context_" + suffix);
    metric = createMetricWithAsset(suffix);

    User directMember = createUser("persona_direct_" + suffix);
    User inheritedMember = createUser("persona_inherited_" + suffix);
    User nonMember = createUser("persona_non_member_" + suffix);
    User bot = get("users/name/profiler-bot", User.class);

    persona =
        post(
            "personas",
            new CreatePersona()
                .withName("persona_context_" + suffix)
                .withDescription("Persona AI context integration test")
                .withUsers(List.of(directMember.getId())),
            Persona.class);

    post(
        "teams",
        new CreateTeam()
            .withName("persona_context_team_" + suffix)
            .withTeamType(CreateTeam.TeamType.GROUP)
            .withUsers(List.of(inheritedMember.getId()))
            .withDefaultPersona(persona.getId()),
        JsonNode.class);

    directMemberToken = tokenFor(directMember);
    inheritedMemberToken = tokenFor(inheritedMember);
    nonMemberToken = tokenFor(nonMember);
    botToken = tokenFor(bot);

    put(
        contextPath(),
        new PersonaContextDefinition()
            .withEnabled(true)
            .withCharacterBudget(400_000)
            .withCacheTtlMinutes(30),
        PersonaContextDefinition.class);
    post(contextPath() + "/rules", tableRule("Baseline tables"), PersonaContextDefinition.class);
    // Rules match their assets through search.
    QueuedSearchWrites.await();
  }

  @Test
  void preloadedRulesLeaveAnIndependentSearchRuleUnchanged() throws Exception {
    String suffix = shortId();
    Table preloaded = createServiceDatabaseSchemaTable("persona_preload_" + suffix);
    Persona owned =
        post("personas", new CreatePersona().withName("independent_" + suffix), Persona.class);
    String rulesPath = "personas/" + owned.getId() + "/aiContext/rules";
    try {
      addRule(rulesPath, scopedFqnRule("Search A", table.getFullyQualifiedName()));
      addRule(
          rulesPath,
          scopedFqnRule("Preload B", preloaded.getFullyQualifiedName())
              .withFilteredInSearch(false));
      Awaitility.await()
          .atMost(Duration.ofMinutes(1))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                HttpResponse<String> context =
                    getResponse(
                        "personas/" + owned.getId() + "/context?format=json&refresh=true",
                        authToken);
                assertThat(context.statusCode()).isEqualTo(200);
                assertThat(OBJECT_MAPPER.readTree(context.body()).path("rules").toString())
                    .contains(preloaded.getFullyQualifiedName());
              });
      awaitScopeIncludes(
          owned, Set.of(table.getFullyQualifiedName()), Set.of(preloaded.getFullyQualifiedName()));
    } finally {
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
    }
  }

  @Test
  void invalidSavedSearchScopesAreSkippedWhileContextRemainsAvailable() throws Exception {
    Table excluded = createServiceDatabaseSchemaTable("outside_scope_" + shortId());
    User member = createUser("legacy_scope_member_" + shortId());
    Persona owned =
        post(
            "personas",
            new CreatePersona()
                .withName("legacy_scope_" + shortId())
                .withUsers(List.of(member.getId())),
            Persona.class);
    String path = "personas/" + owned.getId();
    String memberToken = tokenFor(member);
    try {
      addRule(
          path + "/aiContext/rules", scopedFqnRule("Healthy scope", table.getFullyQualifiedName()));
      addRule(path + "/aiContext/rules", tableRule("Preloaded tables"));
      Persona stored = get(path + "?fields=contextDefinition", Persona.class);
      List<ContextRule> original = stored.getContextDefinition().getRules();
      PersonaRepository repository = (PersonaRepository) Entity.getEntityRepository(Entity.PERSONA);
      for (String filter : List.of("{", "{\"regexp\":{\"name\":\"[shop\"}}")) {
        List<ContextRule> rules = new ArrayList<>(original);
        rules.add(
            scopedFqnRule("Broken scope", table.getFullyQualifiedName()).withQueryFilter(filter));
        stored.getContextDefinition().setRules(rules);
        // Bypass write validation to reproduce a rule saved before validation existed.
        repository.storeEntity(stored, true);
        Awaitility.await()
            .atMost(Duration.ofMinutes(1))
            .untilAsserted(
                () -> {
                  HttpResponse<String> response =
                      getResponse(path + "/context?format=json&refresh=true", authToken);
                  assertThat(response.statusCode()).isEqualTo(200);
                  JsonNode context = OBJECT_MAPPER.readTree(response.body());
                  assertThat(context.path("rules").toString())
                      .contains(table.getFullyQualifiedName());
                  assertThat(context.path("searchScope").path("rules").findValuesAsText("ruleName"))
                      .containsExactly("Healthy scope");
                  JsonNode unscoped =
                      searchMetadataWithPersona(owned, memberToken, table, excluded, true);
                  assertThat(resultFqns(unscoped))
                      .containsExactlyInAnyOrder(
                          table.getFullyQualifiedName(), excluded.getFullyQualifiedName());
                  JsonNode scoped =
                      searchMetadataWithPersona(owned, memberToken, table, excluded, false);
                  assertThat(resultFqns(scoped)).containsExactly(table.getFullyQualifiedName());
                  assertThat(scoped.path("personaScopeApplied").asBoolean()).isTrue();
                });
        HttpResponse<String> markdown = getResponse(path + "/context", authToken);
        assertThat(markdown.statusCode()).isEqualTo(200);
        assertThat(markdown.body()).contains(table.getFullyQualifiedName());
        JsonNode mcp =
            executeMcp(
                McpTestUtils.createToolCallRequest(
                    "get_persona_context", Map.of("personaName", owned.getFullyQualifiedName())),
                authToken);
        assertThat(mcp.toString()).contains(table.getFullyQualifiedName());
      }
    } finally {
      deleteResponse(path + "?hardDelete=true", authToken);
      deleteResponse("users/" + member.getId() + "?hardDelete=true", authToken);
    }
  }

  @Test
  void userCountIncludesTeamMembersOnceWithoutChangingDirectAssignments() throws Exception {
    String suffix = shortId();
    User direct = createUser("persona_count_direct_" + suffix);
    User inherited = createUser("persona_count_inherited_" + suffix);
    Persona owned =
        post(
            "personas",
            new CreatePersona().withName("count_" + suffix).withUsers(List.of(direct.getId())),
            Persona.class);
    Team first =
        post(
            "teams",
            new CreateTeam()
                .withName("count_first_" + suffix)
                .withTeamType(CreateTeam.TeamType.GROUP)
                .withDefaultPersona(owned.getId())
                .withUsers(List.of(direct.getId(), inherited.getId())),
            Team.class);
    Team second =
        post(
            "teams",
            new CreateTeam()
                .withName("count_second_" + suffix)
                .withTeamType(CreateTeam.TeamType.GROUP)
                .withDefaultPersona(owned.getId())
                .withUsers(List.of(inherited.getId())),
            Team.class);
    try {
      Persona counted = get("personas/" + owned.getId() + "?fields=users,userCount", Persona.class);
      assertThat(counted.getUserCount()).isEqualTo(2);
      assertThat(counted.getUsers())
          .extracting(EntityReference::getId)
          .containsExactly(direct.getId());
      HttpResponse<String> list = getResponse("personas?fields=userCount&limit=1000", authToken);
      assertThat(OBJECT_MAPPER.readTree(list.body()).path("data"))
          .anySatisfy(
              row -> {
                assertThat(row.path("id").asText()).isEqualTo(owned.getId().toString());
                assertThat(row.path("userCount").asInt()).isEqualTo(2);
              });
      deleteResponse("users/" + inherited.getId(), authToken);
      assertThat(
              get("personas/" + owned.getId() + "?fields=userCount", Persona.class).getUserCount())
          .isEqualTo(1);
    } finally {
      deleteResponse("teams/" + first.getId() + "?hardDelete=true&recursive=true", authToken);
      deleteResponse("teams/" + second.getId() + "?hardDelete=true&recursive=true", authToken);
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
      deleteResponse("users/" + direct.getId() + "?hardDelete=true", authToken);
      deleteResponse("users/" + inherited.getId() + "?hardDelete=true", authToken);
    }
  }

  @Test
  void projectsMergedRulesAndKeepsTheAuthoredLimit() throws Exception {
    Persona owned =
        post(
            "personas",
            new CreatePersona().withName("projected_context_" + shortId()),
            Persona.class);
    String path = "personas/" + owned.getId();
    PersonaRepository repository = (PersonaRepository) Entity.getEntityRepository(Entity.PERSONA);
    List<ContextRule> rules =
        IntStream.rangeClosed(1, 51).mapToObj(index -> tableRule("Rule " + index)).toList();
    try {
      assertThatThrownBy(
              () ->
                  repository.patchProjectedContext(owned.getId(), settings(true).withRules(rules)))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("at most 50 rules");
      repository.patchProjectedContext(
          owned.getId(), settings(true).withRules(rules.subList(0, 30)));

      Persona stored = get(path + "?fields=contextDefinition", Persona.class);
      assertThat(stored.getContextDefinition().getRules()).hasSize(30);
      assertThat(
              get("personas/name/" + owned.getName() + "?fields=contextDefinition", Persona.class)
                  .getContextDefinition())
          .isEqualTo(stored.getContextDefinition());
      CreatePersona request =
          new CreatePersona()
              .withName(owned.getName())
              .withDescription("Updated through generic PUT")
              .withContextDefinition(stored.getContextDefinition());
      Persona updated = put("personas", request, Persona.class);
      assertThat(updated.getId()).isEqualTo(owned.getId());
      assertThat(updated.getDescription()).isEqualTo(request.getDescription());
      assertThat(updated.getContextDefinition()).isEqualTo(stored.getContextDefinition());

      patch(
          path,
          """
          [{"op":"replace","path":"/description","value":"Still editable"},
           {"op":"replace","path":"/contextDefinition/rules","value":%s}]
          """
              .formatted(
                  OBJECT_MAPPER.writeValueAsString(stored.getContextDefinition().getRules())));
      assertThatThrownBy(
              () ->
                  patch(
                      path,
                      """
                  [{"op":"replace","path":"/contextDefinition/rules/0/name","value":"Changed rule"}]
                  """))
          .hasMessageContaining("at most 25 rules");
      Persona afterPatch = get(path + "?fields=contextDefinition", Persona.class);
      assertThat(afterPatch.getDescription()).isEqualTo("Still editable");
      assertThat(afterPatch.getContextDefinition()).isEqualTo(stored.getContextDefinition());
      request.setName("authored_context_" + shortId());
      HttpResponse<String> authored = putResponse("personas", request, authToken);
      assertThat(authored.statusCode()).isEqualTo(400);
      assertThat(authored.body()).contains("at most 25 rules");
    } finally {
      deleteResponse(path + "?hardDelete=true", authToken);
    }
  }

  @Test
  void projectionRecordsAnUpdateEventForTheStoredVersion() throws Exception {
    Persona owned =
        post(
            "personas",
            new CreatePersona().withName("projected_context_event_" + shortId()),
            Persona.class);
    String path = "personas/" + owned.getId();
    var repository = (PersonaRepository) Entity.getEntityRepository(Entity.PERSONA);
    var definition = settings(true).withRules(List.of(tableRule("Projected tables")));
    long since = System.currentTimeMillis();
    try {
      var projected = repository.patchProjectedContext(owned.getId(), definition).entity();
      repository.patchProjectedContext(owned.getId(), projected.getContextDefinition());

      var events = get("events?entityUpdated=persona&timestamp=" + since, EventList.class);
      List<ChangeEvent> updates =
          events.getData().stream()
              .filter(event -> owned.getId().equals(event.getEntityId()))
              .toList();
      assertThat(updates)
          .singleElement()
          .satisfies(
              event -> {
                assertThat(event.getEventType()).isEqualTo(EventType.ENTITY_UPDATED);
                assertThat(event.getUserName()).isEqualTo(Entity.INGESTION_BOT_NAME);
                assertThat(event.getPreviousVersion()).isEqualTo(owned.getVersion());
                assertThat(event.getCurrentVersion()).isEqualTo(projected.getVersion());
              });
      assertThat(projected.getVersion()).isGreaterThan(owned.getVersion());
    } finally {
      deleteResponse(path + "?hardDelete=true", authToken);
    }
  }

  @Test
  void versionHistoryKeepsTheDefinitionBeforeARuleAndAPatchRestoresIt() throws Exception {
    Persona owned =
        post(
            "personas",
            new CreatePersona().withName("restored_context_" + shortId()),
            Persona.class);
    String path = "personas/" + owned.getId();
    String ruleName = "Restorable tables";
    try {
      put(path + "/aiContext", settings(true), PersonaContextDefinition.class);
      post(path + "/aiContext/rules", tableRule(ruleName), PersonaContextDefinition.class);

      List<JsonNode> snapshots = new ArrayList<>();
      for (JsonNode version : get(path + "/versions", JsonNode.class).get("versions")) {
        snapshots.add(OBJECT_MAPPER.readTree(version.asText()));
      }
      assertThat(snapshots).anyMatch(snapshot -> ruleNames(snapshot).contains(ruleName));
      ObjectNode beforeRule =
          (ObjectNode)
              snapshots.stream()
                  .filter(
                      snapshot ->
                          snapshot.has("contextDefinition")
                              && !ruleNames(snapshot).contains(ruleName))
                  .findFirst()
                  .orElseThrow()
                  .get("contextDefinition")
                  .deepCopy();
      beforeRule.remove(List.of("cacheState", "lastError", "lastGeneratedAt"));

      patch(
          path,
          OBJECT_MAPPER.writeValueAsString(
              List.of(Map.of("op", "add", "path", "/contextDefinition", "value", beforeRule))));

      assertThat(get(path + "/aiContext", PersonaContextDefinition.class).getRules())
          .noneMatch(rule -> ruleName.equals(rule.getName()));
    } finally {
      deleteResponse(path + "?hardDelete=true", authToken);
    }
  }

  private static List<String> ruleNames(JsonNode snapshot) {
    List<String> names = new ArrayList<>();
    snapshot
        .path("contextDefinition")
        .path("rules")
        .forEach(rule -> names.add(rule.path("name").asText()));
    return names;
  }

  @Test
  void genericPutCreatesAndUpdatesFilteredRulesBeforeRejectingInvalidChanges() throws Exception {
    ContextRule rule = scopedFqnRule("Search table", table.getFullyQualifiedName());
    CreatePersona request =
        new CreatePersona()
            .withName("persona_filtered_put_" + shortId())
            .withContextDefinition(
                new PersonaContextDefinition().withEnabled(true).withRules(List.of(rule)));
    Persona created = put("personas", request, Persona.class);
    try {
      assertThat(created.getContextDefinition().getRules()).hasSize(1);
      request.setDescription("Updated through generic PUT");
      Persona updated = put("personas", request, Persona.class);
      assertThat(updated.getId()).isEqualTo(created.getId());
      assertThat(updated.getDescription()).isEqualTo(request.getDescription());
      String savedFilter = rule.getQueryFilter();
      rule.setQueryFilter("{\"regexp\":{\"name.keyword\":\"[invalid\"}}");
      assertThat(putResponse("personas", request, authToken).statusCode()).isEqualTo(400);
      Persona persisted =
          get("personas/" + created.getId() + "?fields=contextDefinition", Persona.class);
      assertThat(persisted.getContextDefinition().getRules().getFirst().getQueryFilter())
          .isEqualTo(savedFilter);
    } finally {
      deleteResponse("personas/" + created.getId() + "?hardDelete=true", authToken);
    }
  }

  @Test
  void rejectsMissingBodiesAndInvalidFiltersBeforePersistingEitherMode() throws Exception {
    assertThat(postResponse(contextPath() + "/rules", null, authToken).statusCode()).isEqualTo(400);
    ContextRule storedRule =
        get(contextPath(), PersonaContextDefinition.class).getRules().getFirst();
    assertThat(
            putResponse(contextPath() + "/rules/" + storedRule.getId(), null, authToken)
                .statusCode())
        .isEqualTo(400);
    for (boolean scoped : List.of(true, false)) {
      ContextRule invalid =
          tableRule("Invalid_" + shortId())
              .withFilteredInSearch(scoped)
              .withQueryFilter("{\"regexp\":{\"databaseSchema.name.keyword\":\"[shop\"}}");
      assertThat(postResponse(contextPath() + "/rules", invalid, authToken).statusCode())
          .isEqualTo(400);
      invalid.setQueryFilter("not JSON");
      assertThat(postResponse(contextPath() + "/rules", invalid, authToken).statusCode())
          .isEqualTo(400);
      assertThat(
              putResponse(contextPath() + "/rules/" + storedRule.getId(), invalid, authToken)
                  .statusCode())
          .isEqualTo(400);
    }
  }

  @Test
  void cachedAdminContextCannotExposeDeniedAssetsThroughRestOrMcp() throws Exception {
    String suffix = shortId();
    Policy policy =
        post(
            "policies",
            new CreatePolicy()
                .withName("persona_deny_" + suffix)
                .withRules(
                    List.of(
                        new Rule()
                            .withName("DenyTables")
                            .withResources(List.of(Entity.TABLE))
                            .withOperations(List.of(MetadataOperation.VIEW_ALL))
                            .withEffect(Rule.Effect.DENY))),
            Policy.class);
    Role role =
        post(
            "roles",
            new CreateRole()
                .withName("persona_deny_" + suffix)
                .withPolicies(List.of(policy.getFullyQualifiedName())),
            Role.class);
    User denied =
        post(
            "users",
            new CreateUser()
                .withName("persona_denied_" + suffix)
                .withEmail("persona_denied_" + suffix + "@example.com")
                .withRoles(List.of(role.getId())),
            User.class);
    Persona owned =
        post(
            "personas",
            new CreatePersona()
                .withName("persona_denied_" + suffix)
                .withUsers(List.of(denied.getId())),
            Persona.class);
    String path = "personas/" + owned.getId() + "/context";
    try {
      addRule(
          "personas/" + owned.getId() + "/aiContext/rules",
          scopedFqnRule("Preloaded tables", table.getFullyQualifiedName())
              .withFilteredInSearch(false));
      String warmed = getResponse(path + "?refresh=true", authToken).body();
      assertThat(warmed).contains(table.getFullyQualifiedName());
      String deniedToken = tokenFor(denied);
      assertThat(getResponse("tables/" + table.getId(), deniedToken).statusCode()).isEqualTo(403);
      for (String format : List.of("json", "markdown")) {
        HttpResponse<String> response = getResponse(path + "?format=" + format, deniedToken);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain(table.getFullyQualifiedName());
      }
      JsonNode mcp =
          executeMcp(
              McpTestUtils.createToolCallRequest(
                  "get_persona_context", Map.of("personaName", owned.getFullyQualifiedName())),
              deniedToken);
      assertThat(mcp.toString()).doesNotContain(table.getFullyQualifiedName());
      assertThat(getResponse(path, authToken).body()).contains(table.getFullyQualifiedName());
    } finally {
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
      deleteResponse("users/" + denied.getId() + "?hardDelete=true", authToken);
      deleteResponse("roles/" + role.getId() + "?hardDelete=true", authToken);
      deleteResponse("policies/" + policy.getId() + "?hardDelete=true", authToken);
    }
  }

  @Test
  void metricKnowledgeRuleRendersAssetsFromTheBoundedRelationshipRepository() throws Exception {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Persona metricPersona =
        post(
            "personas",
            new CreatePersona()
                .withName("metric_persona_context_" + suffix)
                .withDescription("Metric asset persona context integration test"),
            Persona.class);
    String metricContextPath = "personas/" + metricPersona.getId() + "/aiContext";
    put(
        metricContextPath,
        new PersonaContextDefinition().withEnabled(true).withCharacterBudget(400_000),
        PersonaContextDefinition.class);
    ContextRule requested = metricRule("Revenue metric assets");
    PersonaContextDefinition created =
        post(metricContextPath + "/rules", requested, PersonaContextDefinition.class);
    ContextRule createdRule =
        created.getRules().stream()
            .filter(rule -> requested.getName().equals(rule.getName()))
            .findFirst()
            .orElseThrow();

    try {
      JsonNode document = post(metricContextPath + "/document:refresh", Map.of(), JsonNode.class);
      assertThat(document.path("markdown").asText())
          .contains(metric.getFullyQualifiedName())
          .contains("### Related Assets")
          .contains(table.getFullyQualifiedName());
    } finally {
      deleteResponse(metricContextPath + "/rules/" + createdRule.getId());
    }
  }

  @Test
  void ruleCrudPreviewDocumentCacheAndMcpRoundTrip() throws Exception {
    ContextRule requested = tableRule("CRUD tables");
    PersonaContextDefinition created =
        post(contextPath() + "/rules", requested, PersonaContextDefinition.class);
    ContextRule createdRule =
        created.getRules().stream()
            .filter(rule -> requested.getName().equals(rule.getName()))
            .findFirst()
            .orElseThrow();
    assertThat(createdRule.getId()).isNotNull();
    assertThat(createdRule.getSections())
        .contains(ContextSection.DESCRIPTION, ContextSection.JOINS, ContextSection.METRICS);

    JsonNode preview = post(contextPath() + "/rules/preview", requested, JsonNode.class);
    assertThat(preview.get("matchedCount").asInt()).isGreaterThanOrEqualTo(1);
    assertThat(preview.get("sampleNames").isArray()).isTrue();

    HttpResponse<String> duplicate =
        postResponse(contextPath() + "/rules", tableRule(" crud TABLES "), authToken);
    assertThat(duplicate.statusCode()).isEqualTo(400);

    ContextRule updatedRule = tableRule("Updated CRUD tables").withMaxAssets(2);
    PersonaContextDefinition updated =
        put(
            contextPath() + "/rules/" + createdRule.getId(),
            updatedRule,
            PersonaContextDefinition.class);
    assertThat(updated.getRules()).anyMatch(rule -> updatedRule.getName().equals(rule.getName()));

    HttpResponse<String> firstDocument = getResponse(contextPath() + "/document", authToken);
    HttpResponse<String> secondDocument = getResponse(contextPath() + "/document", authToken);
    assertThat(firstDocument.statusCode()).isEqualTo(200);
    assertThat(secondDocument.statusCode()).isEqualTo(200);
    assertThat(firstDocument.headers().firstValue("X-Cache")).isPresent();
    assertThat(secondDocument.headers().firstValue("X-Cache")).isPresent();
    assertThat(secondDocument.headers().firstValue("X-Cache").orElseThrow()).isIn("HIT", "BYPASS");
    JsonNode document = OBJECT_MAPPER.readTree(secondDocument.body());
    assertThat(document.get("markdown").asText()).contains(table.getFullyQualifiedName());

    HttpResponse<String> refreshed =
        postResponse(contextPath() + "/document:refresh", Map.of(), authToken);
    assertThat(refreshed.statusCode()).isEqualTo(200);
    assertThat(refreshed.headers().firstValue("X-Cache").orElseThrow()).isEqualTo("BYPASS");

    JsonNode mcp =
        executeMcp(
            McpTestUtils.createToolCallRequest(
                "get_persona_context",
                Map.of("personaName", persona.getFullyQualifiedName(), "format", "json")),
            directMemberToken);
    assertThat(mcp.path("result").path("isError").asBoolean(false)).isFalse();
    assertThat(mcp.toString()).contains(persona.getFullyQualifiedName());

    HttpResponse<String> deleted =
        deleteResponse(contextPath() + "/rules/" + createdRule.getId(), authToken);
    assertThat(deleted.statusCode()).isEqualTo(200);
  }

  @Test
  void searchScopedRuleIsServedAsASearchFilterInsteadOfBeingPreloaded() throws Exception {
    ContextRule requested = tableRule("Scoped tables").withFilteredInSearch(true);
    PersonaContextDefinition created =
        post(contextPath() + "/rules", requested, PersonaContextDefinition.class);
    ContextRule createdRule =
        created.getRules().stream()
            .filter(rule -> requested.getName().equals(rule.getName()))
            .findFirst()
            .orElseThrow();
    assertThat(createdRule.getFilteredInSearch()).isTrue();

    try {
      HttpResponse<String> response =
          getResponse(
              "personas/name/"
                  + persona.getFullyQualifiedName()
                  + "/context?format=json&refresh=true",
              authToken);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode context = OBJECT_MAPPER.readTree(response.body());

      JsonNode searchScope = context.get("searchScope");
      assertThat(searchScope).isNotNull();
      assertThat(searchScope.get("entityTypes").toString()).contains(Entity.TABLE);
      assertThat(searchScope.get("queryFilter").asText()).contains("entityType");
      assertThat(searchScope.get("rules").get(0).get("ruleName").asText())
          .isEqualTo(requested.getName());

      // The whole point of the mode: the rule selects the table for search without spending any of
      // the context budget preloading it.
      assertThat(context.get("rules").toString()).doesNotContain(requested.getName());
    } finally {
      deleteResponse(contextPath() + "/rules/" + createdRule.getId(), authToken);
    }
  }

  @Test
  void ruleCreatedWithoutTheFieldKeepsLegacyPreloading() throws Exception {
    ContextRule requested = tableRule("Legacy tables").withFilteredInSearch(null);
    PersonaContextDefinition created =
        post(contextPath() + "/rules", requested, PersonaContextDefinition.class);
    ContextRule createdRule = ruleNamed(created, requested.getName());
    assertThat(createdRule.getFilteredInSearch()).isNull();

    try {
      HttpResponse<String> response =
          getResponse(
              "personas/name/"
                  + persona.getFullyQualifiedName()
                  + "/context?format=json&refresh=true",
              authToken);
      assertThat(response.statusCode()).isEqualTo(200);
      JsonNode context = OBJECT_MAPPER.readTree(response.body());

      assertThat(context.path("searchScope").path("queryFilter").asText()).isBlank();
      assertThat(context.path("rules").toString()).contains(requested.getName());
    } finally {
      deleteResponse(contextPath() + "/rules/" + createdRule.getId(), authToken);
    }
  }

  /**
   * An update that omits {@code filteredInSearch} must not change the delivery mode. The endpoint
   * replaces the whole rule and the field has no schema default, so a null on the wire is both "I
   * omitted it" and "stored before the field existed" — resolving it the wrong way silently sends a
   * scoped rule back to preloading, which is invisible until the context document grows again.
   */
  @Test
  void updatingARuleWithoutTheFieldKeepsItsDeliveryMode() throws Exception {
    String suffix = shortId();
    Persona owned =
        post(
            "personas",
            new CreatePersona()
                .withName("persona_mode_" + suffix)
                .withDescription("filteredInSearch round-trip integration test"),
            Persona.class);
    String rulesPath = "personas/" + owned.getId() + "/aiContext/rules";

    try {
      ContextRule requested =
          scopedFqnRule("Round trip", table.getFullyQualifiedName()).withFilteredInSearch(true);
      PersonaContextDefinition created = post(rulesPath, requested, PersonaContextDefinition.class);
      ContextRule stored = ruleNamed(created, "Round trip");
      assertThat(stored.getFilteredInSearch()).isTrue();

      // A round-trip that drops the field must leave it scoped.
      PersonaContextDefinition afterOmitted =
          put(
              rulesPath + "/" + stored.getId(),
              requested.withFilteredInSearch(null),
              PersonaContextDefinition.class);
      assertThat(ruleNamed(afterOmitted, "Round trip").getFilteredInSearch())
          .as("omitting the field must not flip a scoped rule back to preloading")
          .isTrue();

      // An explicit false still wins — carrying the stored value must not make the field
      // unsettable.
      PersonaContextDefinition afterExplicit =
          put(
              rulesPath + "/" + stored.getId(),
              requested.withFilteredInSearch(false),
              PersonaContextDefinition.class);
      assertThat(ruleNamed(afterExplicit, "Round trip").getFilteredInSearch()).isFalse();

      // And once explicitly preloading, omitting the field keeps it preloading.
      PersonaContextDefinition afterOmittedAgain =
          put(
              rulesPath + "/" + stored.getId(),
              requested.withFilteredInSearch(null),
              PersonaContextDefinition.class);
      assertThat(ruleNamed(afterOmittedAgain, "Round trip").getFilteredInSearch()).isFalse();
    } finally {
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
    }
  }

  /**
   * The settings controls PUT only their own three fields, so a null prompt has to mean "leave it
   * alone" — otherwise flipping the Enabled toggle would silently delete the admin's instructions.
   */
  @Test
  void promptSurvivesASettingsOnlyUpdateAndClearsWhenBlank() throws Exception {
    Persona owned =
        post(
            "personas",
            new CreatePersona()
                .withName("persona_prompt_" + shortId())
                .withDescription("Persona prompt integration test"),
            Persona.class);
    String ownedContextPath = "personas/" + owned.getId() + "/aiContext";
    String documentPath = "personas/name/" + owned.getFullyQualifiedName() + "/context";
    String prompt = "You assist finance analysts with quarterly revenue questions.";

    try {
      PersonaContextDefinition written =
          put(
              ownedContextPath,
              settings(true).withPrompt("  " + prompt + "\n"),
              PersonaContextDefinition.class);
      assertThat(written.getPrompt()).isEqualTo(prompt);

      PersonaContextDefinition afterSettingsOnly =
          put(ownedContextPath, settings(true), PersonaContextDefinition.class);
      assertThat(afterSettingsOnly.getPrompt()).isEqualTo(prompt);

      JsonNode structured =
          OBJECT_MAPPER.readTree(
              getResponse(documentPath + "?format=json&refresh=true", authToken).body());
      assertThat(structured.path("prompt").asText()).isEqualTo(prompt);
      // Consumers read the markdown as reference data, never as instructions.
      assertThat(getResponse(documentPath + "?refresh=true", authToken).body())
          .doesNotContain(prompt);

      // MCP clients get the prompt on part 1 under its own key, outside the paged document.
      JsonNode toolResult =
          executeMcp(
                  McpTestUtils.createToolCallRequest(
                      "get_persona_context", Map.of("personaName", owned.getFullyQualifiedName())),
                  authToken)
              .path("result");
      JsonNode page =
          OBJECT_MAPPER.readTree(toolResult.path("content").get(0).path("text").asText());
      assertThat(page.path("instructions").asText()).isEqualTo(prompt);
      assertThat(page.path("content").asText()).doesNotContain(prompt);

      put(ownedContextPath, settings(false), PersonaContextDefinition.class);
      PersonaContextDefinition storedDisabled =
          get(ownedContextPath, PersonaContextDefinition.class);
      assertThat(storedDisabled.getEnabled()).isFalse();
      assertThat(storedDisabled.getPrompt()).isEqualTo(prompt);
      JsonNode disabled =
          OBJECT_MAPPER.readTree(
              getResponse(documentPath + "?format=json&refresh=true", authToken).body());
      assertThat(disabled.hasNonNull("prompt")).isFalse();

      PersonaContextDefinition cleared =
          put(ownedContextPath, settings(true).withPrompt(""), PersonaContextDefinition.class);
      assertThat(cleared.getPrompt()).isNull();
    } finally {
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
    }
  }

  private static PersonaContextDefinition settings(boolean enabled) {
    return new PersonaContextDefinition()
        .withEnabled(enabled)
        .withCharacterBudget(400_000)
        .withCacheTtlMinutes(30);
  }

  private static ContextRule ruleNamed(PersonaContextDefinition definition, String name) {
    return definition.getRules().stream()
        .filter(rule -> name.equals(rule.getName()))
        .findFirst()
        .orElseThrow();
  }

  /**
   * The unit test pins the shape of the union — `minimum_should_match: 1` over one clause per rule.
   * Shape is not behaviour: a filter can be structurally OR-shaped and still not return both sets if
   * the nesting is subtly wrong, and only a real search engine can tell the difference. This drives
   * the composed filter through Elasticsearch and asserts the selected asset set is A u B. Knowledge
   * types deliberately pass through a scoped asset filter, so they are not part of this assertion.
   *
   * <p>Uses its own persona rather than the shared one: methods in this module run concurrently, so
   * a sibling test adding or removing a scoped rule would change the scope under this assertion.
   */
  @Test
  void twoScopedRulesSelectTheUnionOfBothWhenTheFilterIsActuallySearched() throws Exception {
    String suffix = shortId();
    Table other = createServiceDatabaseSchemaTable("persona_union_" + suffix);
    Table excluded = createServiceDatabaseSchemaTable("persona_excluded_" + suffix);
    Persona owned =
        post(
            "personas",
            new CreatePersona()
                .withName("persona_union_" + suffix)
                .withDescription("Union-of-scoped-rules integration test"),
            Persona.class);
    String rulesPath = "personas/" + owned.getId() + "/aiContext/rules";

    try {
      addRule(rulesPath, scopedFqnRule("Union first", table.getFullyQualifiedName()));
      // One rule: only its own table is in scope. This is the baseline the second rule widens.
      awaitScopeIncludes(
          owned,
          Set.of(table.getFullyQualifiedName()),
          Set.of(other.getFullyQualifiedName(), excluded.getFullyQualifiedName()));

      addRule(rulesPath, scopedFqnRule("Union second", other.getFullyQualifiedName()));
      // Two rules: both tables. An intersection would be empty here, since no table carries both
      // FQNs — so an empty or single-entry result means the clauses are being AND-ed.
      awaitScopeIncludes(
          owned,
          Set.of(table.getFullyQualifiedName(), other.getFullyQualifiedName()),
          Set.of(excluded.getFullyQualifiedName()));
    } finally {
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
    }
  }

  @Test
  void mcpSearchAppliesPersonaScopeByDefaultAndCanExplicitlyBypassIt() throws Exception {
    String suffix = shortId();
    Table selected = createServiceDatabaseSchemaTable("persona_mcp_selected_" + suffix);
    Table excluded = createServiceDatabaseSchemaTable("persona_mcp_excluded_" + suffix);
    User member = createUser("persona_mcp_member_" + suffix);
    Persona owned =
        post(
            "personas",
            new CreatePersona()
                .withName("persona_mcp_" + suffix)
                .withDescription("MCP persona search scope integration test")
                .withUsers(List.of(member.getId())),
            Persona.class);
    String contextPath = "personas/" + owned.getId() + "/aiContext";
    String token = tokenFor(member);

    try {
      put(
          contextPath,
          new PersonaContextDefinition().withEnabled(true),
          PersonaContextDefinition.class);
      post(
          contextPath + "/rules",
          scopedFqnRule("MCP scope", selected.getFullyQualifiedName()),
          PersonaContextDefinition.class);

      Awaitility.await("MCP search consumes the active persona scope")
          .atMost(Duration.ofSeconds(60))
          .pollDelay(Duration.ofSeconds(1))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> {
                JsonNode scoped =
                    searchMetadataWithPersona(owned, token, selected, excluded, false);
                assertThat(resultFqns(scoped)).containsExactly(selected.getFullyQualifiedName());
                assertThat(scoped.path("personaScopeApplied").asBoolean()).isTrue();

                JsonNode unscoped =
                    searchMetadataWithPersona(owned, token, selected, excluded, true);
                assertThat(resultFqns(unscoped))
                    .containsExactlyInAnyOrder(
                        selected.getFullyQualifiedName(), excluded.getFullyQualifiedName());
                assertThat(unscoped.has("personaScopeApplied")).isFalse();
              });
    } finally {
      deleteResponse("personas/" + owned.getId() + "?hardDelete=true", authToken);
    }
  }

  private JsonNode searchMetadataWithPersona(
      Persona activePersona, String token, Table first, Table second, boolean ignoreScope)
      throws Exception {
    String queryFilter =
        OBJECT_MAPPER.writeValueAsString(
            Map.of(
                "bool",
                Map.of(
                    "filter",
                    List.of(
                        Map.of("term", Map.of("entityType", Entity.TABLE)),
                        Map.of(
                            "terms",
                            Map.of(
                                "fullyQualifiedName",
                                List.of(
                                    first.getFullyQualifiedName(),
                                    second.getFullyQualifiedName())))))));
    Map<String, Object> arguments =
        Map.of(
            "query",
            "*",
            "entityType",
            Entity.TABLE,
            "queryFilter",
            queryFilter,
            "size",
            10,
            "ignorePersonaScope",
            ignoreScope);
    JsonNode response =
        executeMcp(
            McpTestUtils.createToolCallRequest("search_metadata", arguments),
            token,
            activePersona.getFullyQualifiedName());
    JsonNode toolResult = response.path("result");
    assertThat(toolResult.path("isError").asBoolean(false)).isFalse();
    return OBJECT_MAPPER.readTree(toolResult.path("content").get(0).path("text").asText());
  }

  private static Set<String> resultFqns(JsonNode response) {
    Set<String> fqns = new HashSet<>();
    response
        .path("results")
        .forEach(result -> fqns.add(result.path("fullyQualifiedName").asText()));
    return fqns;
  }

  /** Polls until the served scope includes selected assets and excludes unscoped assets. */
  private static void awaitScopeIncludes(
      Persona owner, Set<String> selectedAssets, Set<String> excludedAssets) {
    Awaitility.await("persona search scope selects " + selectedAssets)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ofSeconds(1))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> {
              Set<String> results = searchWithPersonaScope(owner);
              assertThat(results).containsAll(selectedAssets);
              assertThat(results).doesNotContainAnyElementsOf(excludedAssets);
            });
  }

  /** Runs the persona's own compiled scope through search and returns the FQNs it selects. */
  private static Set<String> searchWithPersonaScope(Persona owner) throws Exception {
    HttpResponse<String> context =
        getResponse("personas/" + owner.getId() + "/context?format=json&refresh=true", authToken);
    assertThat(context.statusCode()).isEqualTo(200);
    String queryFilter =
        OBJECT_MAPPER.readTree(context.body()).path("searchScope").path("queryFilter").asText();
    assertThat(queryFilter).as("a scoped rule must produce a filter").isNotEmpty();

    HttpResponse<String> hits =
        getResponse(
            "search/query?q=*&index=all&size=50&track_total_hits=true&query_filter="
                + URLEncoder.encode(queryFilter, StandardCharsets.UTF_8),
            authToken);
    assertThat(hits.statusCode()).isEqualTo(200);
    Set<String> fqns = new HashSet<>();
    OBJECT_MAPPER
        .readTree(hits.body())
        .path("hits")
        .path("hits")
        .forEach(hit -> fqns.add(hit.path("_source").path("fullyQualifiedName").asText()));
    return fqns;
  }

  private static void addRule(String rulesPath, ContextRule rule) throws Exception {
    post(rulesPath, rule, PersonaContextDefinition.class);
  }

  private static ContextRule scopedFqnRule(String name, String fqn) {
    return new ContextRule()
        .withName(name)
        .withEntityType(Entity.TABLE)
        .withQueryFilter("{\"query\":{\"term\":{\"fullyQualifiedName\":\"" + fqn + "\"}}}")
        .withSections(Set.of())
        .withMaxAssets(10)
        .withEnabled(true)
        .withFilteredInSearch(true);
  }

  private static String shortId() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  @Test
  void enforcesMemberInheritedBotAdminAndRefreshAuthorization() throws Exception {
    String personaContextPath =
        "personas/name/" + persona.getFullyQualifiedName() + "/context?format=json";
    assertThat(getResponse(personaContextPath, directMemberToken).statusCode()).isEqualTo(200);
    assertThat(getResponse(personaContextPath, inheritedMemberToken).statusCode()).isEqualTo(200);
    assertThat(getResponse(personaContextPath, nonMemberToken).statusCode()).isEqualTo(403);
    // The rule definitions are readable by anyone who can view the persona; only the materialized
    // document — which searches without an RBAC filter — stays admin-only.
    assertThat(getResponse(contextPath(), directMemberToken).statusCode()).isEqualTo(200);
    assertThat(getResponse(contextPath() + "/document", directMemberToken).statusCode())
        .isEqualTo(403);
    assertThat(getResponse(personaContextPath + "&refresh=true", directMemberToken).statusCode())
        .isEqualTo(403);
    assertThat(getResponse(personaContextPath + "&refresh=true", botToken).statusCode())
        .isEqualTo(200);

    JsonNode deniedMcp =
        executeMcp(
            McpTestUtils.createToolCallRequest(
                "get_persona_context", Map.of("personaName", persona.getFullyQualifiedName())),
            nonMemberToken);
    assertThat(deniedMcp.toString()).contains("not assigned to persona");
  }

  @Test
  void aiContextRulesAreReadableByAnyUserButEditableOnlyByAdmins() throws Exception {
    HttpResponse<String> read = getResponse(contextPath(), nonMemberToken);
    assertThat(read.statusCode()).isEqualTo(200);
    JsonNode definition = OBJECT_MAPPER.readTree(read.body());
    assertThat(definition.get("rules").isArray()).isTrue();
    assertThat(definition.get("rules")).isNotEmpty();
    // The rules are the whole payload for a non-admin: cache diagnostics describe a materialization
    // they are not allowed to trigger or read.
    assertThat(definition.hasNonNull("cacheState")).isFalse();
    assertThat(definition.hasNonNull("lastError")).isFalse();
    assertThat(definition.hasNonNull("lastGeneratedAt")).isFalse();
    assertThat(definition.get("rules"))
        .allSatisfy(rule -> assertThat(rule.get("matchedCount")).isNull());

    ContextRule rule = tableRule("Non admin write attempt");
    assertThat(putResponse(contextPath(), definition, nonMemberToken).statusCode()).isEqualTo(403);
    assertThat(postResponse(contextPath() + "/rules", rule, nonMemberToken).statusCode())
        .isEqualTo(403);
    assertThat(
            putResponse(contextPath() + "/rules/" + UUID.randomUUID(), rule, nonMemberToken)
                .statusCode())
        .isEqualTo(403);
    assertThat(
            deleteResponse(contextPath() + "/rules/" + UUID.randomUUID(), nonMemberToken)
                .statusCode())
        .isEqualTo(403);

    // Preview and document run the rule searches with no RBAC filter, so they can surface entities
    // the caller cannot view. They stay admin-only even though the rules themselves are public.
    assertThat(postResponse(contextPath() + "/rules/preview", rule, nonMemberToken).statusCode())
        .isEqualTo(403);
    assertThat(getResponse(contextPath() + "/document", nonMemberToken).statusCode())
        .isEqualTo(403);
    assertThat(
            postResponse(contextPath() + "/document:refresh", Map.of(), nonMemberToken)
                .statusCode())
        .isEqualTo(403);

    // Materializing populates the cache, so the admin view of the same endpoint carries the
    // diagnostics the non-admin view withheld. Polled because a sibling test may invalidate the
    // shared persona's cache between the two calls.
    assertThat(getResponse(contextPath() + "/document", authToken).statusCode()).isEqualTo(200);
    Awaitility.await("admin sees the cache diagnostics")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () ->
                assertThat(
                        OBJECT_MAPPER
                            .readTree(getResponse(contextPath(), authToken).body())
                            .hasNonNull("cacheState"))
                    .isTrue());
  }

  @Test
  void aiContextStatusListsCachedStateForEveryPersonaAndIsAdminOnly() throws Exception {
    String statusPath = "personas/aiContext/status?limit=1000";
    assertThat(getResponse(statusPath, nonMemberToken).statusCode()).isEqualTo(403);

    // Polled for the same reason as above: a sibling test may invalidate the shared cache.
    Awaitility.await("status reports the compiled document")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(
            () -> {
              assertThat(getResponse(contextPath() + "/document", authToken).statusCode())
                  .isEqualTo(200);
              HttpResponse<String> response = getResponse(statusPath, authToken);
              assertThat(response.statusCode()).isEqualTo(200);
              JsonNode status =
                  statusOf(OBJECT_MAPPER.readTree(response.body()).path("data"), persona);
              assertThat(status.path("cacheState").asText()).isEqualTo("FRESH");
              assertThat(status.path("tokensEst").asInt()).isPositive();
              assertThat(status.hasNonNull("lastGeneratedAt")).isTrue();
            });
  }

  private static JsonNode statusOf(JsonNode statuses, Persona target) {
    for (JsonNode status : statuses) {
      if (target.getId().toString().equals(status.path("personaId").asText())) {
        return status;
      }
    }
    throw new AssertionError("No AI context status for persona " + target.getName());
  }

  @Test
  void aiContextStatusPagesWithTheSameCursorAsThePersonaList() {
    // The two lists are read one after the other, and a sibling test in the parallel lane may
    // create or delete a persona in between; compare them again until both reads see one state.
    Awaitility.await("status pages like the persona list")
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofSeconds(1))
        .untilAsserted(this::assertStatusPagesLikeThePersonaList);
  }

  private void assertStatusPagesLikeThePersonaList() throws Exception {
    JsonNode statusPage =
        OBJECT_MAPPER.readTree(getResponse("personas/aiContext/status?limit=1", authToken).body());
    JsonNode personaPage =
        OBJECT_MAPPER.readTree(getResponse("personas?limit=1", authToken).body());
    assertThat(statusPage.path("data")).hasSize(1);
    assertThat(personaPage.path("data")).hasSize(1);
    assertThat(statusPage.path("data").get(0).path("personaId").asText())
        .isEqualTo(personaPage.path("data").get(0).path("id").asText());
    assertThat(statusPage.path("paging").path("total").asInt())
        .isEqualTo(personaPage.path("paging").path("total").asInt());

    String rawAfter = statusPage.path("paging").path("after").asText();
    assertThat(rawAfter).isNotEmpty().isEqualTo(personaPage.path("paging").path("after").asText());
    String after = URLEncoder.encode(rawAfter, StandardCharsets.UTF_8);
    JsonNode nextStatus =
        OBJECT_MAPPER.readTree(
            getResponse("personas/aiContext/status?limit=1&after=" + after, authToken).body());
    JsonNode nextPersona =
        OBJECT_MAPPER.readTree(getResponse("personas?limit=1&after=" + after, authToken).body());
    assertThat(nextStatus.path("data")).hasSize(1);
    assertThat(nextPersona.path("data")).hasSize(1);
    assertThat(nextStatus.path("data").get(0).path("personaId").asText())
        .isEqualTo(nextPersona.path("data").get(0).path("id").asText());
  }

  private JsonNode executeMcp(Map<String, Object> requestBody, String token) throws Exception {
    return executeMcp(requestBody, token, null);
  }

  private JsonNode executeMcp(Map<String, Object> requestBody, String token, String activePersona)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(getMcpUrl("/mcp")))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("Authorization", token)
            .POST(
                HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(requestBody)))
            .timeout(Duration.ofSeconds(30));
    if (activePersona != null) {
      request.header(ACTIVE_PERSONA_HEADER, activePersona);
    }
    HttpResponse<String> response =
        HTTP_CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    return OBJECT_MAPPER.readTree(extractJsonFromResponse(response.body()));
  }

  private static User createUser(String name) throws Exception {
    return post(
        "users", new CreateUser().withName(name).withEmail(name + "@example.com"), User.class);
  }

  private static Metric createMetricWithAsset(String suffix) throws Exception {
    Metric created =
        post(
            "metrics",
            new CreateMetric()
                .withName("persona_context_metric_" + suffix)
                .withDescription("Revenue metric used by persona context"),
            Metric.class);
    put(
        "metrics/" + created.getName() + "/assets/add",
        new BulkAssets()
            .withAssets(
                List.of(new EntityReference().withId(table.getId()).withType(Entity.TABLE))),
        BulkOperationResult.class);
    return created;
  }

  private static String tokenFor(User user) {
    return "Bearer "
        + JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3_600);
  }

  private static ContextRule tableRule(String name) {
    return new ContextRule()
        .withName(name)
        .withEntityType(Entity.TABLE)
        .withQueryFilter(
            "{\"query\":{\"term\":{\"fullyQualifiedName\":\""
                + table.getFullyQualifiedName()
                + "\"}}}")
        .withSections(Set.of())
        .withMaxAssets(1)
        .withEnabled(true)
        .withFilteredInSearch(false);
  }

  private static ContextRule metricRule(String name) {
    return new ContextRule()
        .withName(name)
        .withEntityType(Entity.METRIC)
        .withQueryFilter(
            "{\"query\":{\"term\":{\"fullyQualifiedName\":\""
                + metric.getFullyQualifiedName()
                + "\"}}}")
        .withSections(Set.of(ContextSection.RELATED_ASSETS))
        .withMaxAssets(1)
        .withEnabled(true);
  }

  private static String contextPath() {
    return "personas/" + persona.getId() + "/aiContext";
  }
}

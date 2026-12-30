package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.service.Entity;

/**
 * The properties of a glossary term answer to the same rules through MCP as through REST: a change
 * to a definition or a value needs its own operation, and a reference value the caller may not view
 * is neither shown nor overwritten.
 */
@Execution(ExecutionMode.CONCURRENT)
class McpGlossaryPropertiesIT extends McpTestBase {
  private static final String STEWARD = "steward";
  private static final String TIER = "tier";

  private static String suffix;
  private static String glossaryFqn;

  private record Caller(JsonNode user, String token) {}

  @BeforeAll
  static void setup() throws Exception {
    initAuth();
    suffix = UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> steward =
        Map.of(
            "name",
            STEWARD,
            "datatype",
            "entityReference",
            "entityTypes",
            List.of(Entity.TEAM),
            "multiValued",
            true);
    glossaryFqn =
        post(
                "glossaries",
                Map.of(
                    "name",
                    "mcp_props_" + suffix,
                    "description",
                    "Glossary for MCP property tests",
                    "propertyDefinitions",
                    List.of(steward)),
                JsonNode.class)
            .get("fullyQualifiedName")
            .asText();
  }

  @Test
  void patchEntity_refusesADefinitionDeleteThatADenyOfDeletePropertyRefuses() throws Exception {
    Caller denied =
        caller(
            "nodelete",
            rule("allow", "allow", List.of("ViewAll", "EditAll"), "All"),
            rule("nodelete", "deny", List.of("DeleteProperty"), Entity.GLOSSARY_TERM));
    JsonNode term =
        term(
            "Guarded",
            List.of(Map.of("name", TIER, "datatype", "string")),
            Map.of(TIER, List.of("Gold")));
    String guardedDelete =
        OBJECT_MAPPER.writeValueAsString(
            List.of(
                Map.of("op", "test", "path", "/propertyValues/tier/0", "value", "Gold"),
                Map.of("op", "remove", "path", "/propertyDefinitions/0")));

    // The description edit is the barrier: this caller can patch the term, so the refusal below
    // is the check on the definition.
    assertThat(isError(patchTerm(term, describe("edited"), denied))).isFalse();

    assertThat(isError(patchTerm(term, guardedDelete, denied))).isTrue();
    assertThat(stored(term).path("propertyDefinitions").size()).isEqualTo(1);
  }

  @Test
  void patchEntity_writesTheValuesAsTheCallerWasShownThem() throws Exception {
    Caller hider = callerHidingUnownedTeams("writer");
    String hidden = team("mcp_hidden_w", null);
    String shown = team("mcp_shown_w", hider.user());
    JsonNode term = term("Written", List.of(), Map.of(STEWARD, List.of(hidden, shown)));
    String removeFirst =
        OBJECT_MAPPER.writeValueAsString(
            List.of(Map.of("op", "remove", "path", "/propertyValues/steward/0")));

    JsonNode response = patchTerm(term, removeFirst, hider);

    assertThat(isError(response)).isFalse();
    assertThat(response.toString()).doesNotContain(hidden);
    assertThat(stewards(term)).containsExactly(hidden);
  }

  @Test
  void getEntityDetails_hidesTheReferenceValuesTheCallerMayNotView() throws Exception {
    Caller hider = callerHidingUnownedTeams("reader");
    String hidden = team("mcp_hidden_r", null);
    String shown = team("mcp_shown_r", hider.user());
    JsonNode term = term("Read", List.of(), Map.of(STEWARD, List.of(hidden, shown)));

    JsonNode response =
        executeMcpRequest(
            McpTestUtils.createGetEntityToolCall(
                Entity.GLOSSARY_TERM, term.get("fullyQualifiedName").asText()),
            hider.token());

    assertThat(isError(response)).isFalse();
    assertThat(response.toString()).contains(shown).doesNotContain(hidden);
  }

  @Test
  void createEntity_needsCreatePropertyToDeclareADefinition() throws Exception {
    Caller creator = caller("creator", rule("allow", "allow", List.of("ViewAll", "Create"), "All"));
    String declaring = "Declaring_" + suffix;

    assertThat(isError(createTerm("Plain_" + suffix, List.of(), creator))).isFalse();

    JsonNode refused =
        createTerm(declaring, List.of(Map.of("name", TIER, "datatype", "string")), creator);
    assertThat(isError(refused)).isTrue();
    assertThat(
            getResponse("glossaryTerms/name/" + glossaryFqn + "." + declaring, authToken)
                .statusCode())
        .isEqualTo(404);
  }

  private JsonNode createTerm(String name, List<Map<String, String>> definitions, Caller caller)
      throws Exception {
    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("glossary", Map.of("type", Entity.GLOSSARY, "fullyQualifiedName", glossaryFqn));
    if (!definitions.isEmpty()) {
      attributes.put("propertyDefinitions", definitions);
    }
    Map<String, Object> arguments =
        Map.of(
            "entityType",
            Entity.GLOSSARY_TERM,
            "name",
            name,
            "description",
            "Created through MCP",
            "attributes",
            attributes);
    return executeMcpRequest(
        McpTestUtils.createToolCallRequest("create_entity", arguments), caller.token());
  }

  private JsonNode patchTerm(JsonNode term, String patch, Caller caller) throws Exception {
    return executeMcpRequest(
        McpTestUtils.createPatchEntityToolCall(
            Entity.GLOSSARY_TERM, term.get("fullyQualifiedName").asText(), patch),
        caller.token());
  }

  private static String describe(String description) throws Exception {
    return OBJECT_MAPPER.writeValueAsString(
        List.of(Map.of("op", "add", "path", "/description", "value", description)));
  }

  private static boolean isError(JsonNode response) {
    return response.has("error") || response.path("result").path("isError").asBoolean(false);
  }

  private static JsonNode stored(JsonNode term) throws Exception {
    return get(
        "glossaryTerms/" + term.get("id").asText() + "?fields=propertyDefinitions,propertyValues",
        JsonNode.class);
  }

  private static List<String> stewards(JsonNode term) throws Exception {
    List<String> ids = new ArrayList<>();
    stored(term).path("propertyValues").path(STEWARD).forEach(id -> ids.add(id.asText()));
    return ids;
  }

  private static JsonNode term(
      String name, List<Map<String, String>> definitions, Map<String, List<String>> values)
      throws Exception {
    return post(
        "glossaryTerms",
        Map.of(
            "name",
            name + "_" + suffix,
            "glossary",
            glossaryFqn,
            "description",
            "Term for MCP property tests",
            "propertyDefinitions",
            definitions,
            "propertyValues",
            values),
        JsonNode.class);
  }

  /** The id of a new team, owned by {@code owner} when one is given. */
  private static String team(String name, JsonNode owner) throws Exception {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("name", name + "_" + suffix);
    request.put("teamType", "Group");
    if (owner != null) {
      request.put("owners", List.of(Map.of("id", owner.get("id").asText(), "type", Entity.USER)));
    }
    return post("teams", request, JsonNode.class).get("id").asText();
  }

  /** May set the values of a term, and views only the teams it owns. */
  private static Caller callerHidingUnownedTeams(String label) throws Exception {
    Map<String, Object> hideUnownedTeams =
        new LinkedHashMap<>(rule("hide", "deny", List.of("ViewAll"), Entity.TEAM));
    hideUnownedTeams.put("condition", "!isOwner()");
    return caller(
        label,
        hideUnownedTeams,
        rule("values", "allow", List.of("EditPropertyValues"), Entity.GLOSSARY_TERM));
  }

  @SafeVarargs
  private static Caller caller(String label, Map<String, Object>... rules) throws Exception {
    String name = "mcp_props_" + label + "_" + suffix;
    JsonNode policy =
        post("policies", Map.of("name", name, "rules", List.of(rules)), JsonNode.class);
    JsonNode role =
        post(
            "roles",
            Map.of("name", name, "policies", List.of(policy.get("fullyQualifiedName").asText())),
            JsonNode.class);
    JsonNode user =
        post(
            "users",
            Map.of(
                "name",
                name,
                "email",
                name + "@test.openmetadata.org",
                "roles",
                List.of(role.get("id").asText())),
            JsonNode.class);
    return new Caller(user, "Bearer " + tokenFor(name));
  }

  private static Map<String, Object> rule(
      String name, String effect, List<String> operations, String resource) {
    return Map.of(
        "name", name, "effect", effect, "operations", operations, "resources", List.of(resource));
  }
}

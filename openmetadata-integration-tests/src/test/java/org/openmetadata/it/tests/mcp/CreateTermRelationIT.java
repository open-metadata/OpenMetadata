package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.GlossaryTestFactory;

/**
 * Real MCP dispatch, JWT/RBAC, persistence; run with RDF disabled. Status fixtures
 * use the bootstrap's existing automatic-workflow exclusion so persistence assertions are stable.
 */
@Execution(ExecutionMode.SAME_THREAD)
class CreateTermRelationIT extends McpTestBase {
  private static final List<String> ROOTS = new ArrayList<>();
  private static final String SUFFIX = UUID.randomUUID().toString().substring(0, 8);
  private static String editorToken;
  private static JsonNode glossary;
  private static JsonNode restrictedGlossary;
  private static JsonNode source;
  private static JsonNode target;
  private static JsonNode restrictedTerm;

  @BeforeAll
  static void setup() throws Exception {
    initAuth();
    final String name = "relation_editor_" + SUFFIX;
    editorToken = userWithOperations(name, List.of("ViewAll", "EditAll"));
    createGlossaries();
    source = term(glossary, "Source");
    target = term(glossary, "Target");
    restrictedTerm = term(restrictedGlossary, "Private");
  }

  private static String userWithOperations(final String name, final List<String> operations)
      throws Exception {
    final JsonNode policy =
        create(
            "policies",
            Map.of(
                "name",
                name,
                "rules",
                List.of(
                    Map.of(
                        "name",
                        "AllowTermOperations",
                        "effect",
                        "allow",
                        "resources",
                        List.of("glossaryTerm"),
                        "operations",
                        operations),
                    Map.of(
                        "name",
                        "DenyRestrictedOntology",
                        "effect",
                        "deny",
                        "resources",
                        List.of("glossary", "glossaryTerm"),
                        "operations",
                        List.of("All"),
                        "condition",
                        "matchAnyTag('PII.Sensitive')"))));
    final JsonNode role =
        create(
            "roles",
            Map.of("name", name, "policies", List.of(policy.path("fullyQualifiedName").asText())));
    create(
        "users",
        Map.of(
            "name",
            name,
            "email",
            name + "@test.openmetadata.org",
            "roles",
            List.of(role.path("id").asText())));
    return "Bearer " + tokenFor(name);
  }

  private static void createGlossaries() throws Exception {
    glossary =
        create(
            "glossaries",
            Map.of(
                "name",
                GlossaryTestFactory.STATUS_TEST_GLOSSARY_PREFIX + "__mcp_ontology_" + SUFFIX,
                "description",
                "Disposable MCP integration glossary"));
    restrictedGlossary =
        create(
            "glossaries",
            Map.of(
                "name",
                GlossaryTestFactory.STATUS_TEST_GLOSSARY_PREFIX
                    + "__mcp_private_ontology_"
                    + SUFFIX,
                "description",
                "Disposable restricted MCP integration glossary",
                "tags",
                List.of(
                    Map.of(
                        "tagFQN",
                        "PII.Sensitive",
                        "source",
                        "Classification",
                        "labelType",
                        "Manual",
                        "state",
                        "Confirmed"))));
  }

  @AfterAll
  static void cleanup() throws Exception {
    Collections.reverse(ROOTS);
    for (final String root : ROOTS) {
      assertThat(deleteResponse(root + "?hardDelete=true&recursive=true").statusCode())
          .as(root)
          .isBetween(200, 299);
    }
  }

  @Test
  void permittedNonAdministratorCreatesAnAiSuggestedTypedRelation() throws Exception {
    final JsonNode from = term(glossary, "AllowedFrom");
    final JsonNode result = call("create_term_relation", relation(from, target), editorToken);
    assertThat(result.path("_operation").asText()).isEqualTo("updated");
    assertThat(result.has("relatedTerms")).isFalse();
    final JsonNode edges = relations(from);
    assertThat(edges).hasSize(1);
    assertThat(edges.get(0).at("/term/id").asText()).isEqualTo(target.path("id").asText());
    assertThat(edges.get(0).path("provenance").asText()).isEqualTo("AiSuggested");
    assertThat(edges.get(0).path("status").asText()).isEqualTo("Unprocessed");
    assertThat(edges.get(0).path("createdBy").asText()).isEqualTo("relation_editor_" + SUFFIX);
    call("create_term_relation", relation(from, target), editorToken);
    assertThat(relations(from)).hasSize(1);
  }

  private static JsonNode relations(final JsonNode term) throws Exception {
    return get("glossaryTerms/" + term.path("id").asText() + "?fields=relatedTerms", JsonNode.class)
        .path("relatedTerms");
  }

  @Test
  void viewAloneCannotEditTheSource() throws Exception {
    final String viewer = userWithOperations("relation_viewer_" + SUFFIX, List.of("ViewAll"));
    assertError("create_term_relation", relation(source, target), viewer, 403);
    assertThat(relations(source).size()).isZero();
  }

  @Test
  void narrowerIsVisibleAsBroaderOnTheOtherTerm() throws Exception {
    final JsonNode from = term(glossary, "Parent");
    final JsonNode to = term(glossary, "Child");
    final Map<String, Object> values = new HashMap<>(relation(from, to));
    values.put("relationType", "narrower");
    call("create_term_relation", values, editorToken);
    final JsonNode reverse = relations(to);
    assertThat(reverse.at("/0/term/id").asText()).isEqualTo(from.path("id").asText());
    assertThat(reverse.at("/0/relationType").asText()).isEqualTo("broader");
  }

  @Test
  void deniedSourceAndTargetCannotPersistAnEdge() throws Exception {
    assertError("create_term_relation", relation(source, restrictedTerm), editorToken, 403);
    assertError("create_term_relation", relation(restrictedTerm, target), editorToken, 403);
    assertThat(relations(restrictedTerm).size()).isZero();
    assertThat(relations(source).size()).isZero();
  }

  @Test
  void rejectsUnknownRelationTypeAndCallerControlledMetadata() throws Exception {
    final Map<String, Object> values = new HashMap<>(relation(source, target));
    values.put("relationType", "unknownRelation" + SUFFIX);
    assertError("create_term_relation", values, editorToken, 400);
    for (final String field : List.of("provenance", "status")) {
      final Map<String, Object> forged = new HashMap<>(relation(source, target));
      forged.put(field, field.equals("status") ? "Approved" : "Manual");
      assertError("create_term_relation", forged, editorToken, 400);
    }
    assertThat(relations(source).size()).isZero();
  }

  private static Map<String, Object> relation(final JsonNode from, final JsonNode to) {
    return Map.of(
        "sourceTermId",
        from.path("id").asText(),
        "targetTermId",
        to.path("id").asText(),
        "relationType",
        "relatedTo");
  }

  private static JsonNode term(final JsonNode scope, final String name) throws Exception {
    final Map<String, Object> values =
        new HashMap<>(
            Map.of(
                "name",
                name + UUID.randomUUID(),
                "description",
                "Disposable MCP integration term",
                "glossary",
                scope.path("fullyQualifiedName").asText()));
    if (scope == restrictedGlossary) {
      values.put(
          "tags",
          List.of(
              Map.of(
                  "tagFQN",
                  "PII.Sensitive",
                  "source",
                  "Classification",
                  "labelType",
                  "Manual",
                  "state",
                  "Confirmed")));
    }
    // Delete individual terms first so one recursive glossary delete does not reindex every edge.
    return create("glossaryTerms", values);
  }

  private static JsonNode create(final String collection, final Map<String, Object> body)
      throws Exception {
    final JsonNode result = post(collection, body, JsonNode.class);
    track(collection, result);
    return result;
  }

  private static void track(final String collection, final JsonNode entity) {
    ROOTS.add(collection + "/" + entity.path("id").asText());
  }

  private JsonNode call(final String tool, final Map<String, Object> values, final String caller)
      throws Exception {
    final JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest(tool, values), caller);
    assertThat(response.path("result").path("isError").asBoolean())
        .as(response.toString())
        .isFalse();
    assertThat(response.has("error")).as(response.toString()).isFalse();
    return response.path("result").path("structuredContent");
  }

  private void assertError(
      final String tool, final Map<String, Object> values, final String caller, final int status)
      throws Exception {
    final JsonNode response =
        executeMcpRequest(McpTestUtils.createToolCallRequest(tool, values), caller);
    assertThat(response.path("result").path("isError").asBoolean())
        .as(response.toString())
        .isTrue();
    assertThat(response.path("result").path("structuredContent").path("statusCode").asInt())
        .isEqualTo(status);
  }
}

/*
 *  Copyright 2026 Collate.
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
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.mcp.util.PageCursor;
import org.openmetadata.schema.api.context.CreateContextMemory;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.tests.CreateTestDefinition;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.sdk.test.util.RestClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchParameters;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.util.ListCursors;

/**
 * {@code company_context}, {@code get_test_definitions} and {@code semantic_search} answer a caller
 * whose view comes from an ownership rule with what they own and nothing else, while a caller with
 * no view of the type is still refused. The vector index is replaced by one that returns the owned
 * and the unowned entity for any question, the unowned one first, so the authorization and entity
 * reads under test run as they do in production. The callers are those of {@link
 * OwnershipRuleCallers}.
 */
// Serial: temporarily wraps the shared search repository with a fixed vector index.
@Tag(TestLane.SERIAL)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class McpOwnershipRuleToolsIT extends McpTestBase {
  private static final String IMPERSONATE_HEADER = "X-Impersonate-User";
  private static final int FORBIDDEN = 403;
  private static final int BAD_REQUEST = 400;
  private static final String MEMORIES = "v1/contextCenter/memories";

  private final TestNamespace namespace = new TestNamespace("McpOwnershipRuleToolsIT");

  private OwnershipRuleCallers callers;
  private ContextMemory ownedPill;
  private ContextMemory otherPill;
  private TestDefinition ownedDefinition;
  private TestDefinition otherDefinition;
  private Metric otherMetric;
  private Metric ownedMetric;

  @BeforeAll
  void setUp() throws Exception {
    initAuth();
    callers =
        OwnershipRuleCallers.create(
            namespace,
            List.of(Entity.CONTEXT_MEMORY, Entity.TEST_DEFINITION, Entity.METRIC),
            List.of(Entity.CONTEXT_MEMORY, Entity.TEST_DEFINITION));
    List<EntityReference> owners = callers.owners();
    ownedPill = pill("owned", "Refunds within 30 days.", owners);
    otherPill = pill("other", "Refunds within 90 days.", List.of());
    ownedDefinition = definition("owned", owners);
    otherDefinition = definition("other", List.of());
    otherMetric = metric("other", null, List.of());
    ownedMetric = metric("owned", otherMetric.getFullyQualifiedName(), owners);
    metric("hidden_variant", ownedMetric.getFullyQualifiedName(), List.of());
  }

  @AfterAll
  void tearDown() {
    for (TestDefinition definition : List.of(ownedDefinition, otherDefinition)) {
      SdkClients.adminClient()
          .testDefinitions()
          .delete(definition.getId().toString(), Map.of("hardDelete", "true"));
    }
    NamespaceCleanup.deleteRoots(namespace.drainTrackedRoots());
  }

  @Test
  void companyContextAnswersAnOwnerRuleCallerWithTheirPillsOnly() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (Caller caller : ownerCallers()) {
            assertEquals(Set.of(ownedPill.getAnswer()), answers(caller), caller.name());
          }
        });
  }

  @Test
  void companyContextAnswersAnAdminAndAUserWithNoRoleWithEveryPill() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (Caller caller : unrestrictedCallers()) {
            assertEquals(
                Set.of(ownedPill.getAnswer(), otherPill.getAnswer()),
                answers(caller),
                caller.name());
          }
        });
  }

  /**
   * A pill the caller may not read is still behind the cursor: the next page starts after both
   * hits, not after the one returned, or it would hand the dropped hit back.
   */
  @Test
  void companyContextMovesItsCursorPastThePillsItLeftOut() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (Caller caller : ownerCallers()) {
            JsonNode page =
                payload(call(caller, "company_context", Map.of("query", "refunds", "size", 2)));
            assertEquals(1, page.path("returnedCount").asInt(), page::toString);
            assertEquals(2, nextOffset(page), page::toString);
          }
        });
  }

  /** A deny whose condition reads only the caller is decided on each pill, so nothing is returned. */
  @Test
  void companyContextAnswersACallerDeniedByACallerOnlyConditionWithNothing() throws Exception {
    withFixedVectorIndex(
        () -> assertEquals(Set.of(), answers(teamDeniedCaller()), "every pill is denied"));
  }

  @Test
  void companyContextStillRefusesACallerWithNoViewOfPills() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (Caller caller : refusedCallers()) {
            assertForbidden(call(caller, "company_context", Map.of("query", "refunds")));
          }
        });
  }

  @Test
  void testDefinitionsListAnOwnerRuleCallerTheirDefinitionsOnly() throws Exception {
    for (Caller caller : ownerCallers()) {
      Listing listing = listDefinitions(caller, 50);
      assertEquals(Set.of(ownedDefinition.getName()), listing.names(), caller.name());
      assertCountsOnlyReadableRows(listing, caller);
    }
  }

  @Test
  void testDefinitionsListAnAdminAndAUserWithNoRoleEveryDefinition() throws Exception {
    for (Caller caller : unrestrictedCallers()) {
      Set<String> names = listDefinitions(caller, 50).names();
      assertTrue(names.contains(ownedDefinition.getName()), caller.name());
      assertTrue(names.contains(otherDefinition.getName()), caller.name());
    }
  }

  /**
   * A page's cursors name the row they point at. Walked one row at a time, an owner-rule caller and
   * a caller denied every row must find no definition they may not read named in any cursor, and
   * each page is filled from the rows that follow rather than returned empty.
   */
  @Test
  void testDefinitionCursorsNameNoDefinitionTheCallerMayNotRead() throws Exception {
    Map<String, String> every = listDefinitions(new Caller("admin", authToken, null), 50).rows();
    for (Caller caller : ownerCallers()) {
      Listing listing = listDefinitions(caller, 1);
      assertEquals(Set.of(ownedDefinition.getName()), listing.names(), caller.name());
      assertCursorsNameOnly(listing, every, caller);
      assertTrue(
          listing.pages() < every.size(),
          caller.name() + " read " + listing.pages() + " pages for " + every.size() + " rows");
    }
    Listing denied = listDefinitions(teamDeniedCaller(), 1);
    assertEquals(Set.of(), denied.names(), "every definition is denied");
    assertCursorsNameOnly(denied, every, teamDeniedCaller());
  }

  /**
   * From the position of each row in the list, sealed as the server seals it, the owner-rule bot gets
   * only what its own rows decide: its one row if that row comes later, no more pages, and no cursor
   * naming a row it may not read. A plain cursor is refused while cursors are sealed.
   */
  @Test
  void everyPositionOfACheckedListingAnswersOnlyWithReadableRows() throws Exception {
    Caller admin = new Caller("admin", authToken, null);
    Caller ownerBot = ownerCallers().getFirst();
    List<String> order = new ArrayList<>();
    List<String> positions = new ArrayList<>();
    String cursor = null;
    do {
      JsonNode page = payload(call(admin, "get_test_definitions", definitionsAfter(cursor)));
      page.path("data").forEach(row -> order.add(row.path("name").asText()));
      positions.add(textOrNull(page.path("paging").path("after")));
      cursor = textOrNull(page.path("nextCursor"));
    } while (cursor != null);
    Map<String, String> every = listDefinitions(admin, 50).rows();
    int owned = order.indexOf(ownedDefinition.getName());
    for (int row = 0; row < positions.size() && positions.get(row) != null; row++) {
      String position = positions.get(row);
      JsonNode page =
          payload(
              call(
                  ownerBot,
                  "get_test_definitions",
                  definitionsAfter(PageCursor.encodeKeyset(ListCursors.seal(position)))));
      Set<String> names = new TreeSet<>();
      page.path("data").forEach(found -> names.add(found.path("name").asText()));
      String from = "after row " + row + " of " + order.size() + ": " + page;
      assertEquals(row < owned ? Set.of(ownedDefinition.getName()) : Set.of(), names, from);
      assertFalse(page.path("hasMore").asBoolean(), from);
      List<String> cursors = new ArrayList<>();
      for (JsonNode token : List.of(page.path("nextCursor"), page.path("paging").path("after"))) {
        if (token.isTextual()) {
          cursors.add(token.asText());
        }
      }
      assertCursorsNameOnly(new Listing(Map.of(), Set.of(), cursors, 1), every, ownerBot);
      assertRefused(
          call(
              ownerBot,
              "get_test_definitions",
              definitionsAfter(PageCursor.encodeKeyset(position))),
          BAD_REQUEST);
    }
  }

  /** A blank cursor or {@code after} starts a checked listing at its first row. */
  @Test
  void aBlankCursorStartsACheckedListingAtTheTop() throws Exception {
    for (Map<String, Object> blank :
        List.of(Map.<String, Object>of("after", ""), Map.<String, Object>of("cursor", " "))) {
      Map<String, Object> arguments = new HashMap<>(blank);
      arguments.put("limit", 50);
      JsonNode page = payload(call(ownerCallers().getFirst(), "get_test_definitions", arguments));
      Set<String> names = new TreeSet<>();
      page.path("data").forEach(row -> names.add(row.path("name").asText()));
      assertEquals(Set.of(ownedDefinition.getName()), names, blank + ": " + page);
    }
  }

  @Test
  void testDefinitionsStillRefuseACallerWithNoViewOfDefinitions() throws Exception {
    for (Caller caller : refusedCallers()) {
      assertForbidden(call(caller, "get_test_definitions", Map.of("limit", 50)));
      assertForbidden(call(caller, "get_test_definitions", Map.of("entityType", "unknown")));
    }
  }

  @Test
  void semanticSearchShowsAMetricsHierarchyAsTheCallerMayViewIt() throws Exception {
    withFixedVectorIndex(
        () -> {
          for (Caller caller : ownerCallers()) {
            Map<String, JsonNode> results = semanticResults(caller);
            assertEquals(
                Set.of(ownedMetric.getFullyQualifiedName()), results.keySet(), caller.name());
            JsonNode owned = results.get(ownedMetric.getFullyQualifiedName());
            assertTrue(owned.path("parent").isMissingNode(), owned::toString);
            assertEquals(0, owned.path("childrenCount").asInt(), owned::toString);
          }
          for (Caller caller : unrestrictedCallers()) {
            JsonNode owned = semanticResults(caller).get(ownedMetric.getFullyQualifiedName());
            assertEquals(
                otherMetric.getFullyQualifiedName(),
                owned.path("parent").asText(),
                owned::toString);
            assertEquals(1, owned.path("childrenCount").asInt(), owned::toString);
          }
        });
  }

  private record Caller(String name, String token, String impersonate) {}

  /** The rows listed, by name with their id, the totals the pages gave and every cursor seen. */
  private record Listing(
      Map<String, String> rows, Set<Integer> totals, List<String> cursors, int pages) {
    Set<String> names() {
      return rows.keySet();
    }
  }

  private List<Caller> ownerCallers() {
    return List.of(
        new Caller("owner-rule bot", callers.ownerBotToken(), null),
        new Caller("user denied what they do not own", callers.ownerUserToken(), null),
        new Caller(
            "bot impersonating that user", callers.impersonatorToken(), callers.ownerUserName()));
  }

  private List<Caller> unrestrictedCallers() {
    return List.of(
        new Caller("admin", authToken, null),
        new Caller("user with no role", callers.plainUserToken(), null));
  }

  private Caller teamDeniedCaller() {
    return new Caller(
        "user denied by a caller-only condition", callers.teamDeniedUserToken(), null);
  }

  private List<Caller> refusedCallers() {
    return List.of(
        new Caller("bot viewing tables only", callers.noViewBotToken(), null),
        new Caller("user denied the type", callers.deniedUserToken(), null));
  }

  private Set<String> answers(Caller caller) throws Exception {
    Set<String> answers = new TreeSet<>();
    payload(call(caller, "company_context", Map.of("query", "refunds")))
        .path("results")
        .forEach(pill -> answers.add(pill.path("answer").asText()));
    return answers;
  }

  /** Every page, so a definition on a later page is not mistaken for one withheld. */
  private Listing listDefinitions(Caller caller, int limit) throws Exception {
    Map<String, String> rows = new TreeMap<>();
    Set<Integer> totals = new TreeSet<>();
    List<String> cursors = new ArrayList<>();
    int pages = 0;
    String cursor = null;
    do {
      Map<String, Object> arguments = new HashMap<>(Map.of("limit", limit));
      if (cursor != null) {
        arguments.put("cursor", cursor);
      }
      JsonNode page = payload(call(caller, "get_test_definitions", arguments));
      pages++;
      page.path("data")
          .forEach(row -> rows.put(row.path("name").asText(), row.path("id").asText()));
      if (page.has("total")) {
        totals.add(page.path("total").asInt());
      }
      cursor = textOrNull(page.path("nextCursor"));
      for (JsonNode token :
          List.of(
              page.path("nextCursor"),
              page.path("paging").path("after"),
              page.path("paging").path("before"))) {
        if (token.isTextual()) {
          cursors.add(token.asText());
        }
      }
    } while (cursor != null);
    return new Listing(rows, totals, cursors, pages);
  }

  private static void assertCountsOnlyReadableRows(Listing listing, Caller caller) {
    for (int total : listing.totals()) {
      assertEquals(listing.rows().size(), total, caller.name() + ": the total counts hidden rows");
    }
  }

  private static void assertCursorsNameOnly(
      Listing listing, Map<String, String> every, Caller caller) {
    for (String cursor : listing.cursors()) {
      String spelledOut = spelledOut(cursor);
      every.forEach(
          (name, id) -> {
            if (!listing.rows().containsKey(name)) {
              assertFalse(
                  spelledOut.contains(id) || spelledOut.contains(quoted(name)),
                  caller.name() + "'s cursor names '" + name + "': " + spelledOut);
            }
          });
    }
  }

  /** The text a cursor carries: a tool cursor's keyset, and a plain row cursor's JSON. */
  private static String spelledOut(String cursor) {
    String keyset =
        PageCursor.decode(cursor)
            .filter(decoded -> !decoded.isOffset())
            .map(PageCursor.Cursor::after)
            .orElse(cursor);
    return (cursor + " " + keyset + " " + base64Text(keyset)).toLowerCase(Locale.ROOT);
  }

  private static String base64Text(String value) {
    String text;
    try {
      text = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      text = "";
    }
    return text;
  }

  private static String quoted(String name) {
    return "\"" + name.toLowerCase(Locale.ROOT) + "\"";
  }

  private static String textOrNull(JsonNode node) {
    return node.isTextual() ? node.asText() : null;
  }

  private static int nextOffset(JsonNode page) {
    return PageCursor.decode(textOrNull(page.path("nextCursor")))
        .filter(PageCursor.Cursor::isOffset)
        .map(PageCursor.Cursor::offset)
        .orElse(-1);
  }

  private Map<String, JsonNode> semanticResults(Caller caller) throws Exception {
    Map<String, JsonNode> results = new HashMap<>();
    payload(call(caller, "semantic_search", Map.of("query", "revenue")))
        .path("results")
        .forEach(hit -> results.put(hit.path("fullyQualifiedName").asText(), hit));
    return results;
  }

  private static void assertForbidden(JsonNode response) {
    assertRefused(response, FORBIDDEN);
  }

  private static void assertRefused(JsonNode response, int statusCode) {
    JsonNode result = response.path("result");
    assertTrue(result.path("isError").asBoolean(), response::toString);
    assertEquals(
        statusCode,
        result.path("structuredContent").path("statusCode").asInt(),
        response::toString);
  }

  private static Map<String, Object> definitionsAfter(String cursor) {
    Map<String, Object> arguments = new HashMap<>(Map.of("limit", 1));
    if (cursor != null) {
      arguments.put("cursor", cursor);
    }
    return arguments;
  }

  private static JsonNode payload(JsonNode response) throws Exception {
    JsonNode result = response.path("result");
    assertFalse(result.path("isError").asBoolean(), response::toString);
    return OBJECT_MAPPER.readTree(result.path("content").path(0).path("text").asText());
  }

  private JsonNode call(Caller caller, String tool, Map<String, Object> arguments)
      throws Exception {
    String body =
        OBJECT_MAPPER.writeValueAsString(McpTestUtils.createToolCallRequest(tool, arguments));
    HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(TestSuiteBootstrap.getBaseUrl() + "/mcp"))
            .header("Authorization", caller.token())
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .timeout(Duration.ofSeconds(30));
    if (caller.impersonate() != null) {
      request.header(IMPERSONATE_HEADER, caller.impersonate());
    }
    HttpResponse<String> response =
        HTTP_CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    return OBJECT_MAPPER.readTree(extractJsonFromResponse(response.body()));
  }

  private interface Check {
    void run() throws Exception;
  }

  private void withFixedVectorIndex(Check check) throws Exception {
    SearchRepository repository = Entity.getSearchRepository();
    VectorIndexService vectors = mock(VectorIndexService.class);
    when(vectors.searchFileMemories(any(VectorSearchParameters.class)))
        .thenReturn(
            new VectorSearchResponse(
                10, List.of(pillHit(otherPill), pillHit(ownedPill)), null, true));
    when(vectors.search(anyString(), anyMap(), anyInt(), anyInt(), anyInt(), anyDouble()))
        .thenReturn(
            new VectorSearchResponse(1, List.of(metricHit(otherMetric), metricHit(ownedMetric))));
    SearchRepository withVectors = mock(SearchRepository.class, delegatesTo(repository));
    when(withVectors.getVectorIndexService()).thenReturn(vectors);
    when(withVectors.isVectorEmbeddingEnabled()).thenReturn(true);
    Entity.setSearchRepository(withVectors);
    try {
      check.run();
    } finally {
      Entity.setSearchRepository(repository);
    }
  }

  private static Map<String, Object> pillHit(ContextMemory pill) {
    return Map.of(
        "parentId", pill.getId().toString(),
        "fullyQualifiedName", pill.getFullyQualifiedName(),
        "name", pill.getName(),
        "question", pill.getQuestion(),
        "answer", pill.getAnswer());
  }

  private static Map<String, Object> metricHit(Metric metric) {
    return Map.of(
        "parentId", metric.getId().toString(),
        "entityType", Entity.METRIC,
        "fullyQualifiedName", metric.getFullyQualifiedName(),
        "name", metric.getName(),
        "description", "Monthly revenue");
  }

  private ContextMemory pill(String name, String answer, List<EntityReference> owners)
      throws Exception {
    return namespace.trackRoot(
        Entity.CONTEXT_MEMORY,
        RestClient.admin()
            .create(
                MEMORIES,
                new CreateContextMemory()
                    .withName(namespace.prefix(name))
                    .withQuestion("How long do refunds take?")
                    .withAnswer(answer)
                    .withEntityStatus(ContextMemoryStatus.APPROVED)
                    .withOwners(owners),
                ContextMemory.class));
  }

  private TestDefinition definition(String name, List<EntityReference> owners) {
    return SdkClients.adminClient()
        .testDefinitions()
        .create(
            new CreateTestDefinition()
                .withName(namespace.prefix(name))
                .withDescription("Ownership rule test definition")
                .withEntityType(TestDefinitionEntityType.TABLE)
                .withTestPlatforms(List.of(TestPlatform.OPEN_METADATA))
                .withOwners(owners));
  }

  private Metric metric(String name, String parent, List<EntityReference> owners) {
    return namespace.trackRoot(
        Entity.METRIC,
        SdkClients.adminClient()
            .metrics()
            .create(
                new CreateMetric()
                    .withName(namespace.prefix(name))
                    .withDescription("Monthly revenue")
                    .withParent(parent)
                    .withOwners(owners)));
  }
}

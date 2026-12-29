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

package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.service.search.TaggedAssetLookup.PAGE_SIZE;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.security.ContextMemorySearchEvidence;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.util.FullyQualifiedName;

class TaggedAssetLookupTest {

  private static final String TERM = "Business.Revenue";
  private static final String TEST_CASES = "test_case_search_index";

  private final InMemoryEngine engine = new InMemoryEngine();

  @Test
  void findsEveryAssetWhenTheyFillSeveralPages() throws IOException {
    Set<String> tables =
        IntStream.range(0, PAGE_SIZE * 2 + 1)
            .mapToObj(i -> "svc.db.schema.table_" + i)
            .collect(Collectors.toSet());
    tables.forEach(fqn -> engine.add(Entity.TABLE, fqn, TERM));

    assertEquals(typed(Entity.TABLE, tables), find(tables));
  }

  @Test
  void columnsThatOnlyInheritTheTermDoNotHideTheirTable() throws IOException {
    IntStream.range(0, PAGE_SIZE * 2)
        .forEach(i -> engine.add(Entity.TABLE_COLUMN, "svc.db.schema.orders.c" + i, TERM));
    engine.add(Entity.TABLE, "svc.db.schema.orders", TERM);

    assertEquals(Set.of("table svc.db.schema.orders"), find(Set.of("svc.db.schema.orders")));
  }

  @Test
  void anUntaggedEntityWithTheSameNameIsNotTheAsset() throws IOException {
    engine.add(Entity.DATA_PRODUCT, "Finance", null);
    engine.add(Entity.DOMAIN, "Finance", TERM);
    engine.add(Entity.GLOSSARY, "Finance", null);

    assertEquals(Set.of("domain Finance"), find(Set.of("Finance")));
  }

  @Test
  void aStaleOrMissingHashInTheDocumentDoesNotHideTheAsset() throws IOException {
    engine.add(Entity.DOMAIN, "Renamed.Child", TERM, FullyQualifiedName.buildHash("Old.Child"));
    engine.add(Entity.DOMAIN, "Deep.Child", TERM, null);

    assertEquals(
        Set.of("domain Renamed.Child", "domain Deep.Child"),
        find(Set.of("Renamed.Child", "Deep.Child")));
  }

  @Test
  void columnsAreFoundByTheirHashAndTestCasesByTheirNestedTag() throws IOException {
    engine.add(Entity.TABLE_COLUMN, "svc.db.schema.orders.id", TERM);
    engine.add(Entity.TEST_CASE, "svc.db.schema.orders.rows", TERM, null);

    assertEquals(
        Set.of("tableColumn svc.db.schema.orders.id", "testCase svc.db.schema.orders.rows"),
        find(Set.of("svc.db.schema.orders.id", "svc.db.schema.orders.rows")));
  }

  @Test
  void sendsNoSearchWhenEveryAssetIsAlreadyFound() throws IOException {
    find(Set.of());

    assertEquals(0, engine.searches);
  }

  private Set<String> find(Set<String> fqns) throws IOException {
    SearchGateway gateway =
        new SearchGateway(
            engine,
            new ReadPolicyFactory(
                null, new FieldVisibility(FieldVisibility.DEFAULT_RULES, type -> null), () -> true),
            index -> false,
            new ContextMemorySearchEvidence(() -> null),
            new SimpleMeterRegistry());
    Map<String, EntityReference> found = new HashMap<>();
    new TaggedAssetLookup(
            gateway, "all", TEST_CASES, AccessScope.system(SystemReason.GLOSSARY_ASSET_SYNC))
        .addAssets(
            TERM,
            fqns.stream().map(FullyQualifiedName::buildHash).collect(Collectors.toSet()),
            false,
            found);
    return found.values().stream()
        .map(asset -> asset.getType() + " " + asset.getFullyQualifiedName())
        .collect(Collectors.toSet());
  }

  private static Set<String> typed(String type, Set<String> fqns) {
    return fqns.stream().map(fqn -> type + " " + fqn).collect(Collectors.toSet());
  }

  /** Holds documents in memory; filters, sorts by id and pages them as the search engine does. */
  private static final class InMemoryEngine implements SearchEngine {
    private record Doc(String id, String entityType, String fqn, String tag, String fqnHash) {
      private boolean matches(JsonNode clause) {
        JsonNode term = clause.path("term");
        boolean matches;
        if (clause.has("nested")) {
          matches = isTestCase() && hasTag(clause.path("nested").path("query").path("term"));
        } else if (clause.has("terms")) {
          matches = texts(clause.path("terms").path("fqnHash.keyword")).contains(fqnHash);
        } else if (term.has("entityType")) {
          matches = term.path("entityType").asText().equals(entityType);
        } else {
          matches = !isTestCase() && hasTag(term);
        }
        return matches;
      }

      private boolean isTestCase() {
        return Entity.TEST_CASE.equals(entityType);
      }

      private boolean hasTag(JsonNode term) {
        return term.path("tags.tagFQN").asText().equals(tag);
      }
    }

    private final List<Doc> docs = new ArrayList<>();
    private int searches;

    private void add(String entityType, String fqn, String tag) {
      add(entityType, fqn, tag, FullyQualifiedName.buildHash(fqn));
    }

    private void add(String entityType, String fqn, String tag, String fqnHash) {
      docs.add(new Doc(UUID.randomUUID().toString(), entityType, fqn, tag, fqnHash));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R> R execute(ReadOperation<R> operation, ReadPolicy policy) {
      searches++;
      return (R) respond(((ReadOperation.Search) operation).request());
    }

    private Response respond(SearchRequest request) {
      JsonNode bool = JsonUtils.readTree(request.getQueryFilter()).path("query").path("bool");
      List<Object> after = request.getSearchAfter();
      String lastId = after == null || after.isEmpty() ? "" : after.getFirst().toString();
      List<Map<String, Object>> hits =
          docs.stream()
              .filter(doc -> !TEST_CASES.equals(request.getIndex()) || doc.isTestCase())
              .filter(doc -> clauses(bool.path("filter")).stream().allMatch(doc::matches))
              .filter(doc -> clauses(bool.path("must_not")).stream().noneMatch(doc::matches))
              .sorted(Comparator.comparing(Doc::id))
              .filter(doc -> doc.id().compareTo(lastId) > 0)
              .limit(request.getSize())
              .map(InMemoryEngine::hit)
              .toList();
      return Response.ok(JsonUtils.pojoToJson(Map.of("hits", Map.of("hits", hits)))).build();
    }

    private static Map<String, Object> hit(Doc doc) {
      return Map.of(
          "_source",
          Map.of("id", doc.id(), "fullyQualifiedName", doc.fqn(), "entityType", doc.entityType()),
          "sort",
          List.of(doc.id(), doc.fqn()));
    }

    private static List<JsonNode> clauses(JsonNode array) {
      List<JsonNode> clauses = new ArrayList<>();
      array.forEach(clauses::add);
      return clauses;
    }

    private static Set<String> texts(JsonNode array) {
      Set<String> texts = new HashSet<>();
      array.forEach(value -> texts.add(value.asText()));
      return texts;
    }
  }
}

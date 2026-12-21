package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.search.SearchConstants.GLOSSARY_ASSET_SORT_FIELD;
import static org.openmetadata.service.search.SearchConstants.GLOSSARY_ASSET_SORT_ORDER;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

@ExtendWith(MockitoExtension.class)
class DefaultInheritedFieldEntitySearchTest {

  private static final int MAX_PAGE_SIZE = 1000;
  // A query without a caller comes from a system job and reads every asset.
  private static final AccessScope SYSTEM_SCOPE =
      AccessScope.system(SystemReason.INHERITED_FIELD_SEARCH);
  private static final String CAFE_TAG = "Commerce.Café";
  private static final String ORDER_TAG = "Commerce.Order";
  private static final String UNUSED_TAG = "Commerce.Unused";
  private static final List<String> COUNTED_TAGS = List.of(CAFE_TAG, ORDER_TAG, UNUSED_TAG);
  private static final String FILTER_TYPE = "filter";
  private static final String QUERY_KEY = "query";
  private static final String DELETED_FIELD = "deleted";

  @Mock private SearchRepository searchRepository;
  @Mock private SearchGateway searchGateway;
  private DefaultInheritedFieldEntitySearch inheritedFieldSearch;

  @BeforeEach
  void setUp() {
    inheritedFieldSearch = new DefaultInheritedFieldEntitySearch(searchRepository);

    lenient().when(searchRepository.getSearchGateway()).thenReturn(searchGateway);
    lenient().when(searchRepository.getSearchClient()).thenReturn(mock(SearchClient.class));
    lenient().when(searchRepository.getSearchClient().isClientAvailable()).thenReturn(true);
    lenient().when(searchRepository.getIndexOrAliasName(any())).thenReturn("global_search_alias");
  }

  @Test
  @SuppressWarnings("resource")
  void shouldFetchSinglePageWithRequestedSize() throws Exception {
    // Given: A domain with 500 total assets and query.size=100
    InheritedFieldQuery query =
        InheritedFieldQuery.builder()
            .fieldPath("domains.fullyQualifiedName")
            .fieldValue("Engineering")
            .filterType(InheritedFieldEntitySearch.QueryFilterType.DOMAIN_ASSETS)
            .size(100)
            .from(0)
            .build();

    // ES returns 100 entities for the requested page
    Response esResponse = mockESResponse(500, 100);
    when(searchGateway.search(any(), any())).thenReturn(esResponse);

    // When: Fetching entities
    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            query, () -> new InheritedFieldResult(List.of(), 0));

    // Then: Should request with query.size=100 (true pagination)
    verify(searchGateway)
        .search(
            org.mockito.ArgumentMatchers.argThat(req -> req.getSize() == 100 && req.getFrom() == 0),
            eq(SYSTEM_SCOPE));

    // And: Should return the single page with 100 entities
    assertEquals(500, result.total());
    assertEquals(100, result.entities().size());
  }

  @Test
  @SuppressWarnings("resource")
  void shouldRespectMaxPageSizeLimit() throws IOException {
    // Given: A query requesting 2500 entities (exceeds MAX_PAGE_SIZE=1000)
    InheritedFieldQuery query = InheritedFieldQuery.forDomain("LargeDomain", 0, 2500);

    // ES returns 1000 entities (capped at MAX_PAGE_SIZE)
    Response response = mockESResponse(2500, 1000, 0);
    when(searchGateway.search(any(), any())).thenReturn(response);

    // When: Fetching entities
    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            query, () -> new InheritedFieldResult(List.of(), 0));

    // Then: Should cap the request at MAX_PAGE_SIZE=1000
    verify(searchGateway)
        .search(
            org.mockito.ArgumentMatchers.argThat(
                req -> req.getFrom() == 0 && req.getSize() == MAX_PAGE_SIZE),
            eq(SYSTEM_SCOPE));

    // And: Should return only the first page with 1000 entities
    assertEquals(2500, result.total());
    assertEquals(1000, result.entities().size());
  }

  @Test
  void shouldSearchWithTheCallersAccessPoliciesWhenTheQueryNamesACaller() throws Exception {
    SubjectContext caller = mock(SubjectContext.class);
    InheritedFieldQuery query =
        InheritedFieldQuery.forDataProduct("Sales", 0, 10).forCaller(caller);
    when(searchGateway.search(any(), any())).thenReturn(mockESResponse(1, 0));

    inheritedFieldSearch.getEntitiesForField(query, () -> new InheritedFieldResult(List.of(), 0));

    verify(searchGateway).search(any(), eq(AccessScope.forUser(caller)));
  }

  @Test
  void shouldSearchEveryAssetForASystemJobWithoutACaller() throws Exception {
    InheritedFieldQuery query = InheritedFieldQuery.forDataProduct("Sales", 0, 10);
    when(searchGateway.search(any(), any())).thenReturn(mockESResponse(3, 3));

    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            query, () -> new InheritedFieldResult(List.of(), -1));

    verify(searchGateway).search(any(), eq(SYSTEM_SCOPE));
    assertEquals(3, result.total());
  }

  @Test
  void shouldUseFallbackWhenSearchFails() throws Exception {
    // Given: Search throws exception
    when(searchGateway.search(any(), any())).thenThrow(new RuntimeException("ES down"));

    InheritedFieldQuery query = InheritedFieldQuery.forDomain("TestDomain", 0, 100);

    // When: Fetching entities with fallback (empty list, count 0)
    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            query, () -> new InheritedFieldResult(List.of(), 0));

    // Then: Should return fallback instead of throwing exception
    assertEquals(0, result.total());
    assertEquals(0, result.entities().size());
  }

  @Test
  void visitsAssetsFromSuccessiveSearchCursors() throws IOException {
    final UUID first = UUID.randomUUID();
    final UUID second = UUID.randomUUID();
    final List<EntityReference> assets = new ArrayList<>();
    when(searchGateway.search(any(), eq(SYSTEM_SCOPE)))
        .thenAnswer(
            invocation -> {
              final SearchRequest request = invocation.getArgument(0);
              final List<Object> cursor = request.getSearchAfter();
              if (cursor.isEmpty()) {
                return cursorPage(first);
              }
              if (cursor.equals(List.of(first.toString(), "asset"))) {
                return cursorPage(second);
              }
              assertEquals(List.of(second.toString(), "asset"), cursor);
              return Response.ok("{\"hits\":{\"hits\":[]}}").build();
            });

    inheritedFieldSearch.forEachEntityPage(
        InheritedFieldQuery.forDataProduct(UUID.randomUUID().toString(), 0, 1), assets::addAll);

    assertEquals(List.of(first, second), assets.stream().map(EntityReference::getId).toList());
  }

  @Test
  void propagatesFirstPageSearchFailures() throws IOException {
    final List<EntityReference> assets = new ArrayList<>();
    when(searchGateway.search(any(), eq(SYSTEM_SCOPE)))
        .thenThrow(new IOException("Search unavailable"));

    final IOException failure =
        assertThrows(
            IOException.class,
            () ->
                inheritedFieldSearch.forEachEntityPage(
                    InheritedFieldQuery.forDataProduct(UUID.randomUUID().toString(), 0, 100),
                    assets::addAll));
    assertEquals("Search unavailable", failure.getMessage());
    assertTrue(assets.isEmpty());
  }

  @Test
  void rejectsPartialSearchResponsesBeforeVisitingAssets() throws IOException {
    final List<EntityReference> assets = new ArrayList<>();
    when(searchGateway.search(any(), eq(SYSTEM_SCOPE)))
        .thenReturn(Response.ok("{\"_shards\":{\"failed\":1},\"hits\":{\"hits\":[]}}").build());

    assertThrows(
        IOException.class,
        () ->
            inheritedFieldSearch.forEachEntityPage(
                InheritedFieldQuery.forDataProduct(UUID.randomUUID().toString(), 0, 100),
                assets::addAll));
    assertTrue(assets.isEmpty());
  }

  @Test
  void visitsLaterPagesAndReportsUnmappableHits() throws IOException {
    final UUID validId = UUID.randomUUID();
    final List<EntityReference> assets = new ArrayList<>();
    final Response invalidPage =
        Response.ok("{\"hits\":{\"hits\":[{\"sort\":[\"bad-id\",\"asset\"]}]}}").build();
    when(searchGateway.search(any(), eq(SYSTEM_SCOPE)))
        .thenReturn(
            invalidPage, cursorPage(validId), Response.ok("{\"hits\":{\"hits\":[]}}").build());

    final IOException failure =
        assertThrows(
            IOException.class,
            () ->
                inheritedFieldSearch.forEachEntityPage(
                    InheritedFieldQuery.forDataProduct(UUID.randomUUID().toString(), 0, 1),
                    assets::addAll));
    assertEquals("Unmappable inherited asset references: 1", failure.getMessage());
    assertEquals(List.of(validId), assets.stream().map(EntityReference::getId).toList());
  }

  private static Response cursorPage(final UUID id) {
    return Response.ok(
            """
            {"hits":{"hits":[{"_source":{"id":"%1$s","entityType":"table","name":"asset"},
                              "sort":["%1$s","asset"]}]}}
            """
                .formatted(id))
        .build();
  }

  @Test
  @SuppressWarnings("resource")
  void shouldReturnCorrectCountWithoutFetchingEntities() throws Exception {
    // Given: Count query for domain with 250 assets
    Response esResponse = mockESResponse(250, 0); // 0 entities in response body (count-only query)
    when(searchGateway.search(any(), any())).thenReturn(esResponse);

    InheritedFieldQuery query = InheritedFieldQuery.forDomain("CountTestDomain", 0, 100);

    // When: Getting count
    Integer count = inheritedFieldSearch.getCountForField(query, () -> 0);

    // Then: Should return correct count from ES total
    assertEquals(250, count);
  }

  @Test
  void shouldUseFallbackWhenSearchIsUnavailable() {
    when(searchRepository.getSearchClient().isClientAvailable()).thenReturn(false);

    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            InheritedFieldQuery.forDomain("fallback", 0, 10),
            () ->
                new InheritedFieldResult(
                    List.of(
                        new org.openmetadata.schema.type.EntityReference().withName("fallback")),
                    1));

    assertEquals(1, result.total());
    assertEquals("fallback", result.entities().getFirst().getName());
  }

  @Test
  @SuppressWarnings("resource")
  void shouldReturnEmptyEntitiesWhenTotalCountIsZero() throws Exception {
    when(searchGateway.search(any(), any())).thenReturn(mockESResponse(0, 0));

    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            InheritedFieldQuery.forDomain("empty", 0, 10),
            () -> new InheritedFieldResult(List.of(), 99));

    assertEquals(0, result.total());
    assertTrue(result.entities().isEmpty());
  }

  @Test
  @SuppressWarnings("resource")
  void shouldSkipMissingAndMalformedEntityDocuments() throws Exception {
    String responseBody =
        """
        {
          "hits": {
            "total": 3,
            "hits": [
              {},
              {
                "_source": {
                  "id": "not-a-uuid",
                  "entityType": "table",
                  "name": "broken",
                  "fullyQualifiedName": "svc.db.schema.broken"
                }
              },
              {
                "_source": {
                  "id": "11111111-1111-1111-1111-111111111111",
                  "entityType": "table",
                  "name": "orders",
                  "fullyQualifiedName": "svc.db.schema.orders"
                }
              }
            ]
          }
        }
        """;
    when(searchGateway.search(any(), any())).thenReturn(Response.ok(responseBody).build());

    InheritedFieldResult result =
        inheritedFieldSearch.getEntitiesForField(
            InheritedFieldQuery.forDomain("Engineering", 0, 10),
            () -> new InheritedFieldResult(List.of(), 0));

    assertEquals(3, result.total());
    assertEquals(1, result.entities().size());
    assertEquals("orders", result.entities().getFirst().getName());
  }

  @Test
  void shouldUseFallbackCountWhenIndexAliasIsMissing() {
    when(searchRepository.getIndexOrAliasName(any())).thenReturn("");

    Integer count =
        inheritedFieldSearch.getCountForField(InheritedFieldQuery.forTeam("team", 0, 10), () -> 42);

    assertEquals(42, count);
  }

  @Test
  void shouldBuildOwnerQueryFiltersForCountRequests() throws Exception {
    when(searchGateway.search(any(), any())).thenReturn(mockESResponse(1, 0));

    inheritedFieldSearch.getCountForField(InheritedFieldQuery.forTeam("team-1", 0, 10), () -> 0);

    verify(searchGateway)
        .search(
            org.mockito.ArgumentMatchers.argThat(
                req ->
                    req.getQueryFilter().contains("\"match\":{\"owners.id\":\"team-1\"}")
                        && req.getSortFieldParam().equals("_score")
                        && req.getSortOrder().equals("desc")),
            eq(SYSTEM_SCOPE));
  }

  @Test
  void shouldBuildUserQueryFiltersForCountRequests() throws Exception {
    when(searchGateway.search(any(), any())).thenReturn(mockESResponse(1, 0));

    inheritedFieldSearch.getCountForField(
        InheritedFieldQuery.forUser("user-1", List.of("team-1", "team-2"), 0, 10), () -> 0);

    verify(searchGateway)
        .search(
            org.mockito.ArgumentMatchers.argThat(
                req ->
                    req.getQueryFilter().contains("\"term\":{\"owners.id\":\"user-1\"}")
                        && req.getQueryFilter().contains("\"term\":{\"owners.id\":\"team-1\"}")
                        && req.getQueryFilter().contains("\"term\":{\"owners.id\":\"team-2\"}")),
            eq(SYSTEM_SCOPE));
  }

  @Test
  void shouldBuildGenericQueryFiltersWithCustomSorting() throws Exception {
    when(searchGateway.search(any(), any())).thenReturn(mockESResponse(1, 0));

    InheritedFieldQuery query =
        InheritedFieldQuery.builder()
            .fieldPath("dataProducts.fullyQualifiedName")
            .fieldValue("finance.product")
            .filterType(InheritedFieldEntitySearch.QueryFilterType.GENERIC)
            .sortField("name.keyword")
            .sortOrder("asc")
            .build();

    inheritedFieldSearch.getEntitiesForField(query, () -> new InheritedFieldResult(List.of(), 0));

    verify(searchGateway)
        .search(
            org.mockito.ArgumentMatchers.argThat(
                req ->
                    req.getQueryFilter()
                            .contains("\"dataProducts.fullyQualifiedName\":\"finance.product\"")
                        && req.getSortFieldParam().equals("name.keyword")
                        && req.getSortOrder().equals("asc")),
            eq(SYSTEM_SCOPE));
  }

  @Test
  void shouldAggregateCountsForNestedFields() throws Exception {
    JsonObject response =
        jsonObject(
            """
            {
              "nested_wrapper": {
                "field_aggregation": {
                  "buckets": [
                    {"key": "teamA", "doc_count": 3},
                    {"key": "teamB", "doc_count": 1}
                  ]
                }
              }
            }
            """);
    when(searchRepository.aggregate(any(), any(), any(), any())).thenReturn(response);

    var result =
        inheritedFieldSearch.getAggregatedCountsByField("owners.name", "{\"query\":{}}", 5);

    assertEquals(2, result.size());
    assertEquals(3, result.get("teamA"));
    assertEquals(1, result.get("teamB"));
  }

  @Test
  void shouldAggregateCountsForTopLevelFieldsUsingDefaultSize() throws Exception {
    JsonObject response =
        jsonObject(
            """
            {
              "field_aggregation": {
                "buckets": [
                  {"key": "Tier.Tier1", "doc_count": 7}
                ]
              }
            }
            """);
    when(searchRepository.aggregate(any(), any(), any(), any())).thenReturn(response);

    var result = inheritedFieldSearch.getAggregatedCountsByField("tags.tagFQN", "{\"query\":{}}");

    assertEquals(1, result.size());
    assertEquals(7, result.get("Tier.Tier1"));
  }

  @Test
  void shouldReturnEmptyAggregationWhenSearchUnavailableOrBucketsMissing() throws Exception {
    when(searchRepository.getSearchClient().isClientAvailable()).thenReturn(false);

    assertTrue(
        inheritedFieldSearch.getAggregatedCountsByField("owners.name", "{\"query\":{}}").isEmpty());

    when(searchRepository.getSearchClient().isClientAvailable()).thenReturn(true);
    when(searchRepository.aggregate(any(), any(), any(), any()))
        .thenReturn(jsonObject("{\"field_aggregation\": {}}"));

    assertTrue(
        inheritedFieldSearch
            .getAggregatedCountsByField("owners.name", "{\"query\":{}}", 5)
            .isEmpty());
  }

  @Test
  void shouldCountEveryTagFromOneAggregationInRequestOrder() throws IOException {
    final SubjectContext caller = mock(SubjectContext.class);
    stubTagCountAggregation(caller, ArgumentCaptor.forClass(String.class), aggregationCaptor());

    final Map<String, Integer> counts =
        inheritedFieldSearch.getTagAssetCounts(COUNTED_TAGS, caller);

    assertEquals(Map.of(CAFE_TAG, 7, ORDER_TAG, 2, UNUSED_TAG, 0), counts);
    assertEquals(COUNTED_TAGS, List.copyOf(counts.keySet()), "request order");
    verify(searchRepository, never()).getSearchGateway();
  }

  @Test
  void shouldCountEachTagWithATermFilterOverDeletedAssetsToo() throws IOException {
    final SubjectContext caller = mock(SubjectContext.class);
    final ArgumentCaptor<String> queryFilter = ArgumentCaptor.forClass(String.class);
    final ArgumentCaptor<SearchAggregation> aggregation = aggregationCaptor();
    stubTagCountAggregation(caller, queryFilter, aggregation);

    inheritedFieldSearch.getTagAssetCounts(COUNTED_TAGS, caller);

    final List<SearchAggregationNode> filters =
        aggregation.getValue().getAggregationTree().getChildren();
    assertEquals(
        List.of(FILTER_TYPE, FILTER_TYPE, FILTER_TYPE),
        filters.stream().map(SearchAggregationNode::getType).toList());
    // The FQN goes to the engine as typed, so the field's normalizer folds case and accents
    assertTrue(filters.getFirst().getValue().get(QUERY_KEY).contains(CAFE_TAG));
    assertFalse(queryFilter.getValue().contains(DELETED_FIELD), "deleted assets are counted");
  }

  @Test
  void shouldCountEachTagWhenTheAggregationIsRefused() throws IOException {
    final SubjectContext caller = mock(SubjectContext.class);
    when(searchRepository.aggregate(any(), any(), any(), any(), same(caller)))
        .thenThrow(new IllegalStateException("search policy can only be approximated"));
    final Response threeAssets = mockESResponse(3, 0);
    when(searchGateway.search(any(), any())).thenReturn(threeAssets);

    final Map<String, Integer> counts =
        inheritedFieldSearch.getTagAssetCounts(List.of(CAFE_TAG, ORDER_TAG), caller);

    assertEquals(Map.of(CAFE_TAG, 3, ORDER_TAG, 3), counts);
    verify(searchGateway, times(2)).search(any(), eq(AccessScope.forUser(caller)));
  }

  private void stubTagCountAggregation(
      final SubjectContext caller,
      final ArgumentCaptor<String> queryFilter,
      final ArgumentCaptor<SearchAggregation> aggregation)
      throws IOException {
    when(searchRepository.aggregate(
            queryFilter.capture(), any(), aggregation.capture(), any(), same(caller)))
        .thenReturn(
            jsonObject(
                """
                {"filter#tag_count_0": {"doc_count": 7},
                 "filter#tag_count_1": {"doc_count": 2},
                 "filter#tag_count_2": {"doc_count": 0}}
                """));
  }

  private static ArgumentCaptor<SearchAggregation> aggregationCaptor() {
    return ArgumentCaptor.forClass(SearchAggregation.class);
  }

  @Test
  void shouldReturnBoundedOntologyAssetBuckets() throws IOException {
    SubjectContext subjectContext = mock(SubjectContext.class);
    JsonObject response =
        jsonObject(
            """
            {
              "sterms#ontology_terms": {
                "buckets": [{
                  "key": "commerce.customer",
                  "doc_count": 7,
                  "top_hits#ontology_assets": {
                    "hits": {
                      "hits": [{
                        "_source": {
                          "id": "11111111-1111-1111-1111-111111111111",
                          "entityType": "table",
                          "name": "customers",
                          "fullyQualifiedName": "svc.db.schema.customers",
                          "serviceType": "Snowflake",
                          "service": {
                            "id": "22222222-2222-2222-2222-222222222222",
                            "type": "databaseService",
                            "name": "warehouse"
                          },
                          "columnNames": ["id", "email"]
                        }
                      }]
                    }
                  }
                }]
              }
            }
            """);
    when(searchRepository.aggregate(any(), any(), any(), any(), same(subjectContext)))
        .thenReturn(response);

    var result =
        inheritedFieldSearch.getAssetBucketsForTerms(
            List.of("Commerce.Customer"), 4, subjectContext);

    assertEquals(1, result.size());
    assertEquals("Commerce.Customer", result.getFirst().termFullyQualifiedName());
    assertEquals(7, result.getFirst().assetCount());
    assertEquals("customers", result.getFirst().assets().getFirst().getName());
    assertEquals("table", result.getFirst().assets().getFirst().getType());
    verify(searchRepository)
        .aggregate(
            any(),
            any(),
            org.mockito.ArgumentMatchers.argThat(
                aggregation ->
                    SearchAggregation.includedValues(aggregation.getAggregationTree().getValue())
                            .equals(List.of("commerce.customer"))
                        && GLOSSARY_ASSET_SORT_FIELD.equals(
                            aggregation
                                .getAggregationTree()
                                .getChildren()
                                .getFirst()
                                .getValue()
                                .get("sort_field"))
                        && GLOSSARY_ASSET_SORT_ORDER.equals(
                            aggregation
                                .getAggregationTree()
                                .getChildren()
                                .getFirst()
                                .getValue()
                                .get("sort_order"))),
            any(),
            same(subjectContext));
  }

  @Test
  void shouldBuildInheritedFieldQueriesWithExpectedDefaults() {
    InheritedFieldQuery domain = InheritedFieldQuery.forDomain("domain", 1, 2);
    InheritedFieldQuery tag = InheritedFieldQuery.forTag("tag", 3, 4);
    InheritedFieldQuery dataProduct = InheritedFieldQuery.forDataProduct("product", 5, 6);
    InheritedFieldQuery glossary = InheritedFieldQuery.forGlossaryTerm("term", 7, 8);
    InheritedFieldQuery team = InheritedFieldQuery.forTeam("team", 9, 10);
    InheritedFieldQuery user = InheritedFieldQuery.forUser("user", List.of("team1"), 11, 12);

    assertEquals("domains.fullyQualifiedName", domain.getFieldPath());
    assertTrue(domain.isSupportsHierarchy());
    assertEquals(InheritedFieldEntitySearch.QueryFilterType.DOMAIN_ASSETS, domain.getFilterType());
    assertEquals("tags.tagFQN", tag.getFieldPath());
    assertEquals(InheritedFieldEntitySearch.QueryFilterType.TAG_ASSETS, tag.getFilterType());
    assertEquals("dataProducts.id", dataProduct.getFieldPath());
    assertFalse(dataProduct.isIncludeDeleted());
    assertEquals("tags.tagFQN", glossary.getFieldPath());
    assertFalse(glossary.isSupportsHierarchy());
    assertEquals(GLOSSARY_ASSET_SORT_FIELD, glossary.getSortField());
    assertEquals(GLOSSARY_ASSET_SORT_ORDER, glossary.getSortOrder());
    assertEquals("owners.id", team.getFieldPath());
    assertEquals(InheritedFieldEntitySearch.QueryFilterType.OWNER_ASSETS, team.getFilterType());
    assertEquals(List.of("user", "team1"), user.getFieldValues());
    assertEquals(11, user.getFrom());
    assertEquals(12, user.getSize());
  }

  @Test
  void shouldRejectInvalidInheritedFieldQueries() {
    var missingFieldPath =
        org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> InheritedFieldQuery.builder().fieldValue("value").build());
    var missingValues =
        org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class,
            () -> InheritedFieldQuery.builder().fieldPath("owners.id").build());

    assertEquals("fieldPath is required", missingFieldPath.getMessage());
    assertEquals("Either fieldValue or fieldValues is required", missingValues.getMessage());
  }

  // Helper methods

  private Response mockESResponse(int total, int entityCount) {
    return mockESResponse(total, entityCount, 0);
  }

  private Response mockESResponse(int total, int entityCount, int fromOffset) {
    StringBuilder hits = new StringBuilder();

    for (int i = 0; i < entityCount; i++) {
      if (i > 0) hits.append(",");

      hits.append(
          String.format(
              """
              {
                "_source": {
                  "id": "%s",
                  "entityType": "table",
                  "name": "table_%d",
                  "fullyQualifiedName": "db.schema.table_%d"
                }
              }
              """,
              java.util.UUID.randomUUID(), fromOffset + i, fromOffset + i));
    }

    String responseBody =
        String.format(
            """
            {
              "hits": {
                "total": { "value": %d },
                "hits": [%s]
              }
            }
            """,
            total, hits);

    return Response.ok(responseBody).build();
  }

  private JsonObject jsonObject(String json) {
    return Json.createReader(new StringReader(json)).readObject();
  }
}

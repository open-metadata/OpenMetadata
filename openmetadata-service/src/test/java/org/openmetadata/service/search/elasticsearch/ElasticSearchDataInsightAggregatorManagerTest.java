package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch._types.mapping.Property;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.json.JsonData;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.dataInsight.DataInsightChartResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;

class ElasticSearchDataInsightAggregatorManagerTest {

  private static final String ENTITY_TYPE = "table";

  private SearchRepository previousSearchRepository;

  @BeforeEach
  void setUpSearchRepository() {
    previousSearchRepository = Entity.getSearchRepository();
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getClusterAlias()).thenReturn("");
    when(searchRepository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    Entity.setSearchRepository(searchRepository);
  }

  @AfterEach
  void restoreSearchRepository() {
    Entity.setSearchRepository(previousSearchRepository);
  }

  @Test
  void nestedSubtreeIsNotAdvertisedAsChartField() {
    List<String> names = catalogFieldNames();

    assertTrue(
        names.stream().noneMatch(name -> name.startsWith("owners")),
        "owners is nested: its children can be neither grouped on nor filtered -> " + names);
  }

  @Test
  void flatTwinAndObjectChildrenStayInTheCatalog() {
    List<String> names = catalogFieldNames();

    assertTrue(names.contains("ownerName"), "Flat ownerName twin must survive: " + names);
    assertTrue(names.contains("service.name.keyword"), "object children must survive: " + names);
    assertEquals(2, names.size(), names.toString());
  }

  @Test
  void aSharedFieldNameIsReportedForEveryTypeThatHasIt() {
    List<Map<String, String>> fields = new ArrayList<>();
    ElasticSearchDataInsightAggregatorManager.getFieldNames(
        dataAssetMapping(), "", fields, "table");
    ElasticSearchDataInsightAggregatorManager.getFieldNames(
        dataAssetMapping(), "", fields, "topic");

    // Deduplicating on the field name alone let the first type claim every shared name, so a type
    // whose fields were all already claimed advertised nothing at all.
    assertEquals(
        Set.of("table", "topic"),
        fields.stream().map(field -> field.get("entityType")).collect(Collectors.toSet()));
    assertEquals(
        2,
        fields.stream().filter(field -> "ownerName".equals(field.get("name"))).count(),
        "a name shared by two types must be reported once for each of them");
  }

  @Test
  void aFieldIsStillReportedOnlyOncePerType() {
    List<Map<String, String>> fields = new ArrayList<>();
    ElasticSearchDataInsightAggregatorManager.getFieldNames(
        dataAssetMapping(), "", fields, "table");
    ElasticSearchDataInsightAggregatorManager.getFieldNames(
        dataAssetMapping(), "", fields, "table");

    assertEquals(2, fields.size(), "dedup within a single type must still hold: " + fields);
  }

  @Test
  void theCatalogDoesNotDependOnTheOrderTypesAreVisited() {
    // The production loop iterates a Set.of, whose order is salted per JVM start, so an
    // order-sensitive catalog reports a different set of entity types on every restart.
    assertEquals(catalogKeys(List.of("table", "topic")), catalogKeys(List.of("topic", "table")));
  }

  @Test
  void mostViewedEntitiesTeamFilterUsesOwnerField() throws IOException {
    SearchRequest request =
        captureTeamFilterRequest(
            DataInsightChartResult.DataInsightChartType.MOST_VIEWED_ENTITIES,
            "Engineering",
            "web_analytic_entity_view_report_data_index");

    String query = request.query().toString();
    assertTrue(
        query.contains("data.owner"), "MostViewedEntities must filter on data.owner: " + query);
    assertFalse(
        query.contains("data.team"), "MostViewedEntities must not filter on data.team: " + query);
  }

  @Test
  void mostActiveUsersTeamFilterUsesTeamField() throws IOException {
    SearchRequest request =
        captureTeamFilterRequest(
            DataInsightChartResult.DataInsightChartType.MOST_ACTIVE_USERS,
            "Engineering",
            "web_analytic_user_activity_report_data_index");

    String query = request.query().toString();
    assertTrue(query.contains("data.team"), "MostActiveUsers must filter on data.team: " + query);
    assertFalse(
        query.contains("data.owner"), "MostActiveUsers must not filter on data.owner: " + query);
  }

  @Test
  void mostViewedEntitiesWithoutTeamOmitsFilter() throws IOException {
    SearchRequest request =
        captureTeamFilterRequest(
            DataInsightChartResult.DataInsightChartType.MOST_VIEWED_ENTITIES,
            null,
            "web_analytic_entity_view_report_data_index");

    String query = request.query().toString();
    assertFalse(query.contains("data.team"), "No team filter expected without team: " + query);
    assertFalse(query.contains("data.owner"), "No owner filter expected without team: " + query);
  }

  @Test
  void mostViewedEntitiesMultipleTeamsFilterOnOwner() throws IOException {
    SearchRequest request =
        captureTeamFilterRequest(
            DataInsightChartResult.DataInsightChartType.MOST_VIEWED_ENTITIES,
            "Engineering, Sales",
            "web_analytic_entity_view_report_data_index");

    String query = request.query().toString();
    assertTrue(query.contains("data.owner"), query);
    assertTrue(query.contains("Engineering"), query);
    assertTrue(query.contains("Sales"), query);
  }

  private static Set<String> catalogKeys(List<String> entityTypes) {
    List<Map<String, String>> fields = new ArrayList<>();
    entityTypes.forEach(
        entityType ->
            ElasticSearchDataInsightAggregatorManager.getFieldNames(
                dataAssetMapping(), "", fields, entityType));
    return fields.stream()
        .map(field -> field.get("entityType") + ":" + field.get("name"))
        .collect(Collectors.toSet());
  }

  private static List<String> catalogFieldNames() {
    List<Map<String, String>> fields = new ArrayList<>();
    ElasticSearchDataInsightAggregatorManager.getFieldNames(
        dataAssetMapping(), "", fields, ENTITY_TYPE);
    return fields.stream().map(field -> field.get("name")).toList();
  }

  /**
   * Builds a SearchRequest via the public {@code listDataInsightChartResult} path and captures it
   * before the (mock) response is processed. The mock response has no aggregations, so processing
   * throws — but the request was already built and sent to the client, which is all we verify.
   */
  @SuppressWarnings("unchecked")
  private SearchRequest captureTeamFilterRequest(
      DataInsightChartResult.DataInsightChartType chartType, String team, String dataReportIndex)
      throws IOException {
    ElasticsearchClient client = mock(ElasticsearchClient.class);
    SearchResponse<JsonData> response = mock(SearchResponse.class);
    when(client.search(any(SearchRequest.class), eq(JsonData.class))).thenReturn(response);
    ElasticSearchDataInsightAggregatorManager manager =
        new ElasticSearchDataInsightAggregatorManager(client);

    try {
      manager.listDataInsightChartResult(
          0L, 1L, null, team, chartType, 10, 0, "{}", dataReportIndex);
    } catch (Exception ignored) {
      // expected: mock response has no aggregations
    }

    ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
    verify(client).search(captor.capture(), eq(JsonData.class));
    return captor.getValue();
  }

  /** Mirrors the DI data-asset mapping: nested `owners`, flat `ownerName`, object `service`. */
  private static Map<String, Property> dataAssetMapping() {
    Property keyword = Property.of(property -> property.keyword(builder -> builder));
    Property owners =
        Property.of(
            property ->
                property.nested(
                    nested ->
                        nested
                            .properties("id", keyword)
                            .properties("name", keyword)
                            .properties("displayName", keyword)));
    Property service =
        Property.of(
            property ->
                property.object(
                    object ->
                        object.properties(
                            "name",
                            Property.of(
                                inner -> inner.text(text -> text.fields("keyword", keyword))))));
    return Map.of("owners", owners, "ownerName", keyword, "service", service);
  }
}

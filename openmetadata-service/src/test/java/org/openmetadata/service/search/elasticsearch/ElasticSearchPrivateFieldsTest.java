package org.openmetadata.service.search.elasticsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import es.co.elastic.clients.elasticsearch.ElasticsearchClient;
import es.co.elastic.clients.elasticsearch.core.SearchRequest;
import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import es.co.elastic.clients.elasticsearch.core.search.TotalHitsRelation;
import es.co.elastic.clients.json.JsonData;
import es.co.elastic.clients.json.jackson.JacksonJsonpMapper;
import es.co.elastic.clients.transport.ElasticsearchTransport;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.LineChart;
import org.openmetadata.schema.dataInsight.custom.LineChartMetric;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.nlq.NLQService;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;

/**
 * A search of users by a caller who may not read emails carries no email in what it returns and
 * does not match on one (ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads).
 */
class ElasticSearchPrivateFieldsTest {
  private static final String USER_INDEX = "user_search_index";
  private static final String EMAIL = "email";
  private static final JacksonJsonpMapper MAPPER = new JacksonJsonpMapper();
  private static SearchSettings searchSettings;

  private final List<SearchRequest> sent = new ArrayList<>();
  private MockedStatic<Entity> entity;
  private MockedStatic<SettingsCache> settings;
  private ElasticsearchClient client;

  @BeforeAll
  static void loadShippedSearchSettings() throws Exception {
    List<String> files =
        EntityUtil.getJsonDataResources(".*json/data/settings/searchSettings.json$");
    String json =
        CommonUtil.getResourceAsStream(EntityRepository.class.getClassLoader(), files.getFirst());
    searchSettings = JsonUtils.readValue(json, SearchSettings.class);
  }

  @BeforeEach
  void setUp() throws Exception {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getIndexOrAliasName(anyString())).thenAnswer(i -> i.getArgument(0));
    when(repository.getIndexNameWithoutAlias(anyString())).thenAnswer(i -> i.getArgument(0));
    when(repository.getIndexMapping(Entity.USER))
        .thenReturn(
            IndexMapping.builder()
                .indexName(USER_INDEX)
                .alias(Entity.USER)
                .parentAliases(List.of())
                .childAliases(List.of())
                .build());
    entity = mockStatic(Entity.class);
    entity.when(Entity::getSearchRepository).thenReturn(repository);
    settings = mockStatic(SettingsCache.class);
    settings
        .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
        .thenReturn(searchSettings);
    ElasticsearchTransport transport = mock(ElasticsearchTransport.class);
    when(transport.jsonpMapper()).thenReturn(MAPPER);
    client = mock(ElasticsearchClient.class);
    when(client._transport()).thenReturn(transport);
    when(client.search(any(SearchRequest.class), eq(JsonData.class)))
        .thenAnswer(
            invocation -> {
              sent.add(invocation.getArgument(0));
              return SearchResponse.of(
                  response ->
                      response
                          .took(1)
                          .timedOut(false)
                          .shards(shards -> shards.total(1).successful(1).failed(0))
                          .hits(
                              hits ->
                                  hits.total(t -> t.value(0).relation(TotalHitsRelation.Eq))
                                      .hits(List.of())));
            });
  }

  @AfterEach
  void tearDown() {
    settings.close();
    entity.close();
  }

  @Test
  void aUserSearchLeavesEmailOutAndOffTheQueryFieldsForCallersWhoMayNotReadIt() throws Exception {
    ElasticSearchSearchManager manager = new ElasticSearchSearchManager(client, null, "", null);

    manager.search(userSearch("jane@acme.com"), AccessScope.forUser(caller(false))).close();
    assertFalse(sent.isEmpty());
    for (SearchRequest request : sent) {
      assertEquals(List.of(EMAIL), request.source().filter().excludes());
      assertFalse(queryFields(json(request)).anyMatch(field -> field.startsWith(EMAIL)));
    }

    sent.clear();
    manager.search(userSearch("jane@acme.com"), AccessScope.forUser(caller(true))).close();
    assertTrue(sent.getFirst().source().filter().excludes().isEmpty());
    assertTrue(queryFields(json(sent.getFirst())).anyMatch(field -> field.startsWith(EMAIL)));
  }

  @Test
  void offsetUserSearchSelectsFieldsAccordingToTheReader() throws Exception {
    ElasticSearchSearchManager manager = new ElasticSearchSearchManager(client, null, "", null);
    for (boolean admin : List.of(false, true)) {
      manager.listWithOffset(
          null,
          10,
          0,
          USER_INDEX,
          new SearchSortFilter(null, null, null, null),
          "reader",
          null,
          AccessScope.forUser(caller(admin)),
          List.of());
      var fields = queryFields(json(sent.getLast())).toList();
      assertFalse(fields.isEmpty());
      assertEquals(
          admin, fields.stream().anyMatch(field -> field.startsWith(EMAIL)), fields.toString());
    }
  }

  @Test
  void aFieldQueryOnUsersLeavesEmailOutForCallersWhoMayNotReadIt() throws Exception {
    ElasticSearchSearchManager manager = new ElasticSearchSearchManager(client, null, "", null);

    manager
        .searchByField(
            "name.keyword", "*", USER_INDEX, false, 0, 10, AccessScope.forUser(caller(false)))
        .close();
    assertEquals(List.of(EMAIL), sent.getLast().source().filter().excludes());

    manager
        .searchByField(
            "name.keyword", "*", USER_INDEX, false, 0, 10, AccessScope.forUser(caller(true)))
        .close();
    assertNull(sent.getLast().source());
  }

  @Test
  void aUserAggregationKeepsEmailOutOfTopHitsAndItsTextOffEmailFields() throws Exception {
    new ElasticSearchAggregationManager(client)
        .aggregate(userAggregation(), AccessScope.forUser(caller(false)))
        .close();
    JsonNode json = json(sent.getLast());

    assertFalse(json.findValues("top_hits").isEmpty());
    for (JsonNode topHits : json.findValues("top_hits")) {
      assertEquals(EMAIL, topHits.at("/_source/excludes/0").asText(), topHits.toString());
    }
    for (JsonNode queryString : json.findValues("query_string")) {
      assertFalse(queryString.path("fields").isEmpty(), "searches every field: " + queryString);
    }
    assertFalse(queryFields(json).anyMatch(field -> field.startsWith(EMAIL)));

    new ElasticSearchAggregationManager(client)
        .aggregate(userAggregation(), AccessScope.forUser(caller(true)))
        .close();
    assertTrue(json(sent.getLast()).at("/aggregations").toString().contains("\"includes\""));
    assertFalse(json(sent.getLast()).at("/aggregations").toString().contains("\"" + EMAIL + "\""));
  }

  @Test
  void anNlqTranslationNamingEmailRunsAsKeywordSearchForCallersWhoMayNotReadIt() throws Exception {
    NLQService nlqService = mock(NLQService.class);
    when(nlqService.transformNaturalLanguageQuery(any(), any()))
        .thenReturn("{\"query\":{\"prefix\":{\"email.keyword\":\"j\"}}}");
    ElasticSearchSearchManager manager =
        new ElasticSearchSearchManager(client, null, "", nlqService);

    manager
        .searchWithNLQ(
            userSearch("users whose email starts with j"), AccessScope.forUser(caller(false)))
        .close();
    assertFalse(sent.isEmpty());
    for (SearchRequest request : sent) {
      assertFalse(json(request).toString().contains("email.keyword"), json(request).toString());
    }

    sent.clear();
    manager
        .searchWithNLQ(
            userSearch("users whose email starts with j"), AccessScope.forUser(caller(true)))
        .close();
    assertTrue(json(sent.getFirst()).toString().contains("email.keyword"));
  }

  @Test
  void treeAggregationsExcludeEmailFromTopHitsForNonAdminCallers() throws Exception {
    ElasticSearchAggregationManager manager = new ElasticSearchAggregationManager(client);
    SearchAggregationNode root = SearchAggregation.terms("byName", "name.keyword");
    root.addChild(SearchAggregation.topHits("sample", 1, "name.keyword", "asc"));
    SearchAggregation aggregation = SearchAggregation.fromTree(root);

    manager.aggregate("*", USER_INDEX, aggregation, null, AccessScope.forUser(caller(false)));
    String nonAdminAgg = json(sent.getLast()).at("/aggregations").toString();
    assertTrue(nonAdminAgg.contains("\"excludes\":[\"email\"]"), nonAdminAgg);

    manager.genericAggregation("*", USER_INDEX, aggregation, AccessScope.forUser(caller(false)));
    String nonAdminGeneric = json(sent.getLast()).at("/aggregations").toString();
    assertTrue(nonAdminGeneric.contains("\"excludes\":[\"email\"]"), nonAdminGeneric);

    manager.aggregate("*", USER_INDEX, aggregation, null, AccessScope.forUser(caller(true)));
    String adminAgg = json(sent.getLast()).at("/aggregations").toString();
    assertFalse(adminAgg.contains("\"email\""), adminAgg);
  }

  private static org.openmetadata.schema.search.SearchRequest userSearch(String query) {
    return new org.openmetadata.schema.search.SearchRequest()
        .withQuery(query)
        .withIndex(USER_INDEX)
        .withFrom(0)
        .withSize(10)
        .withFetchSource(true)
        .withDeleted(false)
        .withSortFieldParam("_score")
        .withSortOrder("desc");
  }

  @Test
  void unqualifiedAggregationQueriesAndFiltersUseConfiguredNonPrivateFields() throws Exception {
    ElasticSearchAggregationManager manager = new ElasticSearchAggregationManager(client, null);
    SearchAggregation termsAgg =
        SearchAggregation.fromTree(SearchAggregation.terms("byName", "name.keyword"));

    manager.aggregate(
        "alice@example.com",
        USER_INDEX,
        termsAgg,
        "bob@example.com",
        AccessScope.forUser(caller(false)));
    JsonNode aggRequest = json(sent.getLast());
    assertTrue(
        queryFields(aggRequest).findAny().isPresent(),
        "Unqualified query/filter must expand to explicit non-private fields: " + aggRequest);
    assertTrue(
        queryFields(aggRequest).noneMatch(f -> f.startsWith(EMAIL)),
        "Unqualified query/filter must not search email: " + aggRequest);

    manager.genericAggregation(
        "alice@example.com", USER_INDEX, termsAgg, AccessScope.forUser(caller(false)));
    JsonNode genericRequest = json(sent.getLast());
    assertTrue(
        queryFields(genericRequest).findAny().isPresent(),
        "Unqualified genericAggregation query must expand to explicit non-private fields: "
            + genericRequest);
    assertTrue(
        queryFields(genericRequest).noneMatch(f -> f.startsWith(EMAIL)),
        "Unqualified genericAggregation query must not search email: " + genericRequest);
  }

  @Test
  void liveDataInsightChartRefusesPrivateAxisAndFormulaForNonAdminHumanButAllowsAdminAndBot()
      throws Exception {
    ElasticSearchDataInsightAggregatorManager manager =
        new ElasticSearchDataInsightAggregatorManager(client, null);

    DataInsightCustomChart privateAxisChart =
        new DataInsightCustomChart()
            .withName("user_emails")
            .withChartDetails(
                JsonUtils.convertValue(
                    new LineChart()
                        .withSearchIndex(USER_INDEX)
                        .withxAxisField("email.keyword")
                        .withMetrics(List.of(new LineChartMetric().withFormula("count(k='id')"))),
                    java.util.LinkedHashMap.class));
    DataInsightCustomChart unqualifiedFormulaChart =
        new DataInsightCustomChart()
            .withName("user_email_probe")
            .withChartDetails(
                JsonUtils.convertValue(
                    new LineChart()
                        .withSearchIndex(USER_INDEX)
                        .withxAxisField("name.keyword")
                        .withMetrics(
                            List.of(
                                new LineChartMetric()
                                    .withFormula("count(k='id', q='alice@example.com')"))),
                    java.util.LinkedHashMap.class));

    DataInsightCustomChart mixedClauseFormulaChart =
        new DataInsightCustomChart()
            .withName("user_email_mixed_clause_probe")
            .withChartDetails(
                JsonUtils.convertValue(
                    new LineChart()
                        .withSearchIndex(USER_INDEX)
                        .withxAxisField("name.keyword")
                        .withMetrics(
                            List.of(
                                new LineChartMetric()
                                    .withFormula(
                                        "count(k='id', q='name:unlikely OR \"target@example.com\"')"))),
                    java.util.LinkedHashMap.class));
    DataInsightCustomChart quotedColonFormulaChart =
        new DataInsightCustomChart()
            .withName("user_email_quoted_colon_probe")
            .withChartDetails(
                JsonUtils.convertValue(
                    new LineChart()
                        .withSearchIndex(USER_INDEX)
                        .withxAxisField("name.keyword")
                        .withMetrics(
                            List.of(
                                new LineChartMetric()
                                    .withFormula(
                                        "count(k='id', q='\"mailto:target@example.com\"')"))),
                    java.util.LinkedHashMap.class));
    DataInsightCustomChart spacelessOrFormulaChart =
        new DataInsightCustomChart()
            .withName("user_email_spaceless_or_probe")
            .withChartDetails(
                JsonUtils.convertValue(
                    new LineChart()
                        .withSearchIndex(USER_INDEX)
                        .withxAxisField("name.keyword")
                        .withMetrics(
                            List.of(
                                new LineChartMetric()
                                    .withFormula(
                                        "count(k='id', q='name:unlikely||target@example.com')"))),
                    java.util.LinkedHashMap.class));
    DataInsightCustomChart qualifiedFormulaChart =
        new DataInsightCustomChart()
            .withName("user_qualified_count")
            .withChartDetails(
                JsonUtils.convertValue(
                    new LineChart()
                        .withSearchIndex(USER_INDEX)
                        .withxAxisField("name.keyword")
                        .withMetrics(
                            List.of(
                                new LineChartMetric()
                                    .withFormula(
                                        "count(k='id', q='deleted:false AND name:(alice OR \"bob:1\")')"))),
                    java.util.LinkedHashMap.class));

    assertThrows(
        SearchException.class,
        () ->
            manager.buildDIChart(
                privateAxisChart, 0L, 1000L, true, AccessScope.forUser(caller(false))));
    assertThrows(
        SearchException.class,
        () ->
            manager.buildDIChart(
                unqualifiedFormulaChart, 0L, 1000L, true, AccessScope.forUser(caller(false))));
    assertThrows(
        SearchException.class,
        () ->
            manager.buildDIChart(
                mixedClauseFormulaChart, 0L, 1000L, true, AccessScope.forUser(caller(false))));
    assertThrows(
        SearchException.class,
        () ->
            manager.buildDIChart(
                quotedColonFormulaChart, 0L, 1000L, true, AccessScope.forUser(caller(false))));
    assertThrows(
        SearchException.class,
        () ->
            manager.buildDIChart(
                spacelessOrFormulaChart, 0L, 1000L, true, AccessScope.forUser(caller(false))));
    assertTrue(sent.isEmpty(), "Refused DI charts must not query Elasticsearch");

    // Fully field-qualified formula query on non-private fields is allowed for non-admin
    manager.buildDIChart(
        qualifiedFormulaChart, 0L, 1000L, true, AccessScope.forUser(caller(false)));
    assertEquals(1, sent.size());

    // Admin and bot callers preserve exemption
    manager.buildDIChart(privateAxisChart, 0L, 1000L, true, AccessScope.forUser(caller(true)));
    SubjectContext bot = mock(SubjectContext.class);
    when(bot.isAdmin()).thenReturn(false);
    when(bot.isBot()).thenReturn(true);
    manager.buildDIChart(privateAxisChart, 0L, 1000L, true, AccessScope.forUser(bot));
    assertEquals(3, sent.size());
  }

  @Test
  void deepPaginationMergesMandatorySourceExcludesAfterFilterOverridesSource() throws Exception {
    ElasticSearchSearchManager manager = new ElasticSearchSearchManager(client, null, "", null);
    String overrideFilter = "{\"_source\":{\"include\":[\"*\"],\"exclude\":[\"description\"]}}";

    manager.listWithDeepPagination(
        USER_INDEX,
        null,
        overrideFilter,
        new String[] {"name"},
        new SearchSortFilter(null, null, null, null),
        10,
        null,
        AccessScope.forUser(caller(false)));

    SearchRequest request = sent.getLast();
    assertEquals(List.of("*"), request.source().filter().includes());
    assertTrue(
        request.source().filter().excludes().contains("description"),
        "Caller excludes must be preserved: " + request.source().filter().excludes());
    assertTrue(
        request.source().filter().excludes().contains(EMAIL),
        "Mandatory email exclusion must survive filter _source override: "
            + request.source().filter().excludes());
  }

  private static AggregationRequest userAggregation() {
    return new AggregationRequest()
        .withIndex(USER_INDEX)
        .withFieldName("name.keyword")
        .withFieldValue("")
        .withQuery("jane@acme.com")
        .withSourceFields(List.of("*"))
        .withSize(10);
  }

  /** Every field a full-text clause of the request searches, boosts included. */
  private static Stream<String> queryFields(JsonNode json) {
    List<String> fields = new ArrayList<>();
    json.findValues("fields").stream()
        .filter(JsonNode::isArray)
        .forEach(array -> array.forEach(field -> fields.add(field.asText())));
    return fields.stream();
  }

  private static JsonNode json(SearchRequest request) throws Exception {
    StringWriter writer = new StringWriter();
    try (var generator = MAPPER.jsonProvider().createGenerator(writer)) {
      request.serialize(generator, MAPPER);
    }
    return JsonUtils.readTree(writer.toString());
  }

  private static SubjectContext caller(boolean admin) {
    User user = new User().withId(UUID.randomUUID()).withName("analyst").withRoles(List.of());
    SubjectContext subjectContext = mock(SubjectContext.class);
    when(subjectContext.isAdmin()).thenReturn(admin);
    when(subjectContext.isBot()).thenReturn(false);
    when(subjectContext.user()).thenReturn(user);
    return subjectContext;
  }
}

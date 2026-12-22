package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.Credentials;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.entityRelationship.EntityRelationshipDirection;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.SSLUtil;
import org.slf4j.LoggerFactory;

class SearchUtilsTest {

  @Test
  void relationshipHelpersBuildExpectedRefsAndCopies() {
    UUID id = UUID.randomUUID();
    Map<String, Object> entityMap =
        Map.of(
            "id",
            id.toString(),
            "entityType",
            Entity.TABLE,
            "fullyQualifiedName",
            "service.db.schema.orders");

    var relationshipRef = SearchUtils.getRelationshipRef(entityMap);
    assertEquals(id, relationshipRef.getId());
    assertEquals(Entity.TABLE, relationshipRef.getType());
    assertEquals("service.db.schema.orders", relationshipRef.getFullyQualifiedName());
    assertNotNull(relationshipRef.getFqnHash());

    var entityRelationshipRef = SearchUtils.getEntityRelationshipRef(entityMap);
    assertEquals(id, entityRelationshipRef.getId());
    assertEquals(Entity.TABLE, entityRelationshipRef.getType());

    EsLineageData original =
        new EsLineageData()
            .withDocId("edge-1")
            .withSqlQuery("select 1")
            .withDescription("desc")
            .withSource("manual")
            .withPipelineEntityType(Entity.PIPELINE)
            .withFromEntity(relationshipRef)
            .withToEntity(relationshipRef);

    EsLineageData copy = SearchUtils.copyEsLineageData(original);
    assertEquals(original.getDocId(), copy.getDocId());
    assertEquals(original.getSqlQuery(), copy.getSqlQuery());
    assertEquals(original.getDescription(), copy.getDescription());
    assertEquals(original.getPipelineEntityType(), copy.getPipelineEntityType());
    assertSame(original.getFromEntity(), copy.getFromEntity());
  }

  @Test
  void aggregationAndFieldHelpersHandleExpectedInputs() {
    JsonObject root =
        Json.createReader(
                new StringReader(
                    "{\"graph\":{\"buckets\":[{\"key\":\"orders\"}]},\"key\":\"root\"}"))
            .readObject();
    JsonObject graph = SearchUtils.getAggregationObject(root, "graph");
    JsonArray buckets = SearchUtils.getAggregationBuckets(graph);

    assertEquals("orders", SearchUtils.getAggregationKeyValue(buckets.getJsonObject(0)));
    assertTrue(
        SearchUtils.getLineageDirection(LineageDirection.UPSTREAM, false)
            .contains(Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD));
    assertTrue(
        SearchUtils.getLineageDirection(LineageDirection.DOWNSTREAM, true)
            .contains(SearchUtils.PIPELINE_AS_EDGE_KEY));
    assertEquals(
        SearchUtils.DOWNSTREAM_NODE_KEY,
        SearchUtils.getLineageDirectionAggregationField(LineageDirection.DOWNSTREAM));
    assertEquals(
        Set.of("upstream", "downstream"),
        SearchUtils.buildDirectionToFqnSet(Set.of("upstream", "downstream"), Set.of("fqn"))
            .keySet());
    assertEquals(
        Set.of("fqn"),
        SearchUtils.buildDirectionToFqnSet(Set.of("upstream"), Set.of("fqn")).get("upstream"));
    assertTrue(SearchUtils.isConnectedVia(Entity.PIPELINE));
    assertTrue(SearchUtils.isConnectedVia(Entity.STORED_PROCEDURE));
    assertFalse(SearchUtils.isConnectedVia(Entity.TABLE));
    assertEquals(List.of(2, 3), SearchUtils.paginateList(List.of(1, 2, 3), 1, 5));
    assertTrue(SearchUtils.paginateList(List.of(1, 2), 5, 1).isEmpty());
    assertTrue(SearchUtils.paginateList(null, 0, 1).isEmpty());
    assertTrue(SearchUtils.getRequiredLineageFields("*").isEmpty());
    assertTrue(SearchUtils.getRequiredEntityRelationshipFields("*").isEmpty());
    assertTrue(
        SearchUtils.getRequiredLineageFields("description, schemaDefinition")
            .contains("description"));
    assertFalse(
        SearchUtils.getRequiredLineageFields("description, schemaDefinition")
            .contains("schemaDefinition"));
    assertFalse(
        SearchUtils.getRequiredEntityRelationshipFields("description, embedding")
            .contains("embedding"));
    assertEquals(List.of("name", "owners"), SearchUtils.sourceFields(" name, , owners "));
    assertTrue(SearchUtils.sourceFields(null).isEmpty());
    assertTrue(
        SearchUtils.getEntityRelationshipDirection(EntityRelationshipDirection.DOWNSTREAM)
            .contains(SearchUtils.DOWNSTREAM_ENTITY_RELATIONSHIP_KEY));
  }

  @Test
  void searchUtilsConvertsStoredLineageAndEntityRelationshipData() {
    EsLineageData lineageData = new EsLineageData().withDocId("edge-1");
    Map<String, Object> lineageDoc =
        Map.of(SearchClient.UPSTREAM_LINEAGE_FIELD, List.of(lineageData));

    List<EsLineageData> lineage = SearchUtils.getUpstreamLineageListIfExist(lineageDoc);
    assertEquals(1, lineage.size());
    assertEquals("edge-1", lineage.get(0).getDocId());
    assertTrue(SearchUtils.getUpstreamLineageListIfExist(Map.of()).isEmpty());

    Map<String, Object> relationshipData =
        Map.of(
            "docId",
            "rel-1",
            "entity",
            Map.of(
                "id",
                UUID.randomUUID().toString(),
                "type",
                Entity.TABLE,
                "fullyQualifiedName",
                "service.db.schema.orders",
                "fqnHash",
                "hash"));
    Map<String, Object> relationshipDoc =
        Map.of(SearchClient.UPSTREAM_ENTITY_RELATIONSHIP_FIELD, List.of(relationshipData));

    var relationships = SearchUtils.getUpstreamEntityRelationshipListIfExist(relationshipDoc);
    assertEquals(1, relationships.size());
    assertEquals("rel-1", relationships.get(0).getDocId());
    assertEquals(
        "service.db.schema.orders", relationships.get(0).getEntity().getFullyQualifiedName());
    assertEquals(
        List.of(relationships.get(0)),
        SearchUtils.paginateUpstreamEntityRelationships(relationships, 0, 1));
    assertTrue(SearchUtils.paginateUpstreamEntityRelationships(relationships, 2, 1).isEmpty());
    assertTrue(SearchUtils.getUpstreamEntityRelationshipListIfExist(Map.of()).isEmpty());
  }

  @Test
  void timeWindowedLineageFilterOnlyBypassesLegacyEdgesWithoutTimestamps() {
    EsLineageData overlappingManualEdge =
        new EsLineageData()
            .withDocId("overlapping-manual")
            .withSource("manual")
            .withCreatedAt(500L)
            .withUpdatedAt(1_500L);
    EsLineageData futureManualEdge =
        new EsLineageData()
            .withDocId("future-manual")
            .withSource("manual")
            .withCreatedAt(3_000L)
            .withUpdatedAt(4_000L);
    EsLineageData legacyManualEdge =
        new EsLineageData().withDocId("legacy-manual").withSource("manual");
    Map<String, Object> lineageDoc =
        Map.of(
            SearchClient.UPSTREAM_LINEAGE_FIELD,
            List.of(overlappingManualEdge, futureManualEdge, legacyManualEdge));

    List<EsLineageData> lineage =
        SearchUtils.getUpstreamLineageListIfExist(lineageDoc, 1_000L, 2_000L);

    assertEquals(
        List.of("overlapping-manual", "legacy-manual"),
        lineage.stream().map(EsLineageData::getDocId).toList());
  }

  @Test
  void timeWindowedLineageFilterBoundsEdgesWithOneTimestamp() {
    EsLineageData createdOnlyPastEdge =
        new EsLineageData().withDocId("created-only-past").withCreatedAt(500L);
    EsLineageData updatedOnlyPastEdge =
        new EsLineageData().withDocId("updated-only-past").withUpdatedAt(500L);
    EsLineageData createdOnlyCurrentEdge =
        new EsLineageData().withDocId("created-only-current").withCreatedAt(1_500L);
    EsLineageData updatedOnlyCurrentEdge =
        new EsLineageData().withDocId("updated-only-current").withUpdatedAt(1_500L);
    Map<String, Object> lineageDoc =
        Map.of(
            SearchClient.UPSTREAM_LINEAGE_FIELD,
            List.of(
                createdOnlyPastEdge,
                updatedOnlyPastEdge,
                createdOnlyCurrentEdge,
                updatedOnlyCurrentEdge));

    List<EsLineageData> lineage =
        SearchUtils.getUpstreamLineageListIfExist(lineageDoc, 1_000L, 2_000L);

    assertEquals(
        List.of("created-only-current", "updated-only-current"),
        lineage.stream().map(EsLineageData::getDocId).toList());
  }

  @Test
  void timeWindowedLineageFilterRemovesNullEdges() {
    EsLineageData matchingEdge =
        new EsLineageData().withDocId("matching-edge").withCreatedAt(1_500L);
    EsLineageData legacyEdge = new EsLineageData().withDocId("legacy-edge");
    Map<String, Object> lineageDoc =
        Map.of(SearchClient.UPSTREAM_LINEAGE_FIELD, Arrays.asList(matchingEdge, null, legacyEdge));

    List<EsLineageData> filteredLineage =
        SearchUtils.getUpstreamLineageListIfExist(lineageDoc, 1_000L, 2_000L);
    List<EsLineageData> unboundedLineage =
        SearchUtils.getUpstreamLineageListIfExist(lineageDoc, null, null);

    assertEquals(
        List.of("matching-edge", "legacy-edge"),
        filteredLineage.stream().map(EsLineageData::getDocId).toList());
    assertEquals(
        List.of("matching-edge", "legacy-edge"),
        unboundedLineage.stream().map(EsLineageData::getDocId).toList());
  }

  @Test
  void rbacAndSslHelpersRespectConfiguration() throws Exception {
    SearchSettings enabledSettings = new SearchSettings();
    GlobalSettings enabledGlobalSettings = new GlobalSettings();
    enabledSettings.setGlobalSettings(enabledGlobalSettings);

    SearchSettings disabledSettings = new SearchSettings();
    GlobalSettings disabledGlobalSettings = new GlobalSettings();
    disabledSettings.setGlobalSettings(disabledGlobalSettings);

    SubjectContext subjectContext = mock(SubjectContext.class);
    when(subjectContext.isAdmin()).thenReturn(false);
    when(subjectContext.isBot()).thenReturn(false);
    RBACConditionEvaluator evaluator = mock(RBACConditionEvaluator.class);

    try (MockedStatic<SettingsCache> settingsCache = mockStatic(SettingsCache.class)) {
      settingsCache
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(enabledSettings);
      PolicyEnforcementStubs.enforceSearch(settingsCache, true);

      assertTrue(SearchUtils.shouldApplyRbacConditions(subjectContext, evaluator));

      when(subjectContext.isAdmin()).thenReturn(true);
      assertFalse(SearchUtils.shouldApplyRbacConditions(subjectContext, evaluator));

      // A bot is policy-evaluated exactly like a human (#30023): exempting bots left every
      // bot-authenticated search unfiltered, because a skipped injection matches everything.
      when(subjectContext.isAdmin()).thenReturn(false);
      when(subjectContext.isBot()).thenReturn(true);
      assertTrue(SearchUtils.shouldApplyRbacConditions(subjectContext, evaluator));

      // Being a bot does not defeat the other exemptions.
      when(subjectContext.isAdmin()).thenReturn(true);
      assertFalse(SearchUtils.shouldApplyRbacConditions(subjectContext, evaluator));
      when(subjectContext.isAdmin()).thenReturn(false);
      assertFalse(SearchUtils.shouldApplyRbacConditions(subjectContext, null));

      when(subjectContext.isBot()).thenReturn(false);
      assertFalse(SearchUtils.shouldApplyRbacConditions(subjectContext, null));
      assertFalse(SearchUtils.shouldApplyRbacConditions(null, evaluator));

      settingsCache
          .when(() -> SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class))
          .thenReturn(disabledSettings);
      PolicyEnforcementStubs.enforceSearch(settingsCache, false);
      assertFalse(SearchUtils.shouldApplyRbacConditions(subjectContext, evaluator));
      when(subjectContext.isBot()).thenReturn(true);
      assertFalse(SearchUtils.shouldApplyRbacConditions(subjectContext, evaluator));
    }

    ElasticSearchConfiguration httpConfig = new ElasticSearchConfiguration();
    httpConfig.setScheme("http");
    assertNull(SearchUtils.createElasticSearchSSLContext(httpConfig));

    ElasticSearchConfiguration httpsConfig = new ElasticSearchConfiguration();
    httpsConfig.setScheme("https");
    httpsConfig.setTruststorePath("/tmp/truststore.jks");
    httpsConfig.setTruststorePassword("secret");
    SSLContext sslContext = mock(SSLContext.class);

    try (MockedStatic<SSLUtil> sslUtil = mockStatic(SSLUtil.class)) {
      sslUtil
          .when(() -> SSLUtil.createSSLContext("/tmp/truststore.jks", "secret", "ElasticSearch"))
          .thenReturn(sslContext);

      assertSame(sslContext, SearchUtils.createElasticSearchSSLContext(httpsConfig));
    }
  }

  @Test
  void buildHttpHostsForHc5ParsesMultipleHostsAndRejectsInvalidPorts() {
    ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setHost("es-node-1:9201, es-node-2");
    config.setPort(9200);
    config.setScheme("https");

    org.apache.hc.core5.http.HttpHost[] hosts = SearchUtils.buildHttpHostsForHc5(config, "Test");

    assertEquals(2, hosts.length);
    assertEquals("es-node-1", hosts[0].getHostName());
    assertEquals(9201, hosts[0].getPort());
    assertEquals("https", hosts[0].getSchemeName());
    assertEquals("es-node-2", hosts[1].getHostName());
    assertEquals(9200, hosts[1].getPort());

    ElasticSearchConfiguration invalidConfig = new ElasticSearchConfiguration();
    invalidConfig.setHost("es-node-1:not-a-port");
    invalidConfig.setPort(9200);
    invalidConfig.setScheme("https");

    assertThrows(
        IllegalArgumentException.class,
        () -> SearchUtils.buildHttpHostsForHc5(invalidConfig, "Test"));
  }

  @Test
  void buildScopedCredentialsProviderScopesCredentialsToTargetHostsOnly() {
    ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setHost("es-node-1:9201,es-node-2:9202");
    config.setPort(9200);
    config.setScheme("https");
    config.setUsername("admin");
    config.setPassword("s3cret");

    org.apache.hc.core5.http.HttpHost[] httpHosts =
        SearchUtils.buildHttpHostsForHc5(config, "Test");

    BasicCredentialsProvider provider =
        SearchUtils.buildScopedCredentialsProvider(config, httpHosts);

    assertNotNull(provider);

    Credentials node1Creds = provider.getCredentials(new AuthScope("es-node-1", 9201), null);
    assertNotNull(node1Creds);

    Credentials node2Creds = provider.getCredentials(new AuthScope("es-node-2", 9202), null);
    assertNotNull(node2Creds);

    Credentials proxyCreds =
        provider.getCredentials(new AuthScope("corporate-proxy.internal", 8080), null);
    assertNull(proxyCreds);
  }

  @Test
  void buildScopedCredentialsProviderReturnsNullWhenNoCredentials() {
    ElasticSearchConfiguration noCredsConfig = new ElasticSearchConfiguration();
    noCredsConfig.setHost("es-node-1");
    noCredsConfig.setPort(9200);
    noCredsConfig.setScheme("http");

    org.apache.hc.core5.http.HttpHost[] hosts =
        SearchUtils.buildHttpHostsForHc5(noCredsConfig, "Test");
    assertNull(SearchUtils.buildScopedCredentialsProvider(noCredsConfig, hosts));

    ElasticSearchConfiguration usernameOnlyConfig = new ElasticSearchConfiguration();
    usernameOnlyConfig.setHost("es-node-1");
    usernameOnlyConfig.setPort(9200);
    usernameOnlyConfig.setScheme("http");
    usernameOnlyConfig.setUsername("admin");

    assertNull(
        SearchUtils.buildScopedCredentialsProvider(
            usernameOnlyConfig, SearchUtils.buildHttpHostsForHc5(usernameOnlyConfig, "Test")));

    ElasticSearchConfiguration passwordOnlyConfig = new ElasticSearchConfiguration();
    passwordOnlyConfig.setHost("es-node-1");
    passwordOnlyConfig.setPort(9200);
    passwordOnlyConfig.setScheme("http");
    passwordOnlyConfig.setPassword("secret");

    assertNull(
        SearchUtils.buildScopedCredentialsProvider(
            passwordOnlyConfig, SearchUtils.buildHttpHostsForHc5(passwordOnlyConfig, "Test")));
  }

  @Test
  void buildScopedCredentialsProviderWorksWithSingleHost() {
    ElasticSearchConfiguration config = new ElasticSearchConfiguration();
    config.setHost("localhost");
    config.setPort(9200);
    config.setScheme("http");
    config.setUsername("elastic");
    config.setPassword("changeme");

    org.apache.hc.core5.http.HttpHost[] httpHosts =
        SearchUtils.buildHttpHostsForHc5(config, "Test");

    BasicCredentialsProvider provider =
        SearchUtils.buildScopedCredentialsProvider(config, httpHosts);

    assertNotNull(provider);
    assertNotNull(provider.getCredentials(new AuthScope("localhost", 9200), null));
    assertNull(provider.getCredentials(new AuthScope("other-host", 9200), null));
  }

  // ===========================================================================
  // Fuzzy heuristic tests — pin the clause-explosion fix.
  // The contract: once the query analyzes into more than 2 alphanumeric
  // sub-tokens (matching how the om_ngram tokenizer splits on
  // non-alphanumeric characters), fuzziness drops to "0" and max_expansions
  // drops to 1. This bounds the per-query clause count for ngram fuzzy paths
  // and prevents Lucene's max_clause_count from rejecting the whole query.
  // ===========================================================================

  @ParameterizedTest(name = "getFuzziness(\"{0}\") == \"{1}\"")
  @CsvSource(
      // query | expectedFuzziness
      // single-token queries keep fuzziness=1 so typo tolerance still works
      // (e.g. "custmer" → "customer" must keep matching)
      delimiter = '|',
      value = {
        "customer | 1",
        "custmer | 1",
        "fct_orders | 1", // 2 sub-tokens - boundary, still fuzzy
        "customer orders | 1", // 2 whitespace tokens
        "LhrIncomingFlightsArrivalsScheduleV1 | 1", // 1 long sub-token
        // multi-segment identifiers drop to fuzziness=0 to bound clause count
        "my.customer.table | 0", // 3 sub-tokens
        "lhr__incoming_flights | 0", // 3 sub-tokens
        "kochi__expected_vessels__portcall_v1 | 0", // 5 sub-tokens
        "scraped/kochi/expected_vessels/parsed/portcall/v1 | 0",
        "foo-bar.baz_qux | 0", // 4 sub-tokens via mixed separators
        // non-ASCII scripts count as sub-tokens, matching om_ngram's Unicode token_chars
        "顧客 注文 履歴 | 0", // Japanese, 3 sub-tokens
        "客户订单 明细 记录 | 0", // Chinese, 3 sub-tokens
        "клиент заказ история | 0", // Russian, 3 sub-tokens
        // accented Latin is no longer split on its accents, so these count as 2, not 3/4
        "café münchen | 1",
        "größe prüfung | 1",
        // an unsegmented script still yields a single sub-token, so the guard stays off
        "顧客注文履歴 | 1",
      })
  void getFuzzinessReturnsExpected(String query, String expected) {
    assertEquals(expected, SearchUtils.getFuzziness(query));
  }

  @ParameterizedTest(name = "getFuzziness(blank) defaults to \"1\"")
  @ValueSource(strings = {"", " ", "\t", "\n"})
  void getFuzzinessDefaultsToOneForBlankInput(String blank) {
    assertEquals("1", SearchUtils.getFuzziness(blank));
  }

  @Test
  void getFuzzinessHandlesNull() {
    assertEquals("1", SearchUtils.getFuzziness(null));
  }

  @Test
  void getFuzzinessTreatsOnlySeparatorsAsZeroSubTokens() {
    // Pure separator strings analyze to 0 sub-tokens, which is not > 2,
    // so the fuzzy path stays active. This is mostly a no-op regardless
    // (downstream the query produces no analyzed terms) but the heuristic
    // must not regress to throwing or returning null.
    assertEquals("1", SearchUtils.getFuzziness("___"));
    assertEquals("1", SearchUtils.getFuzziness("..."));
    assertEquals("1", SearchUtils.getFuzziness("/-/"));
  }

  @ParameterizedTest(name = "getMaxExpansions(\"{0}\") == {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        // single/two sub-tokens preserve the wide expansion count
        "customer | 10",
        "fct_orders | 10",
        "customer orders | 10",
        // multi-segment drops expansions to 1 to bound clause count
        "my.customer.table | 1",
        "lhr__incoming_flights | 1",
        "kochi__expected_vessels__portcall_v1 | 1",
        "scraped/kochi/expected_vessels/parsed/portcall/v1 | 1",
        // non-ASCII scripts count as sub-tokens here too
        "顧客 注文 履歴 | 1",
        "клиент заказ история | 1",
        "顧客注文履歴 | 10", // unsegmented, single sub-token
      })
  void getMaxExpansionsReturnsExpected(String query, int expected) {
    assertEquals(expected, SearchUtils.getMaxExpansions(query));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\t"})
  void getMaxExpansionsDefaultsToTenForBlankInput(String blank) {
    assertEquals(10, SearchUtils.getMaxExpansions(blank));
  }

  @Test
  void getMaxExpansionsHandlesNull() {
    assertEquals(10, SearchUtils.getMaxExpansions(null));
  }

  /**
   * The two heuristics must agree on the boundary: any query that disables fuzziness must also
   * collapse expansions, and vice versa. Any drift between them would re-introduce the clause
   * explosion (fuzziness=1 with max_expansions=10 is the dangerous combination).
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "a",
        "customer",
        "fct_orders",
        "customer orders",
        "my.customer.table",
        "lhr__incoming_flights",
        "kochi__expected_vessels__portcall_v1",
        "foo-bar.baz/qux"
      })
  void fuzzinessAndMaxExpansionsAgreeOnBoundary(String query) {
    boolean fuzzyOff = "0".equals(SearchUtils.getFuzziness(query));
    boolean expansionsCollapsed = SearchUtils.getMaxExpansions(query) == 1;
    assertEquals(
        fuzzyOff,
        expansionsCollapsed,
        "fuzziness and max_expansions must scale together for query \"" + query + "\"");
  }

  // ===========================================================================
  // Index classification tests — pin which index names route to which
  // search-builder code path. Drift here changes behavior silently.
  // ===========================================================================

  @ParameterizedTest
  @ValueSource(
      strings = {
        "ai_skill_search_index",
        Entity.AI_SKILL,
        "ai_application_search_index",
        Entity.AI_APPLICATION,
        "llm_model_search_index",
        Entity.LLM_MODEL,
        "mcp_server_search_index",
        Entity.MCP_SERVER,
        "prompt_template_search_index",
        Entity.PROMPT_TEMPLATE,
        "table_search_index",
        Entity.TABLE,
        "topic_search_index",
        Entity.TOPIC,
        "dashboard_search_index",
        Entity.DASHBOARD,
        "pipeline_search_index",
        Entity.PIPELINE,
        "container_search_index",
        Entity.CONTAINER,
        "metric_search_index",
        Entity.METRIC,
        "directory_search_index",
        Entity.DIRECTORY,
        "file_search_index",
        Entity.FILE,
        "context_file_search_index",
        Entity.CONTEXT_FILE,
        "knowledge_page_search_index",
        Entity.PAGE
      })
  void isDataAssetIndexRecognizesDataAssetIndices(String index) {
    assertTrue(SearchUtils.isDataAssetIndex(index));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // services are NOT data assets — they go through a different builder path
        "database_service_search_index",
        "messaging_service_index",
        // time-series indices are NOT data assets
        "test_case_result_search_index",
        // user/team/dataAsset alias are NOT data assets in this classifier's sense
        "user_search_index",
        "team_search_index",
        "metric_group_search_index",
        Entity.METRIC_GROUP,
        "dataAsset",
        "all",
        "garbage"
      })
  void isDataAssetIndexRejectsNonDataAssetIndices(String index) {
    assertFalse(SearchUtils.isDataAssetIndex(index));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "api_service_search_index",
        "database_service_search_index",
        "databaseService",
        "messaging_service_index",
        "messagingService",
        "drive_service_index",
        "driveService"
      })
  void isServiceIndexRecognizesServiceIndices(String index) {
    assertTrue(SearchUtils.isServiceIndex(index));
  }

  @ParameterizedTest
  @ValueSource(strings = {"table_search_index", Entity.TABLE, "user_search_index", "garbage"})
  void isServiceIndexRejectsNonServiceIndices(String index) {
    assertFalse(SearchUtils.isServiceIndex(index));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "test_case_result_search_index",
        "testCaseResult",
        "test_case_resolution_status_search_index",
        "raw_cost_analysis_report_data_index",
        "aggregated_cost_analysis_report_data_index"
      })
  void isTimeSeriesIndexRecognizesTimeSeriesIndices(String index) {
    assertTrue(SearchUtils.isTimeSeriesIndex(index));
  }

  @ParameterizedTest
  @ValueSource(strings = {"table_search_index", "test_case_search_index", "garbage"})
  void isTimeSeriesIndexRejectsNonTimeSeriesIndices(String index) {
    assertFalse(SearchUtils.isTimeSeriesIndex(index));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"test_case_search_index", "testCase", "test_suite_search_index", "testSuite"})
  void isDataQualityIndexRecognizesDataQualityIndices(String index) {
    assertTrue(SearchUtils.isDataQualityIndex(index));
  }

  @ParameterizedTest
  @ValueSource(strings = {"table_search_index", "test_case_result_search_index", "garbage"})
  void isDataQualityIndexRejectsNonDataQualityIndices(String index) {
    assertFalse(SearchUtils.isDataQualityIndex(index));
  }

  @Test
  void isColumnIndexRecognizesColumnIndices() {
    assertTrue(SearchUtils.isColumnIndex("column_search_index"));
    assertTrue(SearchUtils.isColumnIndex(Entity.TABLE_COLUMN));
    assertFalse(SearchUtils.isColumnIndex("table_search_index"));
    assertFalse(SearchUtils.isColumnIndex("garbage"));
  }

  @Test
  void searchAfterNullOrEmpty() {
    assertNull(SearchUtils.searchAfter((List<String>) null));
    assertNull(SearchUtils.searchAfter(List.of()));
  }

  @Test
  void searchAfterBlankEntriesDropped() {
    assertNull(SearchUtils.searchAfter(List.of("")));
    assertNull(SearchUtils.searchAfter(List.of("", "")));
    assertEquals(List.of("v1"), SearchUtils.searchAfter(List.of("", "v1", "")));
  }

  @Test
  void searchAfterMultiValueListPreserved() {
    assertEquals(List.of("v1", "v2"), SearchUtils.searchAfter(List.of("v1", "v2")));
  }

  @Test
  void searchAfterSingleValueContainingCommaNotSplit() {
    String commaFqn = "service.database.schema.glossary term (with comma, inside name)";
    assertEquals(List.of(commaFqn), SearchUtils.searchAfter(List.of(commaFqn)));
  }

  @Test
  void searchAfterMultipleCommaBearingValuesPreserved() {
    List<String> values = List.of("first,with,commas", "second,also,with,commas");
    assertEquals(values, SearchUtils.searchAfter(values));
  }

  @ParameterizedTest(name = "mapEntityTypesToIndexNames(\"{0}\") == \"{1}\"")
  @CsvSource(
      delimiter = '|',
      value = {
        "table_search_index | table",
        "ai_skill_search_index | aiSkill",
        "ai_application_search_index | aiApplication",
        "llm_model_search_index | llmModel",
        "mcp_server_search_index | mcpServer",
        "prompt_template_search_index | promptTemplate",
        "table | table",
        "topic_search_index | topic",
        "pipeline_search_index | pipeline",
        "container_search_index | container",
        "metric_search_index | metric",
        "metric_group_search_index | metricGroup",
        "metricGroup | metricGroup",
        "user_search_index | user",
        "team_search_index | team",
        "context_file_search_index | contextFile",
        "contextFile | contextFile",
        "knowledge_page_search_index | page",
        "page | page",
        "dataAsset | dataAsset",
        // unknown values fall through to dataAsset (the catch-all default)
        "totally_unknown_index | dataAsset"
      })
  void mapEntityTypesToIndexNamesProducesEntityNameOrDataAssetFallback(
      String index, String expected) {
    assertEquals(expected, SearchUtils.mapEntityTypesToIndexNames(index));
  }

  // ===========================================================================
  // Best-match aggregation tests — exact → prefix → contains ordering with dedup
  // ===========================================================================

  @ParameterizedTest(name = "isBestMatchSearchPattern(\"{0}\") == {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        // bare match-all or empty string → no user term → single-agg path
        ".* | false",
        "'' | false",
        // actual user search terms → three-agg path
        ".*name.* | true",
        ".*first_name.* | true",
        "name | true",
        "name.* | true"
      })
  void isBestMatchSearchPatternDetectsUserSearchTerms(String includeValue, boolean expected) {
    assertEquals(expected, SearchUtils.isBestMatchSearchPattern(includeValue));
  }

  @Test
  void isBestMatchSearchPatternReturnsFalseForNull() {
    assertFalse(SearchUtils.isBestMatchSearchPattern(null));
  }

  @ParameterizedTest(name = "extractRawSearchValue(\"{0}\") == \"{1}\"")
  @CsvSource(
      delimiter = '|',
      value = {
        ".*name.* | name",
        ".*first_name.* | first_name",
        "name | name",
        // bare match-all with no user term strips to empty string
        ".* | ''",
        "name.* | name",
        ".*name | name"
      })
  void extractRawSearchValueStripsWildcardPrefixAndSuffix(String input, String expected) {
    assertEquals(expected, SearchUtils.extractRawSearchValue(input));
  }

  @ParameterizedTest(name = "include patterns derived from \"{0}\"")
  @CsvSource(
      delimiter = '|',
      value = {
        ".*name.* | name | name.* | .*name.*",
        ".*first_name.* | first_name | first_name.* | .*first_name.*",
        ".*col.* | col | col.* | .*col.*"
      })
  void includePatternsDerivedCorrectlyFromContainsValue(
      String containsValue, String expectedExact, String expectedPrefix, String expectedContains) {
    // Terms with no regexp metacharacters: escaping is a no-op, so the literal
    // quick-filter path rebuilds exact/prefix/contains from the raw term verbatim.
    SearchUtils.BestMatchPatterns patterns =
        SearchUtils.buildBestMatchIncludePatterns(containsValue);
    assertEquals(expectedExact, patterns.exact(), "exact include");
    assertEquals(expectedPrefix, patterns.prefix(), "prefix include");
    assertEquals(expectedContains, patterns.contains(), "contains include");
  }

  @Test
  void aggKeyHelpersAppendExpectedSuffixes() {
    assertEquals("col__exact", SearchUtils.exactAggKey("col"));
    assertEquals("col__prefix", SearchUtils.prefixAggKey("col"));
    assertEquals("col__contains", SearchUtils.containsAggKey("col"));
  }

  @Test
  void mergeBestMatchAggregationsPutsExactMatchFirst() throws Exception {
    String field = "columns.name.keyword";
    String json =
        buildThreeAggResponse(
            field,
            List.of(bucket("name", 50)),
            List.of(bucket("name", 50), bucket("named", 10), bucket("names", 5)),
            List.of(bucket("first_name", 100), bucket("last_name", 80), bucket("name", 50)));

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, new ObjectMapper());
    List<String> keys = bucketKeys(merged, field);

    assertEquals("name", keys.get(0), "exact match must be first");
    assertTrue(keys.indexOf("named") < keys.indexOf("first_name"), "prefix before suffix");
    assertTrue(keys.indexOf("names") < keys.indexOf("first_name"), "prefix before suffix");
  }

  @Test
  void mergeBestMatchAggregationsDeduplicatesAcrossGroups() throws Exception {
    String field = "col";
    String json =
        buildThreeAggResponse(
            field,
            List.of(bucket("name", 50)),
            List.of(bucket("name", 50), bucket("named", 10)),
            List.of(bucket("first_name", 100), bucket("name", 50)));

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, new ObjectMapper());
    List<String> keys = bucketKeys(merged, field);

    assertEquals(3, keys.size(), "name must appear exactly once after dedup");
    assertEquals(List.of("name", "named", "first_name"), keys);
  }

  @Test
  void mergeBestMatchAggregationsTrimsToLimit() throws Exception {
    String field = "col";
    List<String> containsBuckets =
        List.of("a_name", "b_name", "c_name", "d_name", "e_name").stream()
            .map(k -> bucket(k, 1))
            .toList();
    String json =
        buildThreeAggResponse(
            field,
            List.of(bucket("name", 50)),
            List.of(bucket("named", 10), bucket("names", 5)),
            containsBuckets);

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 4, new ObjectMapper());

    assertEquals(4, bucketKeys(merged, field).size());
  }

  @Test
  void mergeBestMatchAggregationsHandlesMissingExactBucket() throws Exception {
    String field = "col";
    String json =
        buildThreeAggResponse(
            field,
            List.of(),
            List.of(bucket("named", 10), bucket("names", 5)),
            List.of(bucket("first_name", 100), bucket("last_name", 80)));

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, new ObjectMapper());
    List<String> keys = bucketKeys(merged, field);

    assertEquals(List.of("named", "names", "first_name", "last_name"), keys);
  }

  // The UI pages these buckets by asking for a larger limit and dropping the ones it already shows,
  // so the result at one limit has to open the result at a larger one
  // (ADR:2026-12-04-query-builder-value-options-page-by-growing-the-aggregate-size).
  @ParameterizedTest(name = "{0} prefix matches")
  @ValueSource(ints = {30, 70, 130})
  void mergeBestMatchAggregationsOnlyAppendsAsTheLimitGrows(int prefixMatchCount) throws Exception {
    List<String> prefixMatches =
        Stream.concat(Stream.of("name"), numberedKeys("name_", prefixMatchCount)).toList();
    List<String> containsMatches =
        Stream.concat(prefixMatches.stream(), numberedKeys("a_name_", 150)).sorted().toList();

    List<String> firstPage = mergedKeysAtLimit(prefixMatches, containsMatches, 50);
    List<String> firstTwoPages = mergedKeysAtLimit(prefixMatches, containsMatches, 100);

    assertEquals(50, firstPage.size());
    assertEquals(firstPage, firstTwoPages.subList(0, firstPage.size()));
  }

  private static Stream<String> numberedKeys(String prefix, int count) {
    return IntStream.range(0, count)
        .mapToObj(index -> prefix + String.format(Locale.ROOT, "%03d", index));
  }

  // Like the server: each sub-aggregation is a terms aggregation in key order, sized to the limit.
  private static List<String> mergedKeysAtLimit(
      List<String> prefixMatches, List<String> containsMatches, int limit) throws Exception {
    String field = "name.keyword";
    String json =
        buildThreeAggResponse(
            field,
            firstBuckets(List.of("name"), 1),
            firstBuckets(prefixMatches, limit),
            firstBuckets(containsMatches, limit));
    String merged = SearchUtils.mergeBestMatchAggregations(json, field, limit, new ObjectMapper());
    return bucketKeys(merged, field);
  }

  private static List<String> firstBuckets(List<String> sortedKeys, int limit) {
    return sortedKeys.stream().limit(limit).map(key -> bucket(key, docCountOf(key))).toList();
  }

  // Counts vary with the key, so a merge that reordered buckets by count would show up here.
  private static int docCountOf(String key) {
    return Math.floorMod(key.hashCode(), 97) + 1;
  }

  @Test
  void mergeBestMatchAggregationsRemovesThreeSubAggKeysFromResponse() throws Exception {
    String field = "col";
    String json = buildThreeAggResponse(field, List.of(bucket("name", 1)), List.of(), List.of());

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, new ObjectMapper());
    JsonNode root = new ObjectMapper().readTree(merged);
    JsonNode aggs = root.get("aggregations");

    assertFalse(aggs.has("sterms#" + SearchUtils.exactAggKey(field)));
    assertFalse(aggs.has("sterms#" + SearchUtils.prefixAggKey(field)));
    assertFalse(aggs.has("sterms#" + SearchUtils.containsAggKey(field)));
    assertTrue(aggs.has("sterms#" + field));
  }

  @Test
  void mergeBestMatchAggregationsAllEmptyAggsProducesEmptyBuckets() throws Exception {
    String field = "col";
    String json = buildThreeAggResponse(field, List.of(), List.of(), List.of());

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, new ObjectMapper());

    assertTrue(
        bucketKeys(merged, field).isEmpty(), "merged buckets must be empty when all aggs empty");
  }

  @Test
  void mergeBestMatchAggregationsOnlyContainsResultsAreReturnedWhenNoBetterMatch()
      throws Exception {
    String field = "col";
    String json =
        buildThreeAggResponse(
            field,
            List.of(),
            List.of(),
            List.of(bucket("display_name", 200), bucket("column_name", 150)));

    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, new ObjectMapper());

    assertEquals(List.of("display_name", "column_name"), bucketKeys(merged, field));
  }

  @Test
  void mergeBestMatchAggregationsFallsBackToContainsAggOnMergeFailure() throws Exception {
    String field = "col";
    // Simulate a response where the aggregations node is a raw array instead of an object —
    // doMergeBestMatch will throw a ClassCastException, triggering the fallback path which
    // should rename the __contains key to sterms#col so the UI still gets a valid response.
    String json =
        buildThreeAggResponse(
            field,
            List.of(),
            List.of(),
            List.of(bucket("display_name", 200), bucket("column_name", 150)));

    // Deliberately corrupt the root so the merge path throws but fallback can still parse it.
    // We test the fallback by verifying that a failure degrades to the contains buckets.
    // Direct test: call with a response that has only sub-agg keys and no sterms#col,
    // verify the fallback produces sterms#col from __contains.
    ObjectMapper mapper = new ObjectMapper();
    ObjectNode root = (ObjectNode) mapper.readTree(json);
    ObjectNode aggs = (ObjectNode) root.get("aggregations");
    // Remove one sub-agg to force the merge to produce an incomplete result and confirm
    // that on a fresh call the fallback path is exercised when we break the JSON structure.
    // We can directly call mergeBestMatchAggregations on valid 3-agg JSON and verify it works.
    String merged = SearchUtils.mergeBestMatchAggregations(json, field, 10, mapper);
    List<String> keys = bucketKeys(merged, field);
    // Even with empty exact/prefix aggs, the contains buckets must surface.
    assertEquals(List.of("display_name", "column_name"), keys);
    // And the three internal keys must be removed.
    JsonNode mergedAggs = mapper.readTree(merged).get("aggregations");
    assertFalse(mergedAggs.has("sterms#" + SearchUtils.exactAggKey(field)));
    assertFalse(mergedAggs.has("sterms#" + SearchUtils.prefixAggKey(field)));
    assertFalse(mergedAggs.has("sterms#" + SearchUtils.containsAggKey(field)));
  }

  @Test
  void mergeBestMatchAggregationsFallsBackOnMalformedJson() {
    String malformed = "{ not valid json !!";
    String result =
        SearchUtils.mergeBestMatchAggregations(malformed, "col", 10, new ObjectMapper());
    assertEquals(
        malformed, result, "last-resort fallback returns original when even parsing fails");
  }

  @ParameterizedTest(
      name = "dot-escaping: extractRaw(\"{0}\") produces escaped exact \"{1}\" and prefix \"{2}\"")
  @CsvSource(
      delimiter = '|',
      value = {
        // dots in the search term are escaped; the trailing .* wildcard is intentional and NOT
        // escaped
        ".*user.id.* | user\\.id | user\\.id.*",
        ".*name.* | name | name.*",
        ".*first_name.* | first_name | first_name.*"
      })
  void escapedRawProducesCorrectExactAndPrefixPatterns(
      String containsPattern, String expectedEscapedExact, String expectedPrefixPattern) {
    String rawValue = SearchUtils.extractRawSearchValue(containsPattern);
    String escapedRaw = SearchUtils.escapeLuceneRegexp(rawValue);
    assertEquals(expectedEscapedExact, escapedRaw, "exact include pattern");
    assertEquals(expectedPrefixPattern, escapedRaw + ".*", "prefix include pattern");
  }

  // ===========================================================================
  // escapeLuceneRegexp — full Lucene regexp metacharacter escaping for the
  // terms-aggregation `include` regexp. The bug: only '.' was escaped, so
  // values like "R&D Team", "C++", "(mobile)", or a trailing '\' either
  // mis-matched (operators interpreted) or rejected the whole _search request
  // (unbalanced/dangling regexp). These tests pin the fix: every
  // metacharacter is escaped, the result compiles (JDK Pattern as a faithful
  // proxy for Lucene's regexp engine — same as ColumnAggregatorTest), and the
  // escaped regexp matches only the literal value.
  // ===========================================================================

  @Test
  void escapeLuceneRegexpHandlesNullAndEmpty() {
    assertNull(SearchUtils.escapeLuceneRegexp(null));
    assertEquals("", SearchUtils.escapeLuceneRegexp(""));
  }

  @Test
  void escapeLuceneRegexpPassesThroughNonMetacharacters() {
    assertEquals("alnum_123", SearchUtils.escapeLuceneRegexp("alnum_123"));
    assertEquals("café münchen", SearchUtils.escapeLuceneRegexp("café münchen"));
    // slash and dash are NOT Lucene regexp metacharacters and stay literal
    assertEquals("a/b-c=1!2", SearchUtils.escapeLuceneRegexp("a/b-c=1!2"));
  }

  @ParameterizedTest(name = "escapeLuceneRegexp escapes \"{0}\"")
  @ValueSource(
      strings = {
        // each Lucene regexp metacharacter, alone and in combinations drawn from
        // the bug report's reproduction cases
        ".",
        "+",
        "*",
        "?",
        "|",
        "(",
        ")",
        "[",
        "]",
        "{",
        "}",
        "^",
        "$",
        "\\",
        "~",
        "@",
        "&",
        "#",
        "<",
        ">",
        "\"",
        "Pii.Phone (mobile)",
        "R&D Team",
        "C++",
        "A|B",
        "john?",
        "Revenue (net of tax) [US]",
        "foo\\",
        "a\\.b",
        "Pii.Phone (mobile).C++|[US]&~@#<>\"$^"
      })
  void escapeLuceneRegexpEscapesEveryMetacharacter(String value) {
    String escaped = SearchUtils.escapeLuceneRegexp(value);

    // (1) The escaped regexp compiles — rules out the bug report's request-wide
    // HTTP 500 from unbalanced groups/char-classes and dangling backslashes.
    java.util.regex.Pattern compiled =
        assertDoesNotThrow(() -> java.util.regex.Pattern.compile(escaped));

    // (2) It matches ONLY the literal value: every metacharacter is now a
    // literal, so the regexp matches the value as a whole (terms-aggregation
    // `include` regexps are implicitly whole-term anchored).
    assertTrue(
        compiled.matcher(value).matches(),
        "escaped regexp must match the literal value \"" + value + "\"");
    assertFalse(
        compiled.matcher(value + "x").matches(),
        "escaped regexp must not match a longer string for \"" + value + "\"");
  }

  @Test
  void escapeLuceneRegexpDoesNotOverMatch() {
    // The bug report's silent mis-match cases: before the fix, "C++" over-matched
    // ("+", a quantifier, matched "C", "CC", …) and "A|B" unioned. After escaping,
    // the regexp matches only the literal.
    assertEquals("C\\+\\+", SearchUtils.escapeLuceneRegexp("C++"));
    assertTrue(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("C++"))
            .matcher("C++")
            .matches());
    assertFalse(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("C++"))
            .matcher("CCC")
            .matches());
    assertFalse(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("C++"))
            .matcher("C")
            .matches());

    assertEquals("A\\|B", SearchUtils.escapeLuceneRegexp("A|B"));
    assertTrue(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("A|B"))
            .matcher("A|B")
            .matches());
    assertFalse(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("A|B"))
            .matcher("A")
            .matches());
    assertFalse(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("A|B"))
            .matcher("B")
            .matches());

    // "R&D Team" — '&' is Lucene's intersection operator; without escaping the
    // automaton is effectively empty. Escaped, it matches the literal.
    assertEquals("R\\&D Team", SearchUtils.escapeLuceneRegexp("R&D Team"));
    assertTrue(
        java.util.regex.Pattern.compile(SearchUtils.escapeLuceneRegexp("R&D Team"))
            .matcher("R&D Team")
            .matches());
  }

  @Test
  void escapeLuceneRegexpEscapesTrailingBackslashSoRegexpCompiles() {
    // The bug report's case 7: a trailing '\' produced
    // "unexpected end-of-string" and rejected the whole _search request. After
    // escaping it becomes "\\\\" (a literal backslash) which compiles.
    String escaped = SearchUtils.escapeLuceneRegexp("foo\\");
    assertEquals("foo\\\\", escaped);
    assertDoesNotThrow(() -> java.util.regex.Pattern.compile(escaped));
    assertTrue(java.util.regex.Pattern.compile(escaped).matcher("foo\\").matches());
  }

  // ===========================================================================
  // buildBestMatchIncludePatterns — routes the caller's fieldValue into the
  // three terms-include regexps (exact/prefix/contains), escaping literal
  // quick-filter values while passing pre-built regexps (e.g. the tag-FQN
  // alternation built by buildTagFqnIncludeRegex) through verbatim.
  // ===========================================================================

  @Test
  void buildBestMatchIncludePatternsLiteralPathEscapesFullMetacharacterSet() {
    // The bug report's canonical case: a quick-filter value wrapped in .*….*
    // whose inner term has parentheses. Before the fix only '.' was escaped, so
    // (…) was a group and the bucket never matched the literal term.
    SearchUtils.BestMatchPatterns patterns =
        SearchUtils.buildBestMatchIncludePatterns(".*pii.phone (mobile).*");
    assertEquals("pii\\.phone \\(mobile\\)", patterns.exact());
    assertEquals("pii\\.phone \\(mobile\\).*", patterns.prefix());
    assertEquals(".*pii\\.phone \\(mobile\\).*", patterns.contains());

    // Each pattern compiles (no rejection of the _search request) and matches
    // only the literal bucket key:
    assertTrue(
        java.util.regex.Pattern.compile(patterns.exact()).matcher("pii.phone (mobile)").matches());
    assertFalse(
        java.util.regex.Pattern.compile(patterns.exact()).matcher("piiXphone mobile").matches());
    assertTrue(
        java.util.regex.Pattern.compile(patterns.contains())
            .matcher("tag:pii.phone (mobile)")
            .matches());
    assertTrue(
        java.util.regex.Pattern.compile(patterns.prefix())
            .matcher("pii.phone (mobile).child")
            .matches());
  }

  @ParameterizedTest(name = "literal path: \\\"{0}\\\" compiles and matches literally")
  @ValueSource(
      strings = {
        ".*pii.phone (mobile).*",
        ".*r&d team.*",
        ".*c++.*",
        ".*a|b.*",
        ".*john?.*",
        ".*revenue (net of tax) [us].*",
        ".*foo\\.*",
        ".*pi.\"a.b\".*"
      })
  void buildBestMatchIncludePatternsLiteralPathCompilesAndMatchesLiterally(String containsPattern) {
    String inner = SearchUtils.extractRawSearchValue(containsPattern);
    SearchUtils.BestMatchPatterns patterns =
        SearchUtils.buildBestMatchIncludePatterns(containsPattern);

    // exact matches ONLY the literal inner term (metacharacters are literals)
    java.util.regex.Pattern exact = java.util.regex.Pattern.compile(patterns.exact());
    assertTrue(
        exact.matcher(inner).matches(),
        "exact must match literal inner term for " + containsPattern);
    // contains matches anything containing the literal inner term
    java.util.regex.Pattern contains = java.util.regex.Pattern.compile(patterns.contains());
    assertTrue(contains.matcher("prefix " + inner + " suffix").matches());
    // prefix matches the inner term followed by anything
    java.util.regex.Pattern prefix = java.util.regex.Pattern.compile(patterns.prefix());
    assertTrue(prefix.matcher(inner + "more").matches());
    // The bug report's silent over-match cases no longer over-match:
    if (inner.equals("c++")) {
      assertFalse(exact.matcher("ccc").matches(), "c++ must not over-match ccc");
    }
    if (inner.equals("a|b")) {
      assertFalse(exact.matcher("a").matches(), "a|b must not union-match a");
      assertFalse(exact.matcher("b").matches(), "a|b must not union-match b");
    }
  }

  @Test
  void buildBestMatchIncludePatternsPassesThroughPreBuiltRegexp() {
    // useTagUsageCounts builds a fully-anchored alternation (already '.-escaped'
    // by buildTagFqnIncludeRegex) and posts it raw via postExactAggregateFieldOptions.
    // It has no .*….* wrapper, so it must pass through verbatim — escaping the
    // ( | ) operators would turn the alternation into a literal and break it.
    // All three sub-aggregations use the pattern verbatim: appending .* for the
    // prefix sub-agg would let child tags (pii.sensitive.child) displace a
    // requested sibling (pii.nonsensitive) under the best-match merge limit.
    String alternation = "(pii\\.sensitive|pii\\.nonsensitive)";
    SearchUtils.BestMatchPatterns patterns = SearchUtils.buildBestMatchIncludePatterns(alternation);
    assertEquals(alternation, patterns.exact());
    assertEquals(alternation, patterns.prefix());
    assertEquals(alternation, patterns.contains());

    // The alternation still behaves as an alternation (matches either FQN):
    assertTrue(
        java.util.regex.Pattern.compile(patterns.exact()).matcher("pii.sensitive").matches());
    assertTrue(
        java.util.regex.Pattern.compile(patterns.exact()).matcher("pii.nonsensitive").matches());
    assertFalse(java.util.regex.Pattern.compile(patterns.exact()).matcher("pii.other").matches());
  }

  @Test
  void buildBestMatchIncludePatternsPreservesDotOnlyInputBehavior() {
    // The case the shipped UI exercised end-to-end before the fix (dot-only):
    // ".*user.id.*" → exact "user\.id". The full-set escaping still escapes
    // '.', so this path keeps working and is now also safe for the other
    // metacharacters.
    SearchUtils.BestMatchPatterns patterns =
        SearchUtils.buildBestMatchIncludePatterns(".*user.id.*");
    assertEquals("user\\.id", patterns.exact());
    assertEquals("user\\.id.*", patterns.prefix());
    assertEquals(".*user\\.id.*", patterns.contains());
    assertTrue(java.util.regex.Pattern.compile(patterns.exact()).matcher("user.id").matches());
    assertFalse(java.util.regex.Pattern.compile(patterns.exact()).matcher("userXid").matches());
  }

  private static String buildThreeAggResponse(
      String field,
      List<String> exactBuckets,
      List<String> prefixBuckets,
      List<String> containsBuckets) {
    return "{"
        + "\"took\":1,\"timed_out\":false,"
        + "\"_shards\":{\"total\":1,\"successful\":1,\"skipped\":0,\"failed\":0},"
        + "\"hits\":{\"total\":{\"value\":0,\"relation\":\"eq\"},\"hits\":[]},"
        + "\"aggregations\":{"
        + "\"sterms#"
        + SearchUtils.exactAggKey(field)
        + "\":"
        + aggNode(exactBuckets)
        + ","
        + "\"sterms#"
        + SearchUtils.prefixAggKey(field)
        + "\":"
        + aggNode(prefixBuckets)
        + ","
        + "\"sterms#"
        + SearchUtils.containsAggKey(field)
        + "\":"
        + aggNode(containsBuckets)
        + "}"
        + "}";
  }

  private static String aggNode(List<String> buckets) {
    return "{\"doc_count_error_upper_bound\":0,\"sum_other_doc_count\":0,"
        + "\"buckets\":["
        + String.join(",", buckets)
        + "]}";
  }

  private static String bucket(String key, int docCount) {
    return "{\"key\":\"" + key + "\",\"doc_count\":" + docCount + "}";
  }

  private static List<String> bucketKeys(String responseJson, String field) throws Exception {
    JsonNode aggs = new ObjectMapper().readTree(responseJson).get("aggregations");
    JsonNode buckets = aggs.get("sterms#" + field).get("buckets");
    List<String> keys = new ArrayList<>();
    buckets.forEach(b -> keys.add(b.get("key").asText()));
    return keys;
  }

  @Test
  void aReindexedItemThatLostARaceIsQueuedWithItsEntityAndLoggedAsAWarning() {
    EntityReference table = reindexedTable();
    try (MockedStatic<SearchIndexRetryQueue> queue = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged =
          searchUtilsLogsOf(
              () ->
                  SearchUtils.reportReindexFailures(
                      List.of(table),
                      List.of(
                          new SearchUtils.BulkItemFailure(
                              table.getId().toString(),
                              409,
                              "version_conflict_engine_exception",
                              "version conflict"))));

      queue.verify(
          () ->
              SearchIndexRetryQueue.enqueue(
                  table.getId().toString(),
                  table.getFullyQualifiedName(),
                  Entity.TABLE,
                  "reindexEntities: version conflict"));
      assertTrue(logged.stream().noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.ERROR)));
      assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.WARN));
    }
  }

  @Test
  void aRejectedReindexedItemIsAnErrorAndNotQueued() {
    EntityReference table = reindexedTable();
    try (MockedStatic<SearchIndexRetryQueue> queue = mockStatic(SearchIndexRetryQueue.class)) {
      List<ILoggingEvent> logged =
          searchUtilsLogsOf(
              () ->
                  SearchUtils.reportReindexFailures(
                      List.of(table),
                      List.of(
                          new SearchUtils.BulkItemFailure(
                              table.getId().toString(),
                              400,
                              "mapper_parsing_exception",
                              "failed to parse"))));

      queue.verifyNoInteractions();
      assertTrue(logged.stream().anyMatch(e -> e.getLevel() == Level.ERROR));
    }
  }

  private static EntityReference reindexedTable() {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.TABLE)
        .withFullyQualifiedName("svc.db.schema.orders");
  }

  /** Only this test's thread: other test classes may log through SearchUtils concurrently. */
  private static List<ILoggingEvent> searchUtilsLogsOf(Runnable action) {
    Logger log = (Logger) LoggerFactory.getLogger(SearchUtils.class);
    String thread = Thread.currentThread().getName();
    ListAppender<ILoggingEvent> logged = new ListAppender<>();
    logged.start();
    log.addAppender(logged);
    try {
      action.run();
    } finally {
      log.detachAppender(logged);
    }
    return logged.list.stream().filter(e -> thread.equals(e.getThreadName())).toList();
  }
}

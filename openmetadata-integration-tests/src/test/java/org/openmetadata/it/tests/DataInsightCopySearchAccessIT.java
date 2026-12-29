package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import es.co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.applications.configuration.internal.DataAssetsConfig;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.insights.DataInsightsApp;
import org.openmetadata.service.apps.bundles.insights.search.DataInsightsSearchInterface;
import org.openmetadata.service.apps.bundles.insights.search.elasticsearch.ElasticSearchDataInsightsClient;
import org.openmetadata.service.apps.bundles.insights.search.opensearch.OpenSearchDataInsightsClient;
import org.openmetadata.service.apps.bundles.insights.utils.TimestampUtils;
import org.openmetadata.service.apps.bundles.insights.workflows.dataAssets.DataAssetsWorkflow;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;

/**
 * With access control on, a read of the Data Insights copy of the tables through the generic search
 * endpoints ({@code /v1/search/query}, {@code /v1/search/aggregate}) returns a row and a count only
 * for the tables the caller may view, exactly as the same caller's normal table search does.
 *
 * <p>The callers are users the harness signs tokens for, which a deployed cluster does not trust,
 * so these tests run embedded only.
 */
// Serial: runs the Data Insights workflow and switches access control for search.
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
class DataInsightCopySearchAccessIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String LIVE_INDEX = "table_search_index";
  private static final String COPY_INDEX = "di-data-assets-table";
  private static final String COPY_PREFIX = "di-data-assets";
  private static final List<String> MAPPING_SETTINGS =
      List.of("analysis", "max_ngram_diff", "max_shingle_diff", "mapping");
  private static final String NAME_FIELD = "name.keyword";
  private static final int OWNED_BY_CALLER = 3;
  private static final int OWNED_BY_ADMIN = 2;
  private static final int UNOWNED = 2;

  private final SearchRepository repository = Entity.getSearchRepository();
  private final SearchClient search = repository.getSearchClient();
  private final DataInsightsSearchInterface insights = searchInterface();

  /** What one caller gets back from one index through both endpoints, for the seeded tables. */
  private record Seen(Set<String> queryIds, int queryRows, Set<String> bucketNames, long counted) {
    @Override
    public String toString() {
      return "rows=%d ids=%d aggCount=%d aggNames=%d"
          .formatted(queryRows, queryIds.size(), counted, bucketNames.size());
    }
  }

  private record Fixture(
      Set<String> allIds,
      Set<String> ownedByCallerIds,
      User caller,
      OpenMetadataClient callerClient) {}

  @Test
  void aUserDeniedTheTableTypeSeesNoTableInTheDataInsightsCopy(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture fixture = seed(ns, admin, cleanup, "dty", null);
      final Seen reference = seen(fixture.callerClient(), LIVE_INDEX, fixture.allIds());
      final Seen copy = seen(fixture.callerClient(), COPY_INDEX, fixture.allIds());
      report("type-deny", "caller", fixture.allIds().size(), Set.of(), reference, copy);
      assertAll(
          () -> assertEquals(Set.of(), reference.queryIds(), "reference: the type is denied"),
          () -> assertEquals(Set.of(), reference.bucketNames(), "reference aggregation"),
          sameAs(reference, copy));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void aUserLimitedToOwnedAssetsSeesOnlyOwnedTablesInTheDataInsightsCopy(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture fixture = seed(ns, admin, cleanup, "own", "!isOwner()");
      final Seen reference = seen(fixture.callerClient(), LIVE_INDEX, fixture.allIds());
      final Seen copy = seen(fixture.callerClient(), COPY_INDEX, fixture.allIds());
      report(
          "owner-only",
          "caller",
          fixture.allIds().size(),
          fixture.ownedByCallerIds(),
          reference,
          copy);
      assertAll(
          () ->
              assertEquals(
                  fixture.ownedByCallerIds(), reference.queryIds(), "reference: owned tables only"),
          sameAs(reference, copy));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void anAdminSeesEverySeededTableInTheDataInsightsCopy(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture fixture = seed(ns, admin, cleanup, "adm", "!isOwner()");
      final Seen reference = seen(admin, LIVE_INDEX, fixture.allIds());
      final Seen copy = seen(admin, COPY_INDEX, fixture.allIds());
      report("admin", "admin", fixture.allIds().size(), fixture.allIds(), reference, copy);
      assertAll(
          () -> assertEquals(fixture.allIds(), reference.queryIds(), "reference sees all"),
          () -> assertEquals(fixture.allIds(), copy.queryIds(), "copy query ids"),
          () -> assertEquals(fixture.allIds().size(), copy.queryRows(), "copy query rows"),
          () -> assertEquals(fixture.allIds().size(), copy.counted(), "copy aggregate count"));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void aBotImpersonatingARestrictedUserGetsWhatThatUserGetsFromTheDataInsightsCopy(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final Fixture typeDenied = seed(ns, admin, cleanup, "bdt", null);
      final Fixture ownerOnly = seed(ns, admin, cleanup, "bow", "!isOwner()");
      final OpenMetadataClient asTypeDenied =
          impersonating(admin, ns.shortPrefix() + "_bt", typeDenied.caller(), cleanup);
      final OpenMetadataClient asOwnerOnly =
          impersonating(admin, ns.shortPrefix() + "_bo", ownerOnly.caller(), cleanup);
      final Set<String> ids = new HashSet<>(typeDenied.allIds());
      ids.addAll(ownerOnly.allIds());

      final Seen typeReference = seen(typeDenied.callerClient(), LIVE_INDEX, ids);
      final Seen typeCopy = seen(asTypeDenied, COPY_INDEX, ids);
      final Seen ownerReference = seen(ownerOnly.callerClient(), LIVE_INDEX, ids);
      final Seen ownerCopy = seen(asOwnerOnly, COPY_INDEX, ids);
      report("bot-as-type-deny", "bot", ids.size(), Set.of(), typeReference, typeCopy);
      report(
          "bot-as-owner-only",
          "bot",
          ids.size(),
          ownerOnly.ownedByCallerIds(),
          ownerReference,
          ownerCopy);
      assertAll(sameAs(typeReference, typeCopy), sameAs(ownerReference, ownerCopy));
    } finally {
      drain(cleanup);
    }
  }

  /**
   * A snapshot index written before 1.13 maps {@code owners} as a plain object. A filtered read
   * whose policy reads owners leaves such an index out: a search of it lists none of its rows, a
   * search or export that also reaches indexes with nested owners lists only their rows, and reads
   * that need exact rows (aggregations and charts) are refused. A policy without owner conditions
   * and an admin read it as before.
   */
  @Test
  void anIndexWhoseOwnersAreNotNestedIsLeftOutOfAFilteredRead(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    OpenMetadataClient caller = null;
    String flatIndex = null;
    try {
      final Fixture fixture = seed(ns, admin, cleanup, "flat", "!noOwner() && !isOwner()");
      caller = fixture.callerClient();
      final OpenMetadataClient typeDenied =
          clientFor(deniedUserEntity(admin, ns.shortPrefix() + "_flat_type", null, cleanup));
      final String suffix = ns.shortPrefix().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
      flatIndex = "probe_flat_owners_" + suffix;
      final String flatCopy = COPY_PREFIX + "-flatowners" + suffix;
      createFlatOwnersCopy(flatIndex, flatCopy, fixture.allIds());
      final Set<String> ids = fixture.allIds();
      final OpenMetadataClient restricted = caller;

      final String both = COPY_INDEX + "," + flatCopy;
      final Set<String> visible = seen(restricted, LIVE_INDEX, ids).queryIds();
      final Map<String, String> fqnById = fqnById(admin, COPY_INDEX, ids);
      final List<Hit> asRestricted = hits(restricted, both, ids);
      final List<Hit> fromFlatIndex = inIndex(asRestricted, flatIndex);

      assertEquals(ids, seen(admin, flatCopy, ids).queryIds(), "an admin reads every row");
      assertEquals(ids, idsOf(inIndex(hits(admin, both, ids), flatIndex)), "an admin, both");
      assertAll(
          () ->
              assertEquals(
                  Set.of(),
                  queryIds(restricted, flatCopy, ids),
                  "a search lists no row of the index"),
          () ->
              assertEquals(
                  List.of(), fromFlatIndex, "a search of both lists no row of the object index"),
          () ->
              assertEquals(
                  visible, idsOf(asRestricted), "a search of both lists the caller's other rows"),
          exportOfBoth(restricted, both, ids, fqnById, asRestricted),
          () -> assertEquals(403, aggregateStatus(restricted, flatCopy), "an aggregation"),
          () ->
              assertEquals(
                  200, aggregateStatus(typeDenied, flatCopy), "a policy without owner conditions"),
          () ->
              assertEquals(
                  200, aggregateStatus(restricted, COPY_INDEX), "the indexes with nested owners"),
          () ->
              Awaitility.await("a chart over every snapshot index is refused")
                  .atMost(Duration.ofSeconds(90))
                  .pollInterval(Duration.ofSeconds(3))
                  .until(() -> chartStatus(restricted) == 403));
    } finally {
      if (flatIndex != null) {
        search.rawSearchRequest("DELETE", "/" + flatIndex, null);
      }
      if (caller != null) {
        awaitChartsServedAgain(caller);
      }
      drain(cleanup);
    }
  }

  /**
   * A plain index holding the snapshot rows of {@code ids} with the table stream's mapping, except
   * that {@code owners} is an object, reached through {@code alias} under the snapshot prefix.
   */
  private void createFlatOwnersCopy(String index, String alias, Set<String> ids) throws Exception {
    final String stream =
        DataInsightsApp.getDataStreamName(repository.getClusterAlias(), Entity.TABLE);
    final ObjectNode mappings = streamMappings(stream);
    final ObjectNode owners = (ObjectNode) mappings.path("properties").path("owners");
    owners.remove("type");
    final ObjectNode body = MAPPER.createObjectNode();
    body.putObject("settings").setAll(streamIndexSettings(stream));
    body.set("mappings", mappings);
    body.putObject("aliases").putObject(prefixed(alias));
    assertSucceeded(search.rawSearchRequest("PUT", "/" + index, body.toString()));
    final String reindex =
        MAPPER.writeValueAsString(
            Map.of(
                "source",
                Map.of(
                    "index",
                    stream,
                    "query",
                    Map.of("terms", Map.of("id.keyword", List.copyOf(ids)))),
                "dest",
                Map.of("index", index)));
    assertSucceeded(search.rawSearchRequest("POST", "/_reindex?refresh=true", reindex));
  }

  /**
   * The settings of the stream's newest backing index that its mapping needs: the analyzers, and
   * the limits they and the field count rely on.
   */
  private ObjectNode streamIndexSettings(String stream) throws Exception {
    final SearchClient.RawSearchResponse response =
        search.rawSearchRequest("GET", "/" + stream + "/_settings", null);
    assertSucceeded(response);
    final JsonNode byIndex = MAPPER.readTree(response.body());
    final JsonNode index = byIndex.path(newest(byIndex)).path("settings").path("index");
    final ObjectNode settings = MAPPER.createObjectNode();
    for (String name : MAPPING_SETTINGS) {
      if (index.has(name)) {
        settings.set(name, index.get(name));
      }
    }
    return settings;
  }

  private static String newest(JsonNode byIndex) {
    final TreeSet<String> backingIndexes = new TreeSet<>();
    byIndex.fieldNames().forEachRemaining(backingIndexes::add);
    return backingIndexes.last();
  }

  /** The mapping of the stream's newest backing index, without its data-stream metadata. */
  private ObjectNode streamMappings(String stream) throws Exception {
    final SearchClient.RawSearchResponse response =
        search.rawSearchRequest("GET", "/" + stream + "/_mapping", null);
    assertSucceeded(response);
    final JsonNode byIndex = MAPPER.readTree(response.body());
    final ObjectNode mappings =
        (ObjectNode) byIndex.path(newest(byIndex)).path("mappings").deepCopy();
    mappings.remove("_data_stream_timestamp");
    return mappings;
  }

  private String prefixed(String alias) {
    final String clusterAlias = repository.getClusterAlias();
    return clusterAlias == null || clusterAlias.isEmpty() ? alias : clusterAlias + "-" + alias;
  }

  private static void assertSucceeded(SearchClient.RawSearchResponse response) {
    assertTrue(response.statusCode() < 300, response.body());
  }

  /** Waits until the owners mapping lookup no longer lists the deleted index. */
  private void awaitChartsServedAgain(OpenMetadataClient caller) {
    try {
      Awaitility.await("charts are served again once the index is gone")
          .atMost(Duration.ofSeconds(90))
          .pollInterval(Duration.ofSeconds(3))
          .until(() -> chartStatus(caller) == 200);
    } catch (ConditionTimeoutException e) {
      System.out.printf("DI-COPY|charts still refused after cleanup: %s%n", e.getMessage());
    }
  }

  /**
   * An export of both indexes. On Elasticsearch it lists the rows the search lists. On OpenSearch
   * the shards of the object index fail on the owner condition, and an export refuses an answer
   * with failed shards rather than listing part of it.
   */
  private Executable exportOfBoth(
      OpenMetadataClient client,
      String index,
      Set<String> ids,
      Map<String, String> fqnById,
      List<Hit> searched) {
    return repository.getSearchType() == ElasticSearchConfiguration.SearchType.OPENSEARCH
        ? () ->
            assertEquals(
                500,
                assertThrows(
                        OpenMetadataException.class,
                        () -> exportedFqns(client, index, ids, fqnById))
                    .getStatusCode(),
                "an export of both is refused as incomplete")
        : () ->
            assertEquals(
                sorted(fqnsOf(searched, fqnById)),
                sorted(exportedFqns(client, index, ids, fqnById)),
                "an export of both lists the same rows as the search");
  }

  /** One search hit: the concrete index it came from and the entity id it holds. */
  private record Hit(String index, String id) {}

  private List<Hit> hits(OpenMetadataClient client, String index, Set<String> ids)
      throws Exception {
    final List<Hit> hits = new ArrayList<>();
    for (JsonNode hit : searchHits(client, index, ids)) {
      hits.add(new Hit(hit.path("_index").asText(), hit.path("_source").path("id").asText()));
    }
    return hits;
  }

  private Map<String, String> fqnById(OpenMetadataClient client, String index, Set<String> ids)
      throws Exception {
    final Map<String, String> fqns = new HashMap<>();
    for (JsonNode hit : searchHits(client, index, ids)) {
      final JsonNode source = hit.path("_source");
      fqns.put(source.path("id").asText(), source.path("fullyQualifiedName").asText());
    }
    return fqns;
  }

  private JsonNode searchHits(OpenMetadataClient client, String index, Set<String> ids)
      throws Exception {
    return MAPPER
        .readTree(
            client
                .search()
                .query("*")
                .index(index)
                .queryFilter(idsFilter(ids))
                .size(100)
                .includeAggregations(false)
                .execute())
        .path("hits")
        .path("hits");
  }

  private static List<Hit> inIndex(List<Hit> hits, String index) {
    return hits.stream().filter(hit -> hit.index().equals(index)).toList();
  }

  private static Set<String> idsOf(List<Hit> hits) {
    return hits.stream().map(Hit::id).collect(Collectors.toCollection(TreeSet::new));
  }

  private static List<String> fqnsOf(List<Hit> hits, Map<String, String> fqnById) {
    return hits.stream().map(hit -> fqnById.get(hit.id())).toList();
  }

  private static List<String> sorted(List<String> values) {
    return values.stream().sorted().toList();
  }

  /** The FQN column of a CSV export, one entry per exported row that is one of the seeded tables. */
  private static List<String> exportedFqns(
      OpenMetadataClient client, String index, Set<String> ids, Map<String, String> fqnById)
      throws Exception {
    final String csv =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/search/export?q=*&index="
                    + URLEncoder.encode(index, StandardCharsets.UTF_8)
                    + "&query_filter="
                    + URLEncoder.encode(idsFilter(ids), StandardCharsets.UTF_8),
                null);
    final List<String> fqns = new ArrayList<>();
    for (String line : csv.split("\\R")) {
      fqnById.values().stream().filter(fqn -> line.contains("," + fqn + ",")).forEach(fqns::add);
    }
    return fqns;
  }

  private static String idsFilter(Set<String> ids) throws Exception {
    return MAPPER.writeValueAsString(
        Map.of("query", Map.of("terms", Map.of("id.keyword", List.copyOf(ids)))));
  }

  private Set<String> queryIds(OpenMetadataClient client, String index, Set<String> ids)
      throws Exception {
    final String filter =
        MAPPER.writeValueAsString(
            Map.of("query", Map.of("terms", Map.of("id.keyword", List.copyOf(ids)))));
    final JsonNode rows =
        MAPPER.readTree(
            client
                .search()
                .query("*")
                .index(index)
                .queryFilter(filter)
                .size(100)
                .includeAggregations(false)
                .execute());
    final Set<String> queryIds = new TreeSet<>();
    for (JsonNode hit : rows.path("hits").path("hits")) {
      queryIds.add(hit.path("_source").path("id").asText());
    }
    return queryIds;
  }

  private int aggregateStatus(OpenMetadataClient client, String index) {
    int status = 200;
    try {
      aggregateBuckets(
          client, index, MAPPER.writeValueAsString(Map.of("query", Map.of("match_all", Map.of()))));
    } catch (OpenMetadataException e) {
      status = e.getStatusCode();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return status;
  }

  private int chartStatus(OpenMetadataClient client) {
    final long day = TimestampUtils.getStartOfDayTimestamp(System.currentTimeMillis());
    int status = 200;
    try {
      client
          .getHttpClient()
          .executeForString(
              HttpMethod.GET,
              "/v1/analytics/dataInsights/system/charts/name/total_data_assets/data?start="
                  + day
                  + "&end="
                  + TimestampUtils.getEndOfDayTimestamp(day),
              null);
    } catch (OpenMetadataException e) {
      status = e.getStatusCode();
    }
    return status;
  }

  private Executable sameAs(Seen reference, Seen copy) {
    return () ->
        assertAll(
            () ->
                assertEquals(
                    reference.queryIds(),
                    copy.queryIds(),
                    "query: tables in the copy vs the caller's normal search (%s vs %s)"
                        .formatted(copy, reference)),
            () ->
                assertEquals(
                    reference.queryRows(), copy.queryRows(), "query: rows in the copy vs normal"),
            () ->
                assertEquals(
                    reference.bucketNames(),
                    copy.bucketNames(),
                    "aggregate: buckets in the copy vs normal"),
            () ->
                assertEquals(
                    reference.counted(), copy.counted(), "aggregate: count in the copy vs normal"));
  }

  private Fixture seed(
      TestNamespace ns,
      OpenMetadataClient admin,
      Deque<Runnable> cleanup,
      String tag,
      String denyCondition)
      throws Exception {
    final String p = ns.shortPrefix() + "_" + tag;
    final User caller = deniedUserEntity(admin, p, denyCondition, cleanup);
    final EntityReference callerRef = caller.getEntityReference();
    final EntityReference adminRef = admin.users().getByName("admin").getEntityReference();
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    final Set<String> ownedByCaller =
        createTables(admin, schema, p + "_mine", OWNED_BY_CALLER, callerRef);
    final Set<String> all = new TreeSet<>(ownedByCaller);
    all.addAll(createTables(admin, schema, p + "_admins", OWNED_BY_ADMIN, adminRef));
    all.addAll(createTables(admin, schema, p + "_nobody", UNOWNED, null));
    awaitIndexed(admin, all);
    snapshot();
    cleanup.push(
        RbacPreferencesFixture.enforceUntilRestored(admin, RbacPreferencesFixture.Surface.SEARCH));
    awaitCopy(admin, all);
    return new Fixture(all, ownedByCaller, caller, clientFor(caller));
  }

  private Set<String> createTables(
      OpenMetadataClient admin,
      DatabaseSchema schema,
      String prefix,
      int count,
      EntityReference owner) {
    final Set<String> ids = new TreeSet<>();
    for (int i = 0; i < count; i++) {
      final Table table =
          admin
              .tables()
              .create(
                  new CreateTable()
                      .withName(prefix + "_" + i)
                      .withDatabaseSchema(schema.getFullyQualifiedName())
                      .withOwners(owner == null ? null : List.of(owner))
                      .withColumns(
                          List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
      ids.add(table.getId().toString());
    }
    return ids;
  }

  private void awaitIndexed(OpenMetadataClient admin, Set<String> ids) {
    Awaitility.await("seeded tables are in the live index")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(ids, seen(admin, LIVE_INDEX, ids).queryIds()));
  }

  private void awaitCopy(OpenMetadataClient admin, Set<String> ids) {
    Awaitility.await("seeded tables are in the Data Insights copy")
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(ids, seen(admin, COPY_INDEX, ids).queryIds()));
  }

  private Seen seen(OpenMetadataClient client, String index, Set<String> ids) throws Exception {
    final String filter =
        MAPPER.writeValueAsString(
            Map.of("query", Map.of("terms", Map.of("id.keyword", List.copyOf(ids)))));
    final JsonNode rows =
        MAPPER.readTree(
            client
                .search()
                .query("*")
                .index(index)
                .queryFilter(filter)
                .size(100)
                .includeAggregations(false)
                .execute());
    final Set<String> queryIds = new TreeSet<>();
    int queryRows = 0;
    for (JsonNode hit : rows.path("hits").path("hits")) {
      queryIds.add(hit.path("_source").path("id").asText());
      queryRows++;
    }
    final JsonNode buckets = aggregateBuckets(client, index, filter);
    final Set<String> names = new TreeSet<>();
    long counted = 0;
    for (JsonNode bucket : buckets) {
      names.add(bucket.path("key").asText());
      counted += bucket.path("doc_count").asLong();
    }
    return new Seen(queryIds, queryRows, names, counted);
  }

  private JsonNode aggregateBuckets(OpenMetadataClient client, String index, String filter)
      throws Exception {
    final String body =
        MAPPER.writeValueAsString(
            Map.of(
                "index", index,
                "fieldName", NAME_FIELD,
                "fieldValue", ".*",
                "query", filter,
                "size", 100));
    final JsonNode response =
        MAPPER.readTree(
            client.getHttpClient().executeForString(HttpMethod.POST, "/v1/search/aggregate", body));
    JsonNode buckets = MAPPER.createArrayNode();
    for (JsonNode aggregation : response.path("aggregations")) {
      if (aggregation.has("buckets")) {
        buckets = aggregation.path("buckets");
      }
    }
    return buckets;
  }

  private void snapshot() throws Exception {
    final long day = TimestampUtils.getStartOfDayTimestamp(System.currentTimeMillis());
    final String stream =
        DataInsightsApp.getDataStreamName(repository.getClusterAlias(), Entity.TABLE);
    if (!insights.dataAssetDataStreamExists(stream)) {
      insights.createDataAssetsDataStream(
          stream, Entity.TABLE, repository.getIndexMapping(Entity.TABLE), "en", 90);
    }
    final DataAssetsWorkflow workflow =
        new DataAssetsWorkflow(
            new DataAssetsConfig().withEntities(Set.of(Entity.TABLE)),
            day + 1000,
            100,
            Optional.empty(),
            Set.of(Entity.TABLE),
            Entity.getCollectionDAO(),
            repository,
            insights);
    workflow.process();
    assertFalse(
        workflow.getWorkflowStats().hasFailed(), JsonUtils.pojoToJson(workflow.getWorkflowStats()));
    final SearchClient.RawSearchResponse refreshed =
        search.rawSearchRequest("POST", "/" + stream + "/_refresh", null);
    assertTrue(refreshed.statusCode() < 300, refreshed.body());
  }

  private DataInsightsSearchInterface searchInterface() {
    return repository.getSearchType() == ElasticSearchConfiguration.SearchType.ELASTICSEARCH
        ? new ElasticSearchDataInsightsClient(
            (Rest5Client) search.getLowLevelClient(), repository.getClusterAlias())
        : new OpenSearchDataInsightsClient(
            search.getHighLevelClient(), repository.getClusterAlias());
  }

  private User deniedUserEntity(
      OpenMetadataClient admin, String prefix, String condition, Deque<Runnable> cleanup) {
    final Rule rule =
        new Rule()
            .withName("deny_tables")
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.ALL))
            .withEffect(Rule.Effect.DENY);
    final Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_deny_policy")
                    .withDescription("Denies tables")
                    .withRules(List.of(rule.withCondition(condition))));
    cleanup.push(() -> admin.policies().delete(policy.getId().toString()));
    final Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_deny_role")
                    .withDescription("Role denying tables")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    cleanup.push(() -> admin.roles().delete(role.getId().toString()));
    return userEntity(
        admin, new CreateUser().withName(prefix + "_u").withRoles(List.of(role.getId())), cleanup);
  }

  private static User userEntity(
      OpenMetadataClient admin, CreateUser create, Deque<Runnable> cleanup) {
    final User created =
        admin.users().create(create.withEmail(create.getName() + "@test.openmetadata.org"));
    cleanup.push(
        () -> admin.users().delete(created.getId().toString(), Map.of("hardDelete", "true")));
    return created;
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static OpenMetadataClient impersonating(
      OpenMetadataClient admin, String prefix, User target, Deque<Runnable> cleanup) {
    final User botUser =
        userEntity(
            admin,
            new CreateUser()
                .withName(prefix + "_bot_user")
                .withIsBot(true)
                .withAuthenticationMechanism(
                    new AuthenticationMechanism()
                        .withAuthType(AuthenticationMechanism.AuthType.JWT)
                        .withConfig(
                            new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))),
            cleanup);
    final var bot =
        admin
            .bots()
            .create(
                new CreateBot()
                    .withName(prefix + "_bot")
                    .withBotUser(botUser.getName())
                    .withAllowImpersonation(true));
    cleanup.push(() -> admin.bots().delete(bot.getId().toString(), Map.of("hardDelete", "true")));
    final String token =
        admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven).getJWTToken();
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(token)
            .header("X-Impersonate-User", target.getName())
            .build());
  }

  private static void report(
      String caseName, String caller, int seeded, Set<String> allowed, Seen reference, Seen copy) {
    System.out.printf(
        "DI-COPY|%s|caller=%s|seeded=%d|allowed=%d|normal[%s]|copy[%s]%n",
        caseName, caller, seeded, allowed.size(), reference, copy);
  }

  private static void assumeTheServerTrustsHarnessSignedTokens() {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs the callers' tokens with the harness key, which a deployed cluster rejects");
  }

  private static void drain(Deque<Runnable> cleanup) {
    while (!cleanup.isEmpty()) {
      try {
        cleanup.pop().run();
      } catch (RuntimeException ignored) {
        // Best-effort teardown; namespaces keep concurrent tests apart regardless.
      }
    }
  }
}

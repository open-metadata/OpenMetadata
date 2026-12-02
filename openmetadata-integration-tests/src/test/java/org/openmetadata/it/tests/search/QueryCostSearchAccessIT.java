package org.openmetadata.it.tests.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.CreateQueryCostRecord;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.QueryCostRecord;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO;
import org.openmetadata.service.search.IndexMappingVersionTracker;
import org.openmetadata.service.search.QueryCostIndexRebuild;
import org.openmetadata.service.search.SearchIndexFactory;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.indexes.SearchIndex;

/**
 * With access control on, a query cost record, which holds its query's SQL, is found only where its
 * query may be read: after the query moves domain, gains a denied tag or changes owners, and on an
 * index built before cost records carried their query's access fields, once the upgrade rebuilt it
 * (ADR:2026-11-19-query-cost-documents-inherit-query-access-fields).
 *
 * <p>The callers are users the harness signs tokens for, which a deployed cluster does not trust,
 * so these tests run embedded only.
 */
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
public class QueryCostSearchAccessIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String COST_INDEX = "queryCostRecord";
  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  @Test
  void aCostRecordFollowsItsQueryOutOfTheCallersDomain(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_cost_own", cleanup);
      Domain other = createDomain(admin, p + "_cost_other", cleanup);
      Query query = createQuery(admin, ns, p + "_moves", own);
      reportCost(admin, query);
      OpenMetadataClient restricted = domainOnlyUser(admin, p + "_cost", own, cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("the cost record of a query in the caller's domain", restricted, ids, ids);

      patchQuery(
          admin,
          query,
          "[{\"op\":\"replace\",\"path\":\"/domains\",\"value\":[{\"id\":\""
              + other.getId()
              + "\",\"type\":\"domain\"}]}]");
      awaitCostRecords(
          "the cost record follows its query out of the caller's domain",
          restricted,
          ids,
          Set.of());
      awaitCostRecords("the admin still finds it", admin, ids, ids);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void aTagDenyAddedToAQueryReachesItsCostRecords(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "costs");
      Query query = createQuery(admin, ns, p + "_tagged_later", null);
      reportCost(admin, query);
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.QUERY, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("the cost record of an untagged query", restricted, ids, ids);

      patchQuery(
          admin,
          query,
          "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":["
              + MAPPER.writeValueAsString(tag(secret))
              + "]}]");
      awaitCostRecords(
          "the cost record of a query that gained a denied tag is hidden",
          restricted,
          ids,
          Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** Renaming a tag renames the rules naming it, and the tag on every cost record that copies it. */
  @Test
  void aTagDenyStillHidesCostRecordsAfterTheTagIsRenamed(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "renamed");
      Query query = createQuery(admin, ns, p + "_tag_renamed", null);
      patchQuery(
          admin,
          query,
          "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":["
              + MAPPER.writeValueAsString(tag(secret))
              + "]}]");
      reportCost(admin, query);
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.QUERY, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("the denied tag hides the cost record", restricted, ids, Set.of());

      String renamed = secret.substring(0, secret.lastIndexOf('.') + 1) + "renamed";
      admin
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              "/v1/tags/" + admin.tags().getByName(secret).getId(),
              "[{\"op\":\"replace\",\"path\":\"/name\",\"value\":\"renamed\"}]",
              JSON_PATCH);
      awaitCostRecordsWith(
          "the cost record carries the renamed tag", admin, ids, "tags.tagFQN", renamed);
      awaitCostRecords("the renamed rule still hides the cost record", restricted, ids, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void anOwnerDenyFollowsAQueryOwnerChangeToItsCostRecords(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Query query = createQuery(admin, ns, p + "_owned_later", null);
      reportCost(admin, query);
      OpenMetadataClient restricted = deniedUser(admin, p, Entity.QUERY, "isOwner()", cleanup);
      User caller = admin.users().getByName(p + "_denied_" + Entity.QUERY);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("the cost record of a query the caller does not own", restricted, ids, ids);

      patchQuery(
          admin,
          query,
          "[{\"op\":\"add\",\"path\":\"/owners\",\"value\":[{\"id\":\""
              + caller.getId()
              + "\",\"type\":\"user\"}]}]");
      awaitCostRecords(
          "the cost record of a query the caller now owns is hidden", restricted, ids, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** A query updated through the bulk API gets its cost records refreshed with it. */
  @Test
  void aBulkUpdateOfAQueryReachesItsCostRecords(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_bulk_own", cleanup);
      Domain other = createDomain(admin, p + "_bulk_other", cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      CreateQuery create =
          new CreateQuery()
              .withQuery("SELECT amount FROM " + p + "_bulk")
              .withService(schema.getService().getFullyQualifiedName())
              .withQueryDate(System.currentTimeMillis())
              .withDomains(List.of(own.getFullyQualifiedName()));
      Query query = admin.queries().create(create);
      reportCost(admin, query);
      OpenMetadataClient restricted = domainOnlyUser(admin, p + "_bulk", own, cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("the cost record of a query in the caller's domain", restricted, ids, ids);

      admin
          .queries()
          .bulkCreateOrUpdate(List.of(create.withDomains(List.of(other.getFullyQualifiedName()))));
      assertEquals(
          List.of(other.getId()),
          admin.queries().get(id(query), "domains").getDomains().stream()
              .map(EntityReference::getId)
              .toList(),
          "the bulk write moved the query");
      awaitCostRecords(
          "the cost record follows its query moved in a bulk write", restricted, ids, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /**
   * An index built before cost records copied their query's access fields: its documents have none,
   * and one of them made {@code owners} a plain object, which no in-place mapping update turns into
   * the nested field the owner filter reads. The upgrade's rebuild must leave the same access
   * results as a fresh install. A stored cost record with no query, which only a direct database
   * write leaves, is left out instead of stopping the rebuild.
   */
  @Test
  void theUpgradeRebuildsACostIndexBuiltBeforeTheAccessFields(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    SearchRepository search = Entity.getSearchRepository();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_upgrade_own", cleanup);
      Domain other = createDomain(admin, p + "_upgrade_other", cleanup);
      Query ownQuery = createQuery(admin, ns, p + "_upgrade_own", own);
      Query otherQuery = createQuery(admin, ns, p + "_upgrade_other", other);
      String ownRecord = reportCost(admin, ownQuery);
      String otherRecord = reportCost(admin, otherQuery);
      OpenMetadataClient restricted = domainOnlyUser(admin, p + "_upgrade", own, cleanup);
      enableAccessControl(admin, cleanup);
      Set<String> both = Set.of(id(ownQuery), id(otherQuery));
      awaitCostRecords("both cost records are indexed", admin, both, both);

      cleanup.push(() -> QueryCostIndexRebuild.rebuildIfStale(search, Entity.getCollectionDAO()));
      UUID withoutQuery = insertCostRecordWithoutQuery();
      cleanup.push(() -> costRecordRows().deleteById(withoutQuery));
      replaceWithAnIndexBuiltBeforeTheAccessFields(
          search, Map.of(ownRecord, ownQuery, otherRecord, otherQuery));

      QueryCostIndexRebuild.rebuildIfStale(search, Entity.getCollectionDAO());

      awaitCostRecords("the rebuilt index holds every cost record", admin, both, both);
      awaitCostRecords(
          "the cost record of another domain's query is hidden after the upgrade",
          restricted,
          both,
          Set.of(id(ownQuery)));
      assertTrue(isCostIndexCurrent(), "the rebuild is recorded, so the next migrate skips it");
    } finally {
      drain(cleanup);
    }
  }

  /**
   * A rebuild that fails after writing part of its new index must not replace the live one: the
   * live index keeps serving, nothing is recorded, and the next migrate runs the rebuild again. The
   * failing cost record comes after a full page, so part of the new index is written before it.
   */
  @Test
  void aRebuildThatFailsPartwayLeavesTheLiveIndexAndRunsAgain(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    SearchRepository search = Entity.getSearchRepository();
    SearchIndexFactory serverFactory = search.getSearchIndexFactory();
    try {
      Query query = createQuery(admin, ns, ns.shortPrefix() + "_partway", null);
      List<UUID> rows = insertCostRecords(query, QueryCostIndexRebuild.BATCH_SIZE + 1);
      cleanup.push(() -> rebuildFromTheDatabase(search));
      cleanup.push(() -> rows.forEach(row -> costRecordRows().deleteById(row)));
      replaceWithAnIndexBuiltBeforeTheAccessFields(
          search, Map.of(rows.getFirst().toString(), query));
      String liveIndex = costIndexName(search);

      search.setSearchIndexFactory(failingOn(rows.getLast(), serverFactory));
      QueryCostIndexRebuild.rebuildIfStale(search, Entity.getCollectionDAO());
      search.setSearchIndexFactory(serverFactory);

      assertFalse(isCostIndexCurrent(), "a rebuild that failed is not recorded");
      assertEquals(
          Set.of(liveIndex),
          search.getSearchClient().listIndicesByPrefix(liveIndex),
          "the live index keeps serving and the partly written one is removed");
      QueryCostIndexRebuild.rebuildIfStale(search, Entity.getCollectionDAO());
      assertTrue(isCostIndexCurrent(), "the next run rebuilds the index and records it");
    } finally {
      search.setSearchIndexFactory(serverFactory);
      drain(cleanup);
    }
  }

  private static void awaitCostRecords(
      String description, OpenMetadataClient client, Set<String> queryIds, Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, costRecordQueryIds(client, queryIds)));
  }

  /** Waits until the cost records of all of {@code queryIds} hold {@code value} in {@code field}. */
  private static void awaitCostRecordsWith(
      String description,
      OpenMetadataClient client,
      Set<String> queryIds,
      String field,
      String value) {
    Map<String, Object> holdingValue =
        Map.of(
            "bool",
            Map.of(
                "must",
                List.of(
                    Map.of("terms", Map.of("query.id", List.copyOf(queryIds))),
                    Map.of("term", Map.of(field, value)))));
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(queryIds, costRecordQueryIds(client, holdingValue)));
  }

  private static Set<String> costRecordQueryIds(OpenMetadataClient client, Set<String> queryIds)
      throws Exception {
    return costRecordQueryIds(client, Map.of("terms", Map.of("query.id", List.copyOf(queryIds))));
  }

  private static Set<String> costRecordQueryIds(OpenMetadataClient client, Map<String, ?> query)
      throws Exception {
    String filter = MAPPER.writeValueAsString(Map.of("query", query));
    String response =
        client.search().query("*").index(COST_INDEX).queryFilter(filter).size(100).execute();
    Set<String> ids = new HashSet<>();
    MAPPER
        .readTree(response)
        .path("hits")
        .path("hits")
        .forEach(hit -> ids.add(hit.path("_source").path("query").path("id").asText()));
    return ids;
  }

  /** The SQL is unique to the test: a query's checksum must be. */
  private static Query createQuery(
      OpenMetadataClient admin, TestNamespace ns, String name, Domain domain) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    CreateQuery create =
        new CreateQuery()
            .withQuery("SELECT amount FROM " + name)
            .withService(schema.getService().getFullyQualifiedName())
            .withQueryDate(System.currentTimeMillis());
    if (domain != null) {
      create.withDomains(List.of(domain.getFullyQualifiedName()));
    }
    return admin.queries().create(create);
  }

  /** Records what the query cost and returns the cost record's id. */
  private static String reportCost(OpenMetadataClient admin, Query query) throws Exception {
    CreateQueryCostRecord cost =
        new CreateQueryCostRecord()
            .withTimestamp(System.currentTimeMillis())
            .withQueryReference(query.getEntityReference())
            .withCost(12.5)
            .withCount(3.0)
            .withTotalDuration(40.0);
    String created =
        admin
            .getHttpClient()
            .executeForString(
                HttpMethod.POST, "/v1/queryCostRecord", MAPPER.writeValueAsString(cost));
    return MAPPER.readTree(created).path("id").asText();
  }

  private static void patchQuery(OpenMetadataClient admin, Query query, String patch) {
    admin
        .getHttpClient()
        .executeForString(HttpMethod.PATCH, "/v1/queries/" + query.getId(), patch, JSON_PATCH);
  }

  /**
   * Replaces the cost index with one shaped as before cost records copied their query's access
   * fields, and records it as built from another mapping, as an upgraded cluster's index is.
   */
  private static void replaceWithAnIndexBuiltBeforeTheAccessFields(
      SearchRepository search, Map<String, Query> queriesByCostRecord) throws Exception {
    IndexMapping costs = search.getIndexMapping(Entity.QUERY_COST_RECORD);
    String indexName = costs.getIndexName(search.getClusterAlias());
    search.deleteIndex(costs);
    search
        .getSearchClient()
        .createIndex(
            indexName,
            "{\"mappings\":{\"properties\":{\"query\":{\"properties\":{\"id\":{\"type\":"
                + "\"keyword\"}}},\"timestamp\":{\"type\":\"date\"}}}}");
    boolean withOwnerObject = true;
    for (Map.Entry<String, Query> record : queriesByCostRecord.entrySet()) {
      Map<String, Object> document = new HashMap<>();
      document.put("query", Map.of("id", id(record.getValue())));
      document.put("timestamp", System.currentTimeMillis());
      document.put("cost", 12.5);
      if (withOwnerObject) {
        document.put("owners", Map.of("id", UUID.randomUUID().toString(), "type", "user"));
        withOwnerObject = false;
      }
      search
          .getSearchClient()
          .createEntity(indexName, record.getKey(), MAPPER.writeValueAsString(document));
    }
    recordAsBuiltFromAnOlderMapping();
  }

  private static void recordAsBuiltFromAnOlderMapping() {
    Entity.getCollectionDAO()
        .indexMappingVersionDAO()
        .upsertIndexMappingVersion(
            Entity.QUERY_COST_RECORD,
            "mapping-before-access-fields",
            "{}",
            "2.0.9",
            System.currentTimeMillis(),
            "QueryCostSearchAccessIT");
  }

  /** Leaves the cost index as the database has it, for the tests that run after. */
  private static void rebuildFromTheDatabase(SearchRepository search) {
    recordAsBuiltFromAnOlderMapping();
    QueryCostIndexRebuild.rebuildIfStale(search, Entity.getCollectionDAO());
  }

  private static boolean isCostIndexCurrent() throws IOException {
    return IndexMappingVersionTracker.create(Entity.getCollectionDAO())
        .isCurrent(Entity.QUERY_COST_RECORD);
  }

  private static String costIndexName(SearchRepository search) {
    return search.getIndexMapping(Entity.QUERY_COST_RECORD).getIndexName(search.getClusterAlias());
  }

  private static EntityTimeSeriesDAO costRecordRows() {
    return Entity.getCollectionDAO().queryCostRecordTimeSeriesDAO();
  }

  /** Cost records written straight to their table as the API stores them, oldest first. */
  private static List<UUID> insertCostRecords(Query query, int count) {
    long first = System.currentTimeMillis();
    List<UUID> rows = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      UUID row = UUID.randomUUID();
      costRecordRows()
          .insert(
              query.getFullyQualifiedName(),
              Entity.QUERY_COST_RECORD,
              JsonUtils.pojoToJson(
                  new QueryCostRecord()
                      .withId(row)
                      .withTimestamp(first + i)
                      .withQueryReference(query.getEntityReference())
                      .withCost(1.5)
                      .withCount(1.0)));
      rows.add(row);
    }
    return rows;
  }

  /** A stored cost record with no query, which only a direct database write leaves behind. */
  private static UUID insertCostRecordWithoutQuery() {
    UUID row = UUID.randomUUID();
    costRecordRows()
        .insert(
            "costRecordWithoutQuery_" + row,
            Entity.QUERY_COST_RECORD,
            JsonUtils.pojoToJson(
                new QueryCostRecord()
                    .withId(row)
                    .withTimestamp(System.currentTimeMillis())
                    .withCost(2.5)
                    .withCount(1.0)));
    return row;
  }

  /** Builds every document as the server does, except the given cost record's, which fails. */
  private static SearchIndexFactory failingOn(UUID costRecordId, SearchIndexFactory serverFactory) {
    return new SearchIndexFactory() {
      @Override
      public SearchIndex buildIndex(String entityType, Object entity) {
        if (entity instanceof QueryCostRecord costRecord
            && costRecordId.equals(costRecord.getId())) {
          throw new IllegalStateException("Cost record " + costRecordId + " cannot be built");
        }
        return serverFactory.buildIndex(entityType, entity);
      }
    };
  }

  private static String id(Query query) {
    return query.getId().toString();
  }

  private static String secretTag(TestNamespace ns, String suffix) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName("qcs_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8))
                    .withDescription("Classification for query cost search access tests"));
    ns.trackRoot(Entity.CLASSIFICATION, classification);
    return admin
        .tags()
        .create(
            new CreateTag()
                .withName("secret")
                .withDescription("Tag a deny rule hides")
                .withClassification(classification.getFullyQualifiedName()))
        .getFullyQualifiedName();
  }

  private static TagLabel tag(String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static Domain createDomain(
      OpenMetadataClient admin, String name, Deque<Runnable> cleanup) {
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Query cost search access test domain"));
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private static OpenMetadataClient domainOnlyUser(
      OpenMetadataClient admin, String prefix, Domain domain, Deque<Runnable> cleanup) {
    Role domainOnly = admin.roles().getByName("DomainOnlyAccessRole");
    return user(
        admin,
        new CreateUser()
            .withName(prefix + "_domain_only")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withRoles(List.of(domainOnly.getId())),
        cleanup);
  }

  private static OpenMetadataClient deniedUser(
      OpenMetadataClient admin,
      String prefix,
      String resource,
      String condition,
      Deque<Runnable> cleanup) {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_deny_" + resource)
                    .withDescription("Denies some " + resource + " entities")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("deny_" + resource)
                                .withResources(List.of(resource))
                                .withOperations(List.of(MetadataOperation.ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition(condition))));
    cleanup.push(() -> admin.policies().delete(policy.getId().toString()));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_deny_" + resource + "_role")
                    .withDescription("Role denying some " + resource + " entities")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    cleanup.push(() -> admin.roles().delete(role.getId().toString()));
    return user(
        admin,
        new CreateUser().withName(prefix + "_denied_" + resource).withRoles(List.of(role.getId())),
        cleanup);
  }

  private static OpenMetadataClient user(
      OpenMetadataClient admin, CreateUser create, Deque<Runnable> cleanup) {
    String email = create.getName() + "@test.openmetadata.org";
    User user = admin.users().create(create.withEmail(email));
    cleanup.push(() -> admin.users().delete(user.getId().toString(), Map.of("hardDelete", "true")));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static void enableAccessControl(OpenMetadataClient admin, Deque<Runnable> cleanup)
      throws Exception {
    String settingsJson =
        admin
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/system/settings/" + SettingsType.SEARCH_SETTINGS.value(),
                null);
    Settings settings = MAPPER.readValue(settingsJson, Settings.class);
    SearchSettings search = MAPPER.convertValue(settings.getConfigValue(), SearchSettings.class);
    if (Boolean.TRUE.equals(search.getGlobalSettings().getEnableAccessControl())) {
      return;
    }
    search.getGlobalSettings().setEnableAccessControl(true);
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/system/settings",
            MAPPER.writeValueAsString(
                new Settings()
                    .withConfigType(SettingsType.SEARCH_SETTINGS)
                    .withConfigValue(search)));
    cleanup.push(
        () -> {
          try {
            admin
                .getHttpClient()
                .executeForString(
                    HttpMethod.PUT,
                    "/v1/system/settings/reset/" + SettingsType.SEARCH_SETTINGS.value(),
                    null);
          } catch (Exception ignored) {
            // Best-effort restore.
          }
        });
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
      } catch (Exception ignored) {
        // Best-effort teardown; namespaces keep concurrent tests apart regardless.
      }
    }
  }
}

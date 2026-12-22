package org.openmetadata.it.tests.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.jdbi3.TestCaseResultRepository.TESTCASE_RESULT_EXTENSION;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
import java.util.function.UnaryOperator;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.CreateQueryCostRecord;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.QueryCostRecord;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityTimeSeriesDAO;
import org.openmetadata.service.jdbi3.TestCaseResultRepository;
import org.openmetadata.service.search.IndexMappingVersionTracker;
import org.openmetadata.service.search.QueryCostIndexRebuild;
import org.openmetadata.service.search.SearchIndexFactory;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.TimeSeriesIndexRebuild;
import org.openmetadata.service.search.indexes.SearchIndex;

/**
 * With access control on, search returns a document only where its caller may read what it
 * describes: a pipeline run where the pipeline is readable, a column where its table is, and a
 * user's email value only to admins and bots, though any caller may match on it.
 *
 * <p>The callers are users the harness signs tokens for, which a deployed cluster does not trust,
 * so these tests run embedded only.
 */
@Tag(TestLane.SEARCH_CLUSTER)
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
public class SearchAccessRulesIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String RUN_INDEX = "pipelineStatus";
  private static final String COST_INDEX = "queryCostRecord";
  private static final String RESULT_LIST = "/v1/dataQuality/testCases/testCaseResults/search/list";
  private static final String COLUMN_INDEX = "tableColumn";
  private static final String TABLE_INDEX = "table_search_index";
  private static final String USER_INDEX = "user_search_index";
  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  @Test
  void aRunIsFoundOnlyInItsPipelinesDomainAndFollowsItWhenItMoves(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_own", cleanup);
      Domain other = createDomain(admin, p + "_other", cleanup);
      PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
      Pipeline ownPipeline = createPipeline(admin, service, p + "_own_pl", own, List.of());
      Pipeline otherPipeline = createPipeline(admin, service, p + "_other_pl", other, List.of());
      reportRun(admin, ownPipeline);
      reportRun(admin, otherPipeline);
      OpenMetadataClient restricted = domainOnlyUser(admin, p, own, cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> both = Set.of(id(ownPipeline), id(otherPipeline));
      awaitRuns("both runs are indexed", admin, both, both);
      awaitRuns(
          "a run of the other domain's pipeline is hidden",
          restricted,
          both,
          Set.of(id(ownPipeline)));

      admin
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              "/v1/pipelines/" + otherPipeline.getId(),
              "[{\"op\":\"replace\",\"path\":\"/domains\",\"value\":[{\"id\":\""
                  + own.getId()
                  + "\",\"type\":\"domain\"}]}]",
              JSON_PATCH);
      awaitRuns("the run follows its pipeline into the caller's domain", restricted, both, both);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void resultSearchPagesAndTotalsUseTheCallersDomain(final TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final String prefix = ns.shortPrefix();
      final Domain own = createDomain(admin, prefix + "_own", cleanup);
      final Domain other = createDomain(admin, prefix + "_other", cleanup);
      final DatabaseSchema schema = resultSchema(ns);
      final TestCase allowed =
          reportTestCaseResult(admin, createTableInDomain(admin, schema, prefix + "_a", own));
      final TestCase excluded =
          reportTestCaseResult(admin, createTableInDomain(admin, schema, prefix + "_b", other));
      final OpenMetadataClient reader = resultReader(admin, prefix, own, cleanup);
      enableAccessControl(admin, cleanup);

      final String scope = schema.getFullyQualifiedName();
      awaitResultCases(
          admin, scope, Set.of(allowed.getFullyQualifiedName(), excluded.getFullyQualifiedName()));
      for (final boolean latest : List.of(false, true)) {
        assertResultPage(
            resultPage(reader, scope, latest, 1, 0), Set.of(allowed.getFullyQualifiedName()), 1);
        assertResultPage(resultPage(reader, scope, latest, 1, 1), Set.of(), 1);
        assertResultPage(
            resultPage(reader, scope, latest, 0, 0),
            latest ? Set.of(allowed.getFullyQualifiedName()) : Set.of(),
            1);
      }
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void existingResultsFollowDomainChangesOnTheirTable(final TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final String prefix = ns.shortPrefix();
      final Domain own = createDomain(admin, prefix + "_own", cleanup);
      final Domain other = createDomain(admin, prefix + "_other", cleanup);
      final DatabaseSchema schema = resultSchema(ns);
      final Table table = createTableInDomain(admin, schema, prefix + "_tbl", other);
      final TestCase testCase = reportTestCaseResult(admin, table);
      final OpenMetadataClient ownReader = resultReader(admin, prefix + "_own", own, cleanup);
      final OpenMetadataClient otherReader = resultReader(admin, prefix + "_other", other, cleanup);
      enableAccessControl(admin, cleanup);
      final String scope = schema.getFullyQualifiedName();
      final Set<String> visible = Set.of(testCase.getFullyQualifiedName());
      awaitResultCases(otherReader, scope, visible);
      final SearchRepository search = Entity.getSearchRepository();
      final TestCaseResult result = storedResult(testCase);
      final SearchIndexFactory factory = search.getSearchIndexFactory();
      final Map<String, Object> beforeMove =
          factory.buildIndex(Entity.TEST_CASE_RESULT, result).buildSearchIndexDoc();
      final String staged = stageUnrefreshedResult(search, result, cleanup);
      assertTrue(indexedResults(search, staged, result.getId()).isEmpty());

      patchResultParent(
          admin,
          "/v1/tables/" + table.getId(),
          "replace",
          "/domains",
          List.of(own.getEntityReference()));
      awaitResultCases(ownReader, scope, visible);
      awaitResultCases(otherReader, scope, Set.of());
      final JsonNode domains =
          indexedResults(search, staged, result.getId()).path(0).path("_source").path("domains");
      assertEquals(own.getId().toString(), domains.path(0).path("id").asText());

      // The write was prepared before the move and finishes after the domain refresh.
      search.setSearchIndexFactory(rewriteResult(result.getId(), factory, ignored -> beforeMove));
      try {
        search.createTimeSeriesEntity(result);
      } finally {
        search.setSearchIndexFactory(factory);
      }
      awaitResultCases(ownReader, scope, visible);
      awaitResultCases(otherReader, scope, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void resultAccessFollowsTheLinkedTableWhenTheCaseHasAnExplicitDomain(final TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final String prefix = ns.shortPrefix();
      final Domain own = createDomain(admin, prefix + "_own", cleanup);
      final Domain other = createDomain(admin, prefix + "_other", cleanup);
      final DatabaseSchema schema = resultSchema(ns);
      final DatabaseSchema destinationSchema =
          DatabaseSchemaTestFactory.createSimpleWithName(
              "dst" + prefix, ns, DatabaseServiceTestFactory.createSnowflake(ns));
      final Table original = createTableInDomain(admin, schema, prefix + "_a", own);
      final Table destination = createTableInDomain(admin, destinationSchema, prefix + "_b", other);
      final TestCase testCase = createRowCountCase(admin, original);
      final String path = "/v1/dataQuality/testCases/" + testCase.getId();
      patchResultParent(admin, path, "add", "/domains", List.of(other.getEntityReference()));
      assertEquals(
          other.getId(),
          admin
              .testCases()
              .get(testCase.getId().toString(), "domains")
              .getDomains()
              .getFirst()
              .getId());
      reportTestCaseResult(admin, testCase);
      final OpenMetadataClient ownReader = resultReader(admin, prefix + "_own", own, cleanup);
      final OpenMetadataClient otherReader = resultReader(admin, prefix + "_other", other, cleanup);
      enableAccessControl(admin, cleanup);

      final String scope = schema.getFullyQualifiedName();
      final Set<String> visible = Set.of(testCase.getFullyQualifiedName());
      awaitResultCases(ownReader, scope, visible);
      awaitResultCases(otherReader, scope, Set.of());

      patchResultParent(
          admin,
          path,
          "replace",
          "/entityLink",
          "<#E::table::" + destination.getFullyQualifiedName() + ">");
      awaitResultCases(otherReader, destination.getFullyQualifiedName(), visible);
      awaitResultCases(ownReader, scope, Set.of());
      awaitResultCases(admin, original.getFullyQualifiedName(), Set.of());
      assertResultParents(admin, testCase, destination);

      patchResultParent(
          admin,
          "/v1/tables/" + destination.getId(),
          "replace",
          "/domains",
          List.of(own.getEntityReference()));
      awaitResultCases(ownReader, destination.getFullyQualifiedName(), visible);
      awaitResultCases(otherReader, destination.getFullyQualifiedName(), Set.of());
      admin
          .tables()
          .delete(original.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      Awaitility.await()
          .atMost(Duration.ofSeconds(60))
          .untilAsserted(
              () -> {
                final OpenMetadataException missing =
                    assertThrows(
                        OpenMetadataException.class,
                        () -> admin.tables().get(original.getId().toString()));
                assertEquals(404, missing.getStatusCode());
              });
      awaitResultCases(ownReader, destination.getFullyQualifiedName(), visible);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void existingResultsFollowColumnChangesWithinTheirTable(final TestNamespace ns)
      throws IOException {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.shortPrefix() + "_tbl")
                    .withDatabaseSchema(resultSchema(ns).getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column().withName("amount").withDataType(ColumnDataType.INT),
                            new Column().withName("balance").withDataType(ColumnDataType.INT))));
    final TestCase testCase =
        TestCaseBuilder.create(admin)
            .name("not_null")
            .forColumn(table, "amount")
            .testDefinition("columnValuesToBeNotNull")
            .create();
    reportTestCaseResult(admin, testCase);
    final String tableFqn = table.getFullyQualifiedName();
    final Set<String> resultCases = Set.of(testCase.getFullyQualifiedName());
    awaitResultCases(admin, tableFqn + ".amount", resultCases);

    final String link = "<#E::table::" + tableFqn + "::columns::balance>";
    patchResultParent(
        admin, "/v1/dataQuality/testCases/" + testCase.getId(), "replace", "/entityLink", link);
    assertEquals(link, admin.testCases().get(testCase.getId().toString()).getEntityLink());
    awaitResultCases(admin, tableFqn + ".balance", resultCases);
    awaitResultCases(admin, tableFqn + ".amount", Set.of());
  }

  private static void assertResultParents(
      final OpenMetadataClient admin, final TestCase testCase, final Table destination)
      throws IOException {
    final SearchRepository search = Entity.getSearchRepository();
    final String index =
        search.getIndexMapping(Entity.TEST_CASE_RESULT).getIndexName(search.getClusterAlias());
    final JsonNode source =
        indexedResults(search, index, storedResult(testCase).getId()).path(0).path("_source");
    final TestCase moved =
        admin.testCases().get(testCase.getId().toString(), "testSuite,testSuites");
    assertEquals(destination.getId().toString(), source.path("table").path("id").asText());
    assertEquals(
        destination.getDatabase().getId().toString(), source.path("database").path("id").asText());
    assertEquals(
        destination.getDatabaseSchema().getId().toString(),
        source.path("databaseSchema").path("id").asText());
    assertEquals(
        destination.getService().getId().toString(), source.path("service").path("id").asText());
    assertEquals(destination.getServiceType().value(), source.path("serviceType").asText());
    assertEquals(
        moved.getTestSuite().getId().toString(), source.path("testSuite").path("id").asText());
    assertEquals(
        moved.getTestSuites().getFirst().getId().toString(),
        source.path("testSuites").path(0).path("id").asText());
  }

  @Test
  void existingResultsFollowDomainChangesInheritedFromTheirService(final TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final String prefix = ns.shortPrefix();
      final Domain own = createDomain(admin, prefix + "_own", cleanup);
      final Domain other = createDomain(admin, prefix + "_other", cleanup);
      final var service = DatabaseServiceTestFactory.createPostgres(ns);
      final String path = "/v1/services/databaseServices/" + service.getId();
      patchResultParent(admin, path, "add", "/domains", List.of(other.getEntityReference()));
      final DatabaseSchema schema =
          DatabaseSchemaTestFactory.createSimpleWithName("sc" + prefix, ns, service);
      final TestCase testCase =
          reportTestCaseResult(admin, createTableInDomain(admin, schema, prefix + "_tbl", null));
      final int historySize = 501;
      addHistoricalResults(testCase, historySize - 1);
      final OpenMetadataClient ownReader = resultReader(admin, prefix + "_own", own, cleanup);
      final OpenMetadataClient otherReader = resultReader(admin, prefix + "_other", other, cleanup);
      enableAccessControl(admin, cleanup);
      final String scope = schema.getFullyQualifiedName();
      awaitResultTotal(otherReader, scope, historySize);

      patchResultParent(admin, path, "replace", "/domains", List.of(own.getEntityReference()));
      awaitResultTotal(ownReader, scope, historySize);
      awaitResultTotal(otherReader, scope, 0);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void existingResultsFollowRenamedAndDeletedDomains(final TestNamespace ns) throws IOException {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      final String prefix = ns.shortPrefix();
      final Domain inherited = createDomain(admin, prefix + "_inherited", cleanup);
      final Domain parent = createDomain(admin, prefix + "_parent", cleanup);
      final Domain assigned = createDomain(admin, prefix + "_child", parent, cleanup);
      final var service = DatabaseServiceTestFactory.createPostgres(ns);
      patchResultParent(
          admin,
          "/v1/services/databaseServices/" + service.getId(),
          "add",
          "/domains",
          List.of(inherited.getEntityReference()));
      final DatabaseSchema schema =
          DatabaseSchemaTestFactory.createSimpleWithName("sc" + prefix, ns, service);
      final Table table = createTableInDomain(admin, schema, prefix + "_tbl", assigned);
      final TestCase testCase = reportTestCaseResult(admin, table);
      final UUID resultId = storedResult(testCase).getId();
      final Table parentTable = createTableInDomain(admin, schema, prefix + "_parent_tbl", parent);
      final UUID parentResultId = storedResult(reportTestCaseResult(admin, parentTable)).getId();
      final OpenMetadataClient reader =
          resultReader(admin, prefix + "_inherited", inherited, cleanup);
      enableAccessControl(admin, cleanup);
      awaitResultCases(reader, table.getFullyQualifiedName(), Set.of());
      awaitIndexedResultDomain(resultId, assigned.getFullyQualifiedName());

      final String renamed = prefix + "_renamed";
      patchResultParent(admin, "/v1/domains/" + parent.getId(), "replace", "/name", renamed);
      awaitIndexedResultDomain(resultId, renamed + "." + assigned.getName());
      awaitIndexedResultDomain(parentResultId, renamed);

      admin.domains().delete(parent.getId().toString(), Map.of("recursive", "true"));
      awaitIndexedResultDomain(resultId, inherited.getFullyQualifiedName());
      awaitIndexedResultDomain(parentResultId, inherited.getFullyQualifiedName());
      awaitResultCases(
          reader, table.getFullyQualifiedName(), Set.of(testCase.getFullyQualifiedName()));
    } finally {
      drain(cleanup);
    }
  }

  private static void awaitIndexedResultDomain(final UUID resultId, final String domainFqn) {
    final SearchRepository search = Entity.getSearchRepository();
    final String index =
        search.getIndexMapping(Entity.TEST_CASE_RESULT).getIndexName(search.getClusterAlias());
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> {
              final JsonNode domains =
                  indexedResults(search, index, resultId).path(0).path("_source").path("domains");
              assertEquals(1, domains.size());
              assertEquals(domainFqn, domains.path(0).path("fullyQualifiedName").asText());
            });
  }

  private static void addHistoricalResults(final TestCase testCase, final int count)
      throws IOException {
    final SearchRepository search = Entity.getSearchRepository();
    final TestCaseResult first = storedResult(testCase);
    final Map<String, Object> initial =
        search
            .getSearchIndexFactory()
            .buildIndex(Entity.TEST_CASE_RESULT, first)
            .buildSearchIndexDoc();
    final Map<String, Map<String, Object>> documents = new HashMap<>();
    final var rows = Entity.getCollectionDAO().testCaseResultTimeSeriesDao();
    for (int i = 1; i <= count; i++) {
      final UUID id = UUID.randomUUID();
      final long timestamp = first.getTimestamp() + i;
      final TestCaseResult result =
          new TestCaseResult()
              .withId(id)
              .withTestCaseFQN(testCase.getFullyQualifiedName())
              .withTimestamp(timestamp)
              .withTestCaseStatus(TestCaseStatus.Success);
      rows.insert(
          testCase.getFullyQualifiedName(),
          TESTCASE_RESULT_EXTENSION,
          Entity.TEST_CASE_RESULT,
          JsonUtils.pojoToJson(result),
          (UUID) null);
      final Map<String, Object> copy = new HashMap<>(initial);
      copy.put("id", id.toString());
      copy.put("timestamp", timestamp);
      copy.put("@timestamp", timestamp);
      documents.put(id.toString(), copy);
    }
    final String index =
        search.getIndexMapping(Entity.TEST_CASE_RESULT).getIndexName(search.getClusterAlias());
    search.getSearchClient().writeRebuildBatch(index, documents);
    search.getSearchClient().refreshIndex(index);
  }

  private static void awaitResultTotal(
      final OpenMetadataClient client, final String scope, final int count) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () -> assertResultPage(resultPage(client, scope, false, 0, 0), Set.of(), count));
  }

  private static void patchResultParent(
      final OpenMetadataClient admin,
      final String path,
      final String operation,
      final String field,
      final Object value)
      throws IOException {
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            path,
            MAPPER.writeValueAsString(
                List.of(Map.of("op", operation, "path", field, "value", value))),
            JSON_PATCH);
  }

  private static String stageUnrefreshedResult(
      final SearchRepository search, final TestCaseResult result, final Deque<Runnable> cleanup)
      throws IOException {
    final String stage =
        search
            .createReindexHandler()
            .reCreateIndexes(Set.of(Entity.TEST_CASE_RESULT))
            .getStagedIndex(Entity.TEST_CASE_RESULT)
            .orElseThrow();
    cleanup.push(
        () -> {
          try {
            search.getSearchClient().deleteIndex(stage);
          } finally {
            search.unregisterStagedIndex(Entity.TEST_CASE_RESULT, stage);
          }
        });
    final var document =
        search
            .getSearchIndexFactory()
            .buildIndex(Entity.TEST_CASE_RESULT, result)
            .buildSearchIndexDoc();
    final var response =
        search
            .getSearchClient()
            .rawSearchRequest(
                "PUT",
                "/" + stage + "/_doc/" + result.getId() + "?refresh=false",
                MAPPER.writeValueAsString(document));
    assertEquals(201, response.statusCode(), response.body());
    return stage;
  }

  private static JsonNode indexedResults(
      final SearchRepository search, final String index, final UUID resultId) throws IOException {
    final var response =
        search
            .getSearchClient()
            .rawSearchRequest(
                "POST",
                "/" + index + "/_search",
                MAPPER.writeValueAsString(
                    Map.of("query", Map.of("ids", Map.of("values", List.of(resultId))))));
    assertEquals(200, response.statusCode(), response.body());
    return MAPPER.readTree(response.body()).path("hits").path("hits");
  }

  @Test
  void theUpgradeRebuildsTestResultsWithKeywordDomains(final TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Deque<Runnable> cleanup = new ArrayDeque<>();
    final SearchRepository search = Entity.getSearchRepository();
    try {
      final String prefix = ns.shortPrefix();
      final Domain own = createDomain(admin, prefix + "_own", cleanup);
      final Domain other = createDomain(admin, prefix + "_other", cleanup);
      final DatabaseSchema schema = resultSchema(ns);
      final TestCase testCase =
          reportTestCaseResult(admin, createTableInDomain(admin, schema, prefix + "_tbl", own));
      final Table otherTable = createTableInDomain(admin, schema, prefix + "_other_tbl", other);
      final TestCase excluded = reportTestCaseResult(admin, otherTable);
      final OpenMetadataClient reader = resultReader(admin, prefix, own, cleanup);
      enableAccessControl(admin, cleanup);
      final Set<String> both =
          Set.of(testCase.getFullyQualifiedName(), excluded.getFullyQualifiedName());
      awaitResultCases(admin, schema.getFullyQualifiedName(), both);

      cleanup.push(
          () ->
              TimeSeriesIndexRebuild.rebuildAccessIndicesOnUpgrade(
                  search, Entity.getCollectionDAO()));
      final UUID withoutCase = insertResultWithoutCase();
      cleanup.push(
          () -> Entity.getCollectionDAO().testCaseResultTimeSeriesDao().deleteById(withoutCase));
      final TestCaseResult result = storedResult(testCase);
      final TestCaseResult movedResult = storedResult(excluded);
      final String liveIndex = replaceWithLegacyResultIndex(search, List.of(result, movedResult));
      final IndexMappingVersionTracker tracker =
          IndexMappingVersionTracker.create(Entity.getCollectionDAO());
      final SearchIndexFactory factory = search.getSearchIndexFactory();
      search.setSearchIndexFactory(
          rewriteResult(
              result.getId(),
              factory,
              document -> {
                document.put("domains", "invalid object");
                return document;
              }));
      try {
        TimeSeriesIndexRebuild.rebuildAccessIndicesOnUpgrade(search, Entity.getCollectionDAO());
      } finally {
        search.setSearchIndexFactory(factory);
      }
      assertFalse(tracker.isCurrent(Entity.TEST_CASE_RESULT));
      assertEquals(Set.of(liveIndex), search.getSearchClient().listIndicesByPrefix(liveIndex));
      assertEquals(1, indexedResults(search, liveIndex, result.getId()).size());

      final Map<String, Object> beforeMove =
          factory.buildIndex(Entity.TEST_CASE_RESULT, movedResult).buildSearchIndexDoc();
      patchResultParent(
          admin,
          "/v1/tables/" + otherTable.getId(),
          "replace",
          "/domains",
          List.of(own.getEntityReference()));
      search.setSearchIndexFactory(
          rewriteResult(movedResult.getId(), factory, ignored -> beforeMove));
      try {
        TimeSeriesIndexRebuild.rebuildAccessIndicesOnUpgrade(search, Entity.getCollectionDAO());
      } finally {
        search.setSearchIndexFactory(factory);
      }
      awaitResultCases(admin, schema.getFullyQualifiedName(), both);
      awaitResultCases(reader, schema.getFullyQualifiedName(), both);
      assertTrue(indexedResults(search, liveIndex, withoutCase).isEmpty());
      assertTrue(tracker.isCurrent(Entity.TEST_CASE_RESULT));
    } finally {
      drain(cleanup);
    }
  }

  private static DatabaseSchema resultSchema(final TestNamespace ns) {
    return DatabaseSchemaTestFactory.createSimpleWithName(
        "sc" + ns.shortPrefix(), ns, DatabaseServiceTestFactory.createPostgres(ns));
  }

  private static TestCase reportTestCaseResult(final OpenMetadataClient admin, final Table table) {
    final TestCase testCase = createRowCountCase(admin, table);
    reportTestCaseResult(admin, testCase);
    return testCase;
  }

  private static TestCase createRowCountCase(final OpenMetadataClient admin, final Table table) {
    return TestCaseBuilder.create(admin)
        .name("row_count")
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "1")
        .create();
  }

  private static void reportTestCaseResult(
      final OpenMetadataClient admin, final TestCase testCase) {
    admin
        .testCaseResults()
        .create(
            testCase.getFullyQualifiedName(),
            new CreateTestCaseResult()
                .withTimestamp(System.currentTimeMillis())
                .withTestCaseStatus(TestCaseStatus.Success)
                .withResult("row count"));
  }

  private static TestCaseResult storedResult(final TestCase testCase) {
    final TestCaseResultRepository results =
        (TestCaseResultRepository) Entity.getEntityTimeSeriesRepository(Entity.TEST_CASE_RESULT);
    return results.getLatestRecord(testCase.getFullyQualifiedName(), TESTCASE_RESULT_EXTENSION);
  }

  private static OpenMetadataClient resultReader(
      final OpenMetadataClient admin,
      final String prefix,
      final Domain domain,
      final Deque<Runnable> cleanup) {
    final Role domainOnly = admin.roles().getByName("DomainOnlyAccessRole");
    final Role dataConsumer = admin.roles().getByName("DataConsumer");
    return user(
        admin,
        new CreateUser()
            .withName(prefix + "_result_reader")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withRoles(List.of(domainOnly.getId(), dataConsumer.getId())),
        cleanup);
  }

  private static void awaitResultCases(
      final OpenMetadataClient reader, final String scope, final Set<String> expected) {
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(
            () ->
                assertResultPage(
                    resultPage(reader, scope, false, 10, 0), expected, expected.size()));
  }

  private static JsonNode resultPage(
      final OpenMetadataClient reader,
      final String scope,
      final boolean latest,
      final int limit,
      final int offset)
      throws IOException {
    final Map<String, String> query =
        Map.of(
            "entityFQN",
            scope,
            "latest",
            Boolean.toString(latest),
            "limit",
            Integer.toString(limit),
            "offset",
            Integer.toString(offset));
    final String response =
        reader
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                RESULT_LIST,
                null,
                RequestOptions.builder().queryParams(query).build());
    return MAPPER.readTree(response);
  }

  private static void assertResultPage(
      final JsonNode page, final Set<String> expected, final int total) {
    final Set<String> cases = new HashSet<>();
    page.path("data").forEach(row -> cases.add(row.path("testCaseFQN").asText()));
    assertEquals(expected, cases);
    assertEquals(expected.size(), page.path("data").size());
    assertEquals(total, page.path("paging").path("total").asInt());
  }

  private static String replaceWithLegacyResultIndex(
      final SearchRepository search, final List<TestCaseResult> results) throws IOException {
    final IndexMapping mapping = search.getIndexMapping(Entity.TEST_CASE_RESULT);
    final String index = mapping.getIndexName(search.getClusterAlias());
    recordAsBuiltFromAnOlderMapping(Entity.TEST_CASE_RESULT);
    search.deleteIndex(mapping);
    search
        .getSearchClient()
        .createIndex(
            index,
            """
            {"mappings":{"properties":{"domains":{"properties":{"id":{"type":"text"}}}}}}
            """);
    for (final TestCaseResult result : results) {
      final Map<String, Object> document =
          search
              .getSearchIndexFactory()
              .buildIndex(Entity.TEST_CASE_RESULT, result)
              .buildSearchIndexDoc();
      search
          .getSearchClient()
          .createEntity(index, result.getId().toString(), MAPPER.writeValueAsString(document));
    }
    return index;
  }

  private static UUID insertResultWithoutCase() {
    final UUID id = UUID.randomUUID();
    final String fqn = "resultWithoutCase_" + id;
    Entity.getCollectionDAO()
        .testCaseResultTimeSeriesDao()
        .insert(
            fqn,
            TESTCASE_RESULT_EXTENSION,
            Entity.TEST_CASE_RESULT,
            JsonUtils.pojoToJson(
                new TestCaseResult()
                    .withId(id)
                    .withTestCaseFQN(fqn)
                    .withTimestamp(System.currentTimeMillis())
                    .withTestCaseStatus(TestCaseStatus.Success)),
            (UUID) null);
    return id;
  }

  private static SearchIndexFactory rewriteResult(
      final UUID id,
      final SearchIndexFactory factory,
      final UnaryOperator<Map<String, Object>> rewrite) {
    return new SearchIndexFactory() {
      @Override
      public SearchIndex buildIndex(String type, Object entity) {
        final SearchIndex original = factory.buildIndex(type, entity);
        SearchIndex index = original;
        if (entity instanceof TestCaseResult result && id.equals(result.getId())) {
          index =
              new SearchIndex() {
                @Override
                public Object getEntity() {
                  return entity;
                }

                @Override
                public String getEntityTypeName() {
                  return type;
                }

                @Override
                public Map<String, Object> buildSearchIndexDocInternal(
                    Map<String, Object> ignored) {
                  return rewrite.apply(original.buildSearchIndexDoc());
                }
              };
        }
        return index;
      }
    };
  }

  @Test
  void aTagDenyOnPipelinesReachesTheirRunsIncludingTagsOnTasks(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "runs");
      PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
      Pipeline tagged =
          admin
              .pipelines()
              .create(
                  new CreatePipeline()
                      .withName(p + "_tagged")
                      .withService(service.getFullyQualifiedName())
                      .withTags(List.of(tag(secret))));
      Pipeline taskTagged =
          createPipeline(
              admin,
              service,
              p + "_task_tagged",
              null,
              List.of(new Task().withName("extract").withTags(List.of(tag(secret)))));
      Pipeline plain = createPipeline(admin, service, p + "_plain", null, List.of());
      for (Pipeline pipeline : List.of(tagged, taskTagged, plain)) {
        reportRun(admin, pipeline);
      }
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.PIPELINE, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> all = Set.of(id(tagged), id(taskTagged), id(plain));
      awaitRuns("every run is indexed", admin, all, all);
      awaitRuns("runs of denied pipelines are hidden", restricted, all, Set.of(id(plain)));
    } finally {
      drain(cleanup);
    }
  }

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

  /** A query without domains of its own inherits its table's, and moves when the table does. */
  @Test
  void aCostRecordFollowsTheDomainItsQueryInheritsFromItsTable(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_inherit_own", cleanup);
      Domain other = createDomain(admin, p + "_inherit_other", cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table table = createTableInDomain(admin, schema, p + "_used", own);
      Query query =
          admin
              .queries()
              .create(
                  new CreateQuery()
                      .withQuery("SELECT amount FROM " + p + "_inherits")
                      .withService(schema.getService().getFullyQualifiedName())
                      .withQueryUsedIn(List.of(table.getEntityReference()))
                      .withQueryDate(System.currentTimeMillis()));
      reportCost(admin, query);
      OpenMetadataClient restricted = domainOnlyUser(admin, p + "_inherit", own, cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("a query inheriting the caller's domain", restricted, ids, ids);

      admin
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              "/v1/tables/" + table.getId(),
              "[{\"op\":\"replace\",\"path\":\"/domains\",\"value\":[{\"id\":\""
                  + other.getId()
                  + "\",\"type\":\"domain\"}]}]",
              JSON_PATCH);
      awaitCostRecords(
          "the cost record follows the domain its query inherits", restricted, ids, Set.of());
      awaitCostRecords("the admin still finds it", admin, ids, ids);
    } finally {
      drain(cleanup);
    }
  }

  /** The domain a query inherits also changes when it is used in other tables. */
  @Test
  void aCostRecordFollowsItsQueryToATableOfAnotherDomain(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain own = createDomain(admin, p + "_usedin_own", cleanup);
      Domain other = createDomain(admin, p + "_usedin_other", cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table ownTable = createTableInDomain(admin, schema, p + "_own_table", own);
      Table otherTable = createTableInDomain(admin, schema, p + "_other_table", other);
      Query query =
          admin
              .queries()
              .create(
                  new CreateQuery()
                      .withQuery("SELECT amount FROM " + p + "_moves_tables")
                      .withService(schema.getService().getFullyQualifiedName())
                      .withQueryUsedIn(List.of(ownTable.getEntityReference()))
                      .withQueryDate(System.currentTimeMillis()));
      reportCost(admin, query);
      OpenMetadataClient restricted = domainOnlyUser(admin, p + "_usedin", own, cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("a query used in a table of the caller's domain", restricted, ids, ids);

      patchQuery(
          admin,
          query,
          "[{\"op\":\"replace\",\"path\":\"/queryUsedIn\",\"value\":[{\"id\":\""
              + otherTable.getId()
              + "\",\"type\":\"table\"}]}]");
      awaitCostRecords(
          "the cost record follows its query to a table of another domain",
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
      assertTrue(
          IndexMappingVersionTracker.create(Entity.getCollectionDAO())
              .isCurrent(Entity.QUERY_COST_RECORD),
          "the rebuild is recorded, so the next migrate leaves the index alone");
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

  @Test
  void aColumnIsHiddenWhenATagOnAnotherColumnDeniesItsTable(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "columns");
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table denied =
          admin
              .tables()
              .create(
                  new CreateTable()
                      .withName(p + "_denied")
                      .withDatabaseSchema(schema.getFullyQualifiedName())
                      .withColumns(
                          List.of(
                              new Column()
                                  .withName("tagged")
                                  .withDataType(ColumnDataType.INT)
                                  .withTags(List.of(tag(secret))),
                              new Column().withName("plain").withDataType(ColumnDataType.INT))));
      Table readable =
          admin
              .tables()
              .create(
                  new CreateTable()
                      .withName(p + "_readable")
                      .withDatabaseSchema(schema.getFullyQualifiedName())
                      .withColumns(
                          List.of(
                              new Column().withName("plain").withDataType(ColumnDataType.INT))));
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.TABLE, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);

      String deniedPlain = denied.getFullyQualifiedName() + ".plain";
      String readablePlain = readable.getFullyQualifiedName() + ".plain";
      Set<String> both = Set.of(deniedPlain, readablePlain);
      awaitColumns("both untagged columns are indexed", admin, schema, both, both);
      awaitColumns(
          "the untagged column of the denied table is hidden",
          restricted,
          schema,
          both,
          Set.of(readablePlain));
    } finally {
      drain(cleanup);
    }
  }

  /**
   * Tag and glossary term asset counts are searches over the same assets as their asset listings,
   * so they count only the assets the caller's search access policies let them see.
   */
  @Test
  void tagAndGlossaryTermAssetCountsLeaveOutAssetsTheCallerMayNotView(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "counts");
      // Upper case and an accent: the counts must leave folding them to the search field
      String counted = secretTag(ns, "Counted_Café");
      Glossary glossary = GlossaryTestFactory.createSimple(ns);
      GlossaryTerm term = GlossaryTermTestFactory.createWithName(ns, glossary, "Counted_Café");
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      createTaggedTable(admin, schema, p + "_open", List.of(tag(counted), termLabel(term)));
      createTaggedTable(
          admin, schema, p + "_hidden", List.of(tag(counted), termLabel(term), tag(secret)));
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.TABLE, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);
      String tagCounts = "/v1/tags/assets/counts";
      String termCounts =
          "/v1/glossaryTerms/assets/counts?parent="
              + URLEncoder.encode(glossary.getFullyQualifiedName(), StandardCharsets.UTF_8);
      String termFqn = term.getFullyQualifiedName();

      awaitAssetCount("admin counts both tables", admin, termCounts, termFqn, 2);
      awaitAssetCount("the hidden table is left out", restricted, termCounts, termFqn, 1);
      // Both tables are indexed with every label by now. The tag counts cover every tag in the
      // catalog, so each is read once rather than polled.
      assertEquals(2, assetCount(admin, tagCounts, counted));
      assertEquals(1, assetCount(restricted, tagCounts, counted));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void userSearchMatchesEmailsForAnyCallerButReturnsThemOnlyToAdmins(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String name = p + "_listed";
      String email = name + "@test.openmetadata.org";
      User listed = admin.users().create(new CreateUser().withName(name).withEmail(email));
      cleanup.push(() -> hardDelete(admin, listed));
      OpenMetadataClient caller = user(admin, new CreateUser().withName(p + "_caller"), cleanup);

      Awaitility.await("an admin finds the user by its email and reads it back")
          .atMost(Duration.ofSeconds(60))
          .pollInterval(Duration.ofSeconds(2))
          .untilAsserted(
              () -> assertEquals(email, userHit(admin, email, name).path("email").asText()));
      assertEquals(email, fieldQueryHit(admin, name).path("email").asText());
      assertTrue(aggregate(admin, aggregateRequest(name)).contains(email));

      assertFalse(userHit(caller, name).has("email"), "query hit");
      assertFalse(fieldQueryHit(caller, name).has("email"), "field query hit");
      String topHits =
          caller
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  "/v1/search/aggregate",
                  null,
                  RequestOptions.builder()
                      .queryParam("index", USER_INDEX)
                      .queryParam("field", "name.keyword")
                      .queryParam("value", ".*")
                      .queryParam("sourceFields", "*")
                      .queryParam("q", nameFilter(name))
                      .build());
      assertTrue(topHits.contains(name), topHits);
      assertFalse(topHits.contains(email), "GET aggregate top hits: " + topHits);
      String postTopHits = aggregate(caller, aggregateRequest(name));
      assertTrue(postTopHits.contains(name), postTopHits);
      assertFalse(postTopHits.contains(email), "POST aggregate top hits: " + postTopHits);

      String byAddress = caller.search().query(email).index(USER_INDEX).size(10).execute();
      assertTrue(hitNames(byAddress).contains(name), "not found by email: " + byAddress);
      assertFalse(byAddress.contains(email), "email value returned: " + byAddress);
      String byTerm =
          caller
              .search()
              .query("*")
              .index(USER_INDEX)
              .queryFilter("{\"query\":{\"term\":{\"email.keyword\":\"" + email + "\"}}}")
              .execute();
      assertTrue(hitNames(byTerm).contains(name), "not found by term query: " + byTerm);
      assertFalse(byTerm.contains(email), "email value returned: " + byTerm);
      String byField = fieldQuery(caller, "email.keyword", email);
      assertTrue(hitNames(byField).contains(name), "not found by field query: " + byField);
      assertFalse(byField.contains(email), "email value returned: " + byField);
      caller.search().query("@timestamp").index("table_search_index").execute();

      List<Executable> emailValueReads =
          List.of(
              () ->
                  caller
                      .search()
                      .query("*")
                      .index(USER_INDEX)
                      .sortBy("email.keyword", "asc")
                      .execute(),
              () -> aggregateOnEmail(caller));
      for (Executable valueRead : emailValueReads) {
        OpenMetadataException refused = assertThrows(OpenMetadataException.class, valueRead);
        assertEquals(403, refused.getStatusCode(), refused.getMessage());
      }
      admin.search().query("*").index(USER_INDEX).sortBy("email.keyword", "asc").execute();
      assertTrue(aggregateOnEmail(admin).contains(email));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void aTeamOnlyPolicyHidesTeamOwnedTablesFromOutsidersInSearch(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Team department =
          createTeam(admin, p + "_dept", CreateTeam.TeamType.DEPARTMENT, null, cleanup);
      Team group =
          createTeam(admin, p + "_group", CreateTeam.TeamType.GROUP, department.getId(), cleanup);
      Team sibling =
          createTeam(admin, p + "_sibling", CreateTeam.TeamType.GROUP, department.getId(), cleanup);
      attachTeamTableDenyPolicy(admin, p + "_team_only", department, "!matchTeam()", cleanup);
      User colleague =
          createUserEntity(
              admin,
              new CreateUser().withName(p + "_colleague").withTeams(List.of(group.getId())),
              cleanup);
      OpenMetadataClient member =
          user(
              admin,
              new CreateUser().withName(p + "_member").withTeams(List.of(group.getId())),
              cleanup);
      OpenMetadataClient outsider =
          user(admin, new CreateUser().withName(p + "_outsider"), cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table groupTable =
          createTable(
              admin, schema, p + "_group_tbl", List.of(group.getEntityReference()), List.of());
      Table siblingTable =
          createTable(
              admin, schema, p + "_sibling_tbl", List.of(sibling.getEntityReference()), List.of());
      Table colleagueTable =
          createTable(
              admin,
              schema,
              p + "_colleague_tbl",
              List.of(colleague.getEntityReference()),
              List.of());
      Table openTable = createTable(admin, schema, p + "_open_tbl", List.of(), List.of());
      enableAccessControl(admin, cleanup);

      Set<String> all =
          Set.of(fqn(groupTable), fqn(siblingTable), fqn(colleagueTable), fqn(openTable));
      awaitTables("all tables are indexed", admin, all, all);
      awaitTables(
          "outsider cannot search tables owned by teams under the team-only department",
          outsider,
          all,
          Set.of(fqn(colleagueTable), fqn(openTable)));
      awaitTables(
          "department member searches team-owned and colleague-owned tables under their department",
          member,
          all,
          Set.of(fqn(groupTable), fqn(siblingTable), fqn(colleagueTable)));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void compoundIsOwnerAndMatchTeamScopesSearchToCallerOwnedTeamAssets(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Team department =
          createTeam(admin, p + "_cdept", CreateTeam.TeamType.DEPARTMENT, null, cleanup);
      Team group =
          createTeam(admin, p + "_cgroup", CreateTeam.TeamType.GROUP, department.getId(), cleanup);
      Team sibling =
          createTeam(
              admin, p + "_csibling", CreateTeam.TeamType.GROUP, department.getId(), cleanup);
      attachTeamTableDenyPolicy(
          admin, p + "_owner_team", department, "!(isOwner() && matchTeam())", cleanup);
      User memberUser =
          createUserEntity(
              admin,
              new CreateUser().withName(p + "_cmember").withTeams(List.of(group.getId())),
              cleanup);
      OpenMetadataClient member = clientFor(memberUser);
      User colleague =
          createUserEntity(
              admin,
              new CreateUser().withName(p + "_ccolleague").withTeams(List.of(group.getId())),
              cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table selfOwned =
          createTable(
              admin, schema, p + "_self_tbl", List.of(memberUser.getEntityReference()), List.of());
      Table groupOwned =
          createTable(
              admin, schema, p + "_cgroup_tbl", List.of(group.getEntityReference()), List.of());
      Table siblingOwned =
          createTable(
              admin, schema, p + "_csibling_tbl", List.of(sibling.getEntityReference()), List.of());
      Table colleagueOwned =
          createTable(
              admin,
              schema,
              p + "_ccolleague_tbl",
              List.of(colleague.getEntityReference()),
              List.of());
      Table openTable = createTable(admin, schema, p + "_copen_tbl", List.of(), List.of());
      enableAccessControl(admin, cleanup);

      Set<String> all =
          Set.of(
              fqn(selfOwned),
              fqn(groupOwned),
              fqn(siblingOwned),
              fqn(colleagueOwned),
              fqn(openTable));
      awaitTables("all compound tables are indexed", admin, all, all);
      awaitTables(
          "isOwner() && matchTeam() returns only caller-owned and direct-group-owned tables",
          member,
          all,
          Set.of(fqn(selfOwned), fqn(groupOwned)));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void isAdminUserAndIsBotUserDeniesHideAdminsAndBotsFromUserSearch(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      User human = createUserEntity(admin, new CreateUser().withName(p + "_human"), cleanup);
      User adminUser =
          createUserEntity(
              admin, new CreateUser().withName(p + "_admin").withIsAdmin(true), cleanup);
      User bot =
          createUserEntity(
              admin,
              new CreateUser()
                  .withName(p + "_bot")
                  .withIsBot(true)
                  .withAuthenticationMechanism(
                      new AuthenticationMechanism()
                          .withAuthType(AuthenticationMechanism.AuthType.JWT)
                          .withConfig(
                              new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))),
              cleanup);
      OpenMetadataClient noBots =
          deniedUser(admin, p + "_nobots", Entity.USER, "isBotUser()", cleanup);
      OpenMetadataClient noAdminsOrBots =
          deniedUser(
              admin, p + "_noadminbot", Entity.USER, "isAdminUser() || isBotUser()", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> all = Set.of(human.getName(), adminUser.getName(), bot.getName());
      awaitUsers("human, admin, and bot users are indexed", admin, all, all);
      awaitUsers(
          "isBotUser() deny hides bots from user search while keeping humans and admins",
          noBots,
          all,
          Set.of(human.getName(), adminUser.getName()));
      awaitUsers(
          "isAdminUser() || isBotUser() deny hides both admins and bots from user search",
          noAdminsOrBots,
          all,
          Set.of(human.getName()));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void userSelfOwnershipEnforcedInUserSearchForNoOwnerAndIsOwner(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      User other = createUserEntity(admin, new CreateUser().withName(p + "_other"), cleanup);
      User noOwnerOnlyUser =
          createDeniedUserEntity(admin, p + "_noowner", Entity.USER, "!noOwner()", cleanup);
      User selfOnlyUser =
          createDeniedUserEntity(admin, p + "_selfonly", Entity.USER, "!isOwner()", cleanup);
      User denySelfUser =
          createDeniedUserEntity(admin, p + "_noself", Entity.USER, "isOwner()", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> all =
          Set.of(
              other.getName(),
              noOwnerOnlyUser.getName(),
              selfOnlyUser.getName(),
              denySelfUser.getName());
      awaitUsers("all self-ownership test users are indexed", admin, all, all);
      awaitUsers(
          "every User is self-owned so noOwner()-only caller sees no User documents",
          clientFor(noOwnerOnlyUser),
          all,
          Set.of());
      awaitUsers(
          "isOwner()-only caller sees only their own User document",
          clientFor(selfOnlyUser),
          all,
          Set.of(selfOnlyUser.getName()));
      awaitUsers(
          "DENY isOwner() hides caller's own User document while keeping other users",
          clientFor(denySelfUser),
          all,
          Set.of(other.getName(), noOwnerOnlyUser.getName(), selfOnlyUser.getName()));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void spelBareIdentifiersInlineListsAndTernaryFilterSearch(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain finance = createDomain(admin, p + "_sfin", null, cleanup);
      Domain other = createDomain(admin, p + "_soth", null, cleanup);
      String condition =
          "!matchAnyDomain({'"
              + finance.getFullyQualifiedName()
              + "'}) && (!isOwner ? true : false)";
      User callerUser =
          createDeniedUserEntity(admin, p + "_spel", Entity.TABLE, condition, cleanup);
      OpenMetadataClient caller = clientFor(callerUser);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table inFinance =
          createTable(
              admin, schema, p + "_spel_fin", List.of(), List.of(finance.getFullyQualifiedName()));
      Table ownedInOther =
          createTable(
              admin,
              schema,
              p + "_spel_own",
              List.of(callerUser.getEntityReference()),
              List.of(other.getFullyQualifiedName()));
      Table unownedInOther =
          createTable(
              admin, schema, p + "_spel_oth", List.of(), List.of(other.getFullyQualifiedName()));
      enableAccessControl(admin, cleanup);

      Set<String> all = Set.of(fqn(inFinance), fqn(ownedInOther), fqn(unownedInOther));
      awaitTables("all SpEL test tables are indexed", admin, all, all);
      awaitTables(
          "inline-list matchAnyDomain, bare !isOwner, and ternary filter search accurately",
          caller,
          all,
          Set.of(fqn(inFinance), fqn(ownedInOther)));
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void impersonatedSearchEnforcesImpersonationPolicyAndSeparatesCache(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "impersonation");
      User targetUser =
          createDeniedUserEntity(
              admin,
              p + "_imp",
              Entity.TABLE,
              "isImpersonated() && matchAnyTag('" + secret + "')",
              cleanup);
      OpenMetadataClient direct = clientFor(targetUser);
      OpenMetadataClient impersonated = createImpersonatedClient(admin, p, targetUser, cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table tagged =
          admin
              .tables()
              .create(
                  new CreateTable()
                      .withName(p + "_imp_secret")
                      .withDatabaseSchema(schema.getFullyQualifiedName())
                      .withColumns(
                          List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                      .withTags(List.of(tag(secret))));
      Table plain = createTable(admin, schema, p + "_imp_plain", List.of(), List.of());
      enableAccessControl(admin, cleanup);

      Set<String> both = Set.of(fqn(tagged), fqn(plain));
      awaitTables("both impersonation test tables are indexed", admin, both, both);
      awaitTables(
          "direct caller sees both tagged and plain tables and warms cache", direct, both, both);
      awaitTables(
          "impersonated caller hides tagged table despite warm direct cache",
          impersonated,
          both,
          Set.of(fqn(plain)));
      awaitTables(
          "direct caller still sees both tables after impersonated search", direct, both, both);
    } finally {
      drain(cleanup);
    }
  }

  @Test
  void hasDomainIncludesSubDomainsWhileMatchAnyDomainAndNoDomainEnforceExactBoundaries(
      TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain parent = createDomain(admin, p + "_parent", null, cleanup);
      Domain child = createDomain(admin, p + "_child", parent, cleanup);
      Domain other = createDomain(admin, p + "_other", null, cleanup);
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Table inParent =
          createTable(
              admin, schema, p + "_in_parent", List.of(), List.of(parent.getFullyQualifiedName()));
      Table inChild =
          createTable(
              admin, schema, p + "_in_child", List.of(), List.of(child.getFullyQualifiedName()));
      Table inOther =
          createTable(
              admin, schema, p + "_in_other", List.of(), List.of(other.getFullyQualifiedName()));
      Table noDomain = createTable(admin, schema, p + "_no_domain", List.of(), List.of());
      OpenMetadataClient domainOnly = domainOnlyUser(admin, p + "_sub", parent, cleanup);
      OpenMetadataClient exactOnly =
          deniedUser(
              admin,
              p + "_exact",
              Entity.TABLE,
              "!matchAnyDomain('" + parent.getFullyQualifiedName() + "')",
              cleanup);
      OpenMetadataClient noDomainDenied =
          deniedUser(admin, p + "_nodom", Entity.TABLE, "noDomain()", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> all = Set.of(fqn(inParent), fqn(inChild), fqn(inOther), fqn(noDomain));
      awaitTables("all domain tables are indexed", admin, all, all);
      awaitTables(
          "hasDomain includes the parent domain, sub-domain, and domainless tables",
          domainOnly,
          all,
          Set.of(fqn(inParent), fqn(inChild), fqn(noDomain)));
      awaitTables(
          "matchAnyDomain matches only the exact parent domain",
          exactOnly,
          all,
          Set.of(fqn(inParent)));
      awaitTables(
          "noDomain deny hides only tables without a domain",
          noDomainDenied,
          all,
          Set.of(fqn(inParent), fqn(inChild), fqn(inOther)));
    } finally {
      drain(cleanup);
    }
  }

  private static void awaitRuns(
      String description,
      OpenMetadataClient client,
      Set<String> pipelineIds,
      Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, runPipelineIds(client, pipelineIds)));
  }

  private static Set<String> runPipelineIds(OpenMetadataClient client, Set<String> pipelineIds)
      throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of("query", Map.of("terms", Map.of("pipelineId", List.copyOf(pipelineIds)))));
    String response =
        client.search().query("*").index(RUN_INDEX).queryFilter(filter).size(100).execute();
    Set<String> ids = new HashSet<>();
    MAPPER
        .readTree(response)
        .path("hits")
        .path("hits")
        .forEach(hit -> ids.add(hit.path("_source").path("pipelineId").asText()));
    return ids;
  }

  private static void awaitCostRecords(
      String description, OpenMetadataClient client, Set<String> queryIds, Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, costRecordQueryIds(client, queryIds)));
  }

  private static Set<String> costRecordQueryIds(OpenMetadataClient client, Set<String> queryIds)
      throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of("query", Map.of("terms", Map.of("query.id", List.copyOf(queryIds)))));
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
    recordAsBuiltFromAnOlderMapping(Entity.QUERY_COST_RECORD);
  }

  private static void recordAsBuiltFromAnOlderMapping(final String entityType) {
    Entity.getCollectionDAO()
        .indexMappingVersionDAO()
        .upsertIndexMappingVersion(
            entityType,
            "mapping-before-access-fields",
            "{}",
            "2.0.9",
            System.currentTimeMillis(),
            "SearchAccessRulesIT");
  }

  /** Leaves the cost index as the database has it, for the tests that run after. */
  private static void rebuildFromTheDatabase(SearchRepository search) {
    recordAsBuiltFromAnOlderMapping(Entity.QUERY_COST_RECORD);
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

  private static Table createTableInDomain(
      OpenMetadataClient admin, DatabaseSchema schema, String name, Domain domain) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("amount").withDataType(ColumnDataType.INT)))
                .withDomains(domain == null ? null : List.of(domain.getFullyQualifiedName())));
  }

  private static void awaitColumns(
      String description,
      OpenMetadataClient client,
      DatabaseSchema schema,
      Set<String> columnFqns,
      Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, columnFqns(client, schema, columnFqns)));
  }

  private static Set<String> columnFqns(
      OpenMetadataClient client, DatabaseSchema schema, Set<String> columnFqns) throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of(
                "query", Map.of("terms", Map.of("fullyQualifiedName", List.copyOf(columnFqns)))));
    String response =
        client.search().query("*").index(COLUMN_INDEX).queryFilter(filter).size(100).execute();
    Set<String> fqns = new HashSet<>();
    MAPPER
        .readTree(response)
        .path("hits")
        .path("hits")
        .forEach(hit -> fqns.add(hit.path("_source").path("fullyQualifiedName").asText()));
    return fqns;
  }

  private static JsonNode userHit(OpenMetadataClient client, String name) throws Exception {
    return userHit(client, name, name);
  }

  private static JsonNode userHit(OpenMetadataClient client, String query, String name)
      throws Exception {
    return sourceNamed(client.search().query(query).index(USER_INDEX).size(10).execute(), name);
  }

  private static JsonNode fieldQueryHit(OpenMetadataClient client, String name) throws Exception {
    return sourceNamed(fieldQuery(client, "name.keyword", name), name);
  }

  private static String fieldQuery(OpenMetadataClient client, String field, String value) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/search/fieldQuery",
            null,
            RequestOptions.builder()
                .queryParam("index", USER_INDEX)
                .queryParam("fieldName", field)
                .queryParam("fieldValue", value)
                .build());
  }

  private static String aggregateOnEmail(OpenMetadataClient client) {
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/search/aggregate",
            null,
            RequestOptions.builder()
                .queryParam("index", USER_INDEX)
                .queryParam("field", "email.keyword")
                .queryParam("value", ".*")
                .build());
  }

  private static String aggregate(OpenMetadataClient client, String request) {
    return client
        .getHttpClient()
        .executeForString(HttpMethod.POST, "/v1/search/aggregate", request);
  }

  /** Buckets the one user named {@code name} by name, its email asked for in the top hits. */
  private static String aggregateRequest(String name) throws Exception {
    return MAPPER.writeValueAsString(
        Map.of(
            "index",
            USER_INDEX,
            "fieldName",
            "name.keyword",
            "fieldValue",
            ".*",
            "query",
            nameFilter(name),
            "sourceFields",
            List.of("email")));
  }

  private static String nameFilter(String name) throws Exception {
    return MAPPER.writeValueAsString(Map.of("query", Map.of("term", Map.of("name.keyword", name))));
  }

  private static JsonNode sourceNamed(String response, String name) throws Exception {
    for (JsonNode hit : MAPPER.readTree(response).path("hits").path("hits")) {
      if (name.equals(hit.path("_source").path("name").asText())) {
        return hit.path("_source");
      }
    }
    throw new AssertionError("no hit for " + name + " in " + response);
  }

  private static Set<String> hitNames(String response) throws Exception {
    Set<String> names = new HashSet<>();
    MAPPER
        .readTree(response)
        .path("hits")
        .path("hits")
        .forEach(hit -> names.add(hit.path("_source").path("name").asText()));
    return names;
  }

  private static void hardDelete(OpenMetadataClient admin, User user) {
    admin.users().delete(user.getId().toString(), Map.of("hardDelete", "true"));
  }

  private static Pipeline createPipeline(
      OpenMetadataClient admin,
      PipelineService service,
      String name,
      Domain domain,
      List<Task> tasks) {
    CreatePipeline create =
        new CreatePipeline()
            .withName(name)
            .withService(service.getFullyQualifiedName())
            .withTasks(tasks);
    if (domain != null) {
      create.withDomains(List.of(domain.getFullyQualifiedName()));
    }
    return admin.pipelines().create(create);
  }

  private static void reportRun(OpenMetadataClient admin, Pipeline pipeline) {
    admin
        .pipelines()
        .addPipelineStatus(
            pipeline.getFullyQualifiedName(),
            new PipelineStatus()
                .withExecutionStatus(StatusType.Successful)
                .withTimestamp(System.currentTimeMillis()));
  }

  private static String secretTag(TestNamespace ns, String suffix) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName("sar_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8))
                    .withDescription("Classification for search access tests"));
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

  private static TagLabel termLabel(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  /** Without columns, so a glossary term's count is not also made of the column entries. */
  private static void createTaggedTable(
      OpenMetadataClient admin, DatabaseSchema schema, String name, List<TagLabel> tags) {
    admin
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of())
                .withTags(tags));
  }

  private static void awaitAssetCount(
      String description, OpenMetadataClient client, String path, String fqn, int expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, assetCount(client, path, fqn), path));
  }

  private static int assetCount(OpenMetadataClient client, String path, String fqn)
      throws Exception {
    return MAPPER
        .readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null))
        .path(fqn)
        .asInt(-1);
  }

  private static String id(Pipeline pipeline) {
    return pipeline.getId().toString();
  }

  private static String id(Query query) {
    return query.getId().toString();
  }

  private static Domain createDomain(
      OpenMetadataClient admin, String name, Deque<Runnable> cleanup) {
    return createDomain(admin, name, null, cleanup);
  }

  private static Domain createDomain(
      OpenMetadataClient admin, String name, Domain parent, Deque<Runnable> cleanup) {
    CreateDomain create =
        new CreateDomain()
            .withName(name)
            .withDomainType(CreateDomain.DomainType.AGGREGATE)
            .withDescription("Search access test domain");
    if (parent != null) {
      create.withParent(parent.getFullyQualifiedName());
    }
    Domain domain = admin.domains().create(create);
    cleanup.push(() -> admin.domains().delete(domain.getId().toString()));
    return domain;
  }

  private static Team createTeam(
      OpenMetadataClient admin,
      String name,
      CreateTeam.TeamType type,
      UUID parent,
      Deque<Runnable> cleanup) {
    CreateTeam create =
        new CreateTeam()
            .withName(name)
            .withTeamType(type)
            .withParents(parent == null ? null : List.of(parent));
    Team team = admin.teams().create(create);
    cleanup.push(() -> admin.teams().delete(team.getId().toString(), Map.of("hardDelete", "true")));
    return team;
  }

  private static void attachTeamTableDenyPolicy(
      OpenMetadataClient admin,
      String policyName,
      Team team,
      String condition,
      Deque<Runnable> cleanup)
      throws Exception {
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(policyName)
                    .withDescription("Denies tables matching " + condition)
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("deny_team_tables")
                                .withResources(List.of(Entity.TABLE))
                                .withOperations(List.of(MetadataOperation.ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition(condition))));
    cleanup.push(() -> admin.policies().delete(policy.getId().toString()));
    admin
        .teams()
        .patch(
            team.getId(),
            JsonUtils.readTree(
                "[{\"op\":\"add\",\"path\":\"/policies\",\"value\":[{\"id\":\"%s\",\"type\":\"policy\"}]}]"
                    .formatted(policy.getId())));
  }

  private static User createUserEntity(
      OpenMetadataClient admin, CreateUser create, Deque<Runnable> cleanup) {
    String email = create.getName() + "@test.openmetadata.org";
    User created = admin.users().create(create.withEmail(email));
    cleanup.push(() -> hardDelete(admin, created));
    return created;
  }

  private static OpenMetadataClient clientFor(User user) {
    return SdkClients.createClient(user.getEmail(), user.getEmail(), new String[] {});
  }

  private static User createDeniedUserEntity(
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
    return createUserEntity(
        admin,
        new CreateUser().withName(prefix + "_u_" + resource).withRoles(List.of(role.getId())),
        cleanup);
  }

  private static OpenMetadataClient createImpersonatedClient(
      OpenMetadataClient admin, String prefix, User targetUser, Deque<Runnable> cleanup) {
    User botUser =
        createUserEntity(
            admin,
            new CreateUser()
                .withName(prefix + "_impbot_user")
                .withIsBot(true)
                .withAuthenticationMechanism(
                    new AuthenticationMechanism()
                        .withAuthType(AuthenticationMechanism.AuthType.JWT)
                        .withConfig(
                            new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited))),
            cleanup);
    var bot =
        admin
            .bots()
            .create(
                new CreateBot()
                    .withName(prefix + "_impbot")
                    .withBotUser(botUser.getName())
                    .withAllowImpersonation(true));
    cleanup.push(() -> admin.bots().delete(bot.getId().toString(), Map.of("hardDelete", "true")));
    String token = admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven).getJWTToken();
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(token)
            .header("X-Impersonate-User", targetUser.getName())
            .build());
  }

  private static void awaitUsers(
      String description, OpenMetadataClient client, Set<String> userNames, Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, userNames(client, userNames)));
  }

  private static Set<String> userNames(OpenMetadataClient client, Set<String> userNames)
      throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of("query", Map.of("terms", Map.of("name.keyword", List.copyOf(userNames)))));
    String response =
        client.search().query("*").index(USER_INDEX).queryFilter(filter).size(100).execute();
    return hitNames(response);
  }

  private static Table createTable(
      OpenMetadataClient admin,
      DatabaseSchema schema,
      String name,
      List<EntityReference> owners,
      List<String> domains) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withOwners(owners)
                .withDomains(domains)
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  private static void awaitTables(
      String description, OpenMetadataClient client, Set<String> tableFqns, Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, tableFqns(client, tableFqns)));
  }

  private static Set<String> tableFqns(OpenMetadataClient client, Set<String> tableFqns)
      throws Exception {
    String filter =
        MAPPER.writeValueAsString(
            Map.of("query", Map.of("terms", Map.of("fullyQualifiedName", List.copyOf(tableFqns)))));
    String response =
        client.search().query("*").index(TABLE_INDEX).queryFilter(filter).size(100).execute();
    Set<String> fqns = new HashSet<>();
    MAPPER
        .readTree(response)
        .path("hits")
        .path("hits")
        .forEach(hit -> fqns.add(hit.path("_source").path("fullyQualifiedName").asText()));
    return fqns;
  }

  private static String fqn(Table table) {
    return table.getFullyQualifiedName();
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

  static OpenMetadataClient deniedUser(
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
    cleanup.push(() -> hardDelete(admin, user));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private static void enableAccessControl(OpenMetadataClient admin, Deque<Runnable> cleanup) {
    cleanup.push(
        RbacPreferencesFixture.enforceUntilRestored(admin, RbacPreferencesFixture.Surface.SEARCH));
  }

  static void assumeTheServerTrustsHarnessSignedTokens() {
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

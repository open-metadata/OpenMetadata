package org.openmetadata.it.tests.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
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
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.StatusType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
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
 * With access control on, search returns a document only where its caller may read what it
 * describes: a pipeline run where the pipeline is readable, a column where its table is, and a
 * user's email only to admins and bots.
 *
 * <p>The callers are users the harness signs tokens for, which a deployed cluster does not trust,
 * so these tests run embedded only.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
public class SearchAccessRulesIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String RUN_INDEX = "pipelineStatus";
  private static final String COST_INDEX = "queryCostRecord";
  private static final String COLUMN_INDEX = "tableColumn";
  private static final String USER_INDEX = "user_search_index";
  private static final String PIPELINE_ID = "pipelineId";
  private static final String QUERY_ID = "query.id";
  private static final String FQN = "fullyQualifiedName";
  private static final String POLICY_TAGS = "policyTags";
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

  /** Renaming a tag renames the rules naming it, and the tag on every run that copies it. */
  @Test
  void aTagDenyStillHidesRunsAfterTheTagIsRenamed(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "run_renamed");
      PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
      Pipeline tagged =
          admin
              .pipelines()
              .create(
                  new CreatePipeline()
                      .withName(p + "_tag_renamed")
                      .withService(service.getFullyQualifiedName())
                      .withTags(List.of(tag(secret))));
      reportRun(admin, tagged);
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.PIPELINE, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(tagged));
      awaitRuns("the run is indexed", admin, ids, ids);
      awaitRuns("the denied tag hides the run", restricted, ids, Set.of());

      String renamed = renameTag(admin, secret, "renamed");
      awaitMatches(
          "the run carries the renamed tag",
          admin,
          RUN_INDEX,
          PIPELINE_ID,
          holding(PIPELINE_ID, ids, "tags.tagFQN", renamed),
          ids);
      awaitRuns("the renamed rule still hides the run", restricted, ids, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** Renaming a domain renames the rules naming it, and the domain on every run. */
  @Test
  void aDomainDenyStillHidesRunsAfterTheDomainIsRenamed(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_run_before", cleanup);
      PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
      Pipeline pipeline = createPipeline(admin, service, p + "_domain_renamed", domain, List.of());
      reportRun(admin, pipeline);
      OpenMetadataClient restricted =
          deniedUser(
              admin,
              p,
              Entity.PIPELINE,
              "matchAnyDomain('" + domain.getFullyQualifiedName() + "')",
              cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(pipeline));
      awaitRuns("the run is indexed", admin, ids, ids);
      awaitRuns("the denied domain hides the run", restricted, ids, Set.of());

      String renamed = renameDomain(admin, domain, p + "_run_after");
      awaitMatches(
          "the run carries the renamed domain",
          admin,
          RUN_INDEX,
          PIPELINE_ID,
          holding(PIPELINE_ID, ids, "domains.fullyQualifiedName", renamed),
          ids);
      awaitRuns("the renamed rule still hides the run", restricted, ids, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** Renaming a certification renames the rules naming it, and the certification on every run. */
  @Test
  void aCertificationDenyStillHidesRunsAfterTheCertificationIsRenamed(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String certification = certificationTag(admin, p + "_certified", cleanup);
      PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
      Pipeline pipeline = createPipeline(admin, service, p + "_certified", null, List.of());
      certify(admin, pipeline, certification);
      reportRun(admin, pipeline);
      OpenMetadataClient restricted =
          deniedUser(
              admin, p, Entity.PIPELINE, "matchAnyCertification('" + certification + "')", cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(pipeline));
      awaitRuns("the run is indexed", admin, ids, ids);
      awaitRuns("the denied certification hides the run", restricted, ids, Set.of());

      String renamed = renameTag(admin, certification, p + "_recertified");
      awaitMatches(
          "the run carries the renamed certification",
          admin,
          RUN_INDEX,
          PIPELINE_ID,
          holding(PIPELINE_ID, ids, "certification.tagLabel.tagFQN", renamed),
          ids);
      awaitRuns("the renamed rule still hides the run", restricted, ids, Set.of());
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

      String renamed = renameTag(admin, secret, "renamed");
      awaitMatches(
          "the cost record carries the renamed tag",
          admin,
          COST_INDEX,
          QUERY_ID,
          holding(QUERY_ID, ids, "tags.tagFQN", renamed),
          ids);
      awaitCostRecords("the renamed rule still hides the cost record", restricted, ids, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** Renaming a domain renames the rules naming it, and the domain on every cost record. */
  @Test
  void aDomainDenyStillHidesCostRecordsAfterTheDomainIsRenamed(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      Domain domain = createDomain(admin, p + "_before", cleanup);
      Query query = createQuery(admin, ns, p + "_domain_renamed", domain);
      reportCost(admin, query);
      OpenMetadataClient restricted =
          deniedUser(
              admin,
              p,
              Entity.QUERY,
              "matchAnyDomain('" + domain.getFullyQualifiedName() + "')",
              cleanup);
      enableAccessControl(admin, cleanup);

      Set<String> ids = Set.of(id(query));
      awaitCostRecords("the cost record is indexed", admin, ids, ids);
      awaitCostRecords("the denied domain hides the cost record", restricted, ids, Set.of());

      String renamed = renameDomain(admin, domain, p + "_after");
      awaitMatches(
          "the cost record carries the renamed domain",
          admin,
          COST_INDEX,
          QUERY_ID,
          holding(QUERY_ID, ids, "domains.fullyQualifiedName", renamed),
          ids);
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
      String deniedPlain = plainColumnNextTo(admin, schema, p + "_denied", tag(secret));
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

  /** Renaming a tag renames the rules naming it, and the tag in each column entry's policyTags. */
  @Test
  void aColumnStaysHiddenAfterTheTagOnAnotherColumnIsRenamed(TestNamespace ns) throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "column_renamed");
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Set<String> plain = Set.of(plainColumnNextTo(admin, schema, p + "_tag_renamed", tag(secret)));
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.TABLE, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);

      awaitColumns("the untagged column is indexed", admin, schema, plain, plain);
      awaitColumns("the denied tag hides the untagged column", restricted, schema, plain, Set.of());

      String renamed = renameTag(admin, secret, "renamed");
      awaitMatches(
          "the untagged column's entry carries the renamed tag",
          admin,
          COLUMN_INDEX,
          FQN,
          holding(FQN, plain, POLICY_TAGS, renamed),
          plain);
      awaitColumns(
          "the renamed rule still hides the untagged column", restricted, schema, plain, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** Renaming a glossary term renames the rules naming it, and the term in each policyTags. */
  @Test
  void aColumnStaysHiddenAfterTheGlossaryTermOnAnotherColumnIsRenamed(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      GlossaryTerm term =
          GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Set<String> plain =
          Set.of(plainColumnNextTo(admin, schema, p + "_term_renamed", termLabel(term)));
      OpenMetadataClient restricted =
          deniedUser(
              admin,
              p,
              Entity.TABLE,
              "matchAnyTag('" + term.getFullyQualifiedName() + "')",
              cleanup);
      enableAccessControl(admin, cleanup);

      awaitColumns("the untagged column is indexed", admin, schema, plain, plain);
      awaitColumns(
          "the denied term hides the untagged column", restricted, schema, plain, Set.of());

      String renamed = renameGlossaryTerm(admin, term, p + "_renamed");
      awaitMatches(
          "the untagged column's entry carries the renamed term",
          admin,
          COLUMN_INDEX,
          FQN,
          holding(FQN, plain, POLICY_TAGS, renamed),
          plain);
      awaitColumns(
          "the renamed rule still hides the untagged column", restricted, schema, plain, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /** A deleted tag leaves policyTags, as it leaves tags: a tag created under its name is new. */
  @Test
  void aDeletedTagLeavesThePolicyTagsOfColumnEntries(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "column_deleted");
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Set<String> plain =
        Set.of(plainColumnNextTo(admin, schema, ns.shortPrefix() + "_tag_deleted", tag(secret)));
    awaitMatches(
        "the untagged column's entry carries the tag",
        admin,
        COLUMN_INDEX,
        FQN,
        holding(FQN, plain, POLICY_TAGS, secret),
        plain);

    admin
        .tags()
        .delete(admin.tags().getByName(secret).getId().toString(), Map.of("hardDelete", "true"));
    awaitMatches(
        "the deleted tag leaves the untagged column's entry",
        admin,
        COLUMN_INDEX,
        FQN,
        notHolding(FQN, plain, POLICY_TAGS, secret),
        plain);
  }

  /** A tag a glossary term gains reaches the policyTags of the tables using the term. */
  @Test
  void aTagAGlossaryTermGainsHidesTheColumnsOfTablesUsingTheTerm(TestNamespace ns)
      throws Exception {
    assumeTheServerTrustsHarnessSignedTokens();
    OpenMetadataClient admin = SdkClients.adminClient();
    Deque<Runnable> cleanup = new ArrayDeque<>();
    try {
      String p = ns.shortPrefix();
      String secret = secretTag(ns, "term_gains");
      GlossaryTerm term =
          GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));
      DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
      Set<String> plain =
          Set.of(plainColumnNextTo(admin, schema, p + "_term_gains", termLabel(term)));
      OpenMetadataClient restricted =
          deniedUser(admin, p, Entity.TABLE, "matchAnyTag('" + secret + "')", cleanup);
      enableAccessControl(admin, cleanup);
      awaitColumns(
          "the untagged column is visible while the term has no denied tag",
          restricted,
          schema,
          plain,
          plain);

      patchTermTags(admin, term, List.of(tag(secret)));
      awaitColumns(
          "the term's new tag hides the untagged column", restricted, schema, plain, Set.of());
    } finally {
      drain(cleanup);
    }
  }

  /**
   * A glossary term's tag change reaches the labels of the documents carrying the term, and only
   * theirs: a column holding the term in policyTags alone keeps its own labels.
   */
  @Test
  void aGlossaryTermsTagChangeReachesOnlyTheLabelsOfColumnsCarryingIt(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String gained = secretTag(ns, "term_labels");
    GlossaryTerm term =
        GlossaryTermTestFactory.createSimple(ns, GlossaryTestFactory.createSimple(ns));
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    String plain =
        plainColumnNextTo(admin, schema, ns.shortPrefix() + "_term_labels", termLabel(term));
    String labelled = plain.substring(0, plain.lastIndexOf('.') + 1) + "labelled";
    Set<String> both = Set.of(labelled, plain);
    awaitColumns("both columns are indexed", admin, schema, both, both);

    patchTermTags(admin, term, List.of(tag(gained)));
    awaitMatches(
        "only the labelled column carries the term's new tag",
        admin,
        COLUMN_INDEX,
        FQN,
        holding(FQN, both, "tags.tagFQN", gained),
        Set.of(labelled));

    patchTermTags(admin, term, List.of());
    awaitMatches(
        "the labelled column loses the tag the term loses",
        admin,
        COLUMN_INDEX,
        FQN,
        holding(FQN, both, "tags.tagFQN", gained),
        Set.of());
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
      String counted = secretTag(ns, "counted");
      Glossary glossary = GlossaryTestFactory.createSimple(ns);
      GlossaryTerm term = GlossaryTermTestFactory.createSimple(ns, glossary);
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
  void userSearchNeitherReturnsNorMatchesEmailsForNonAdmins(TestNamespace ns) throws Exception {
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
      assertFalse(hitNames(byAddress).contains(name), "matched by email: " + byAddress);
      caller.search().query("@timestamp").index("table_search_index").execute();

      List<Executable> emailLookups =
          List.of(
              () ->
                  caller.search().query("email.keyword:" + name + "*").index(USER_INDEX).execute(),
              () ->
                  caller
                      .search()
                      .query("*")
                      .index(USER_INDEX)
                      .queryFilter("{\"query\":{\"prefix\":{\"email.keyword\":\"" + name + "\"}}}")
                      .execute(),
              () ->
                  caller
                      .search()
                      .query("*")
                      .index(USER_INDEX)
                      .sortBy("email.keyword", "asc")
                      .execute(),
              () -> fieldQuery(caller, "email.keyword", name + "*"),
              () ->
                  caller
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.GET,
                          "/v1/search/aggregate",
                          null,
                          RequestOptions.builder()
                              .queryParam("index", USER_INDEX)
                              .queryParam("field", "email.keyword")
                              .queryParam("value", ".*")
                              .build()));
      for (Executable lookup : emailLookups) {
        OpenMetadataException refused = assertThrows(OpenMetadataException.class, lookup);
        assertEquals(400, refused.getStatusCode(), refused.getMessage());
      }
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
    return matchingIds(
        client, COST_INDEX, QUERY_ID, Map.of("terms", Map.of(QUERY_ID, List.copyOf(queryIds))));
  }

  /**
   * Waits until {@code query} matches, in {@code index}, exactly the documents whose {@code
   * idField} is one of {@code expected}.
   */
  private static void awaitMatches(
      String description,
      OpenMetadataClient client,
      String index,
      String idField,
      Map<String, ?> query,
      Set<String> expected) {
    Awaitility.await(description)
        .atMost(Duration.ofSeconds(60))
        .pollInterval(Duration.ofSeconds(2))
        .untilAsserted(() -> assertEquals(expected, matchingIds(client, index, idField, query)));
  }

  private static Set<String> matchingIds(
      OpenMetadataClient client, String index, String idField, Map<String, ?> query)
      throws Exception {
    String filter = MAPPER.writeValueAsString(Map.of("query", query));
    String response =
        client.search().query("*").index(index).queryFilter(filter).size(100).execute();
    Set<String> ids = new HashSet<>();
    for (JsonNode hit : MAPPER.readTree(response).path("hits").path("hits")) {
      JsonNode value = hit.path("_source");
      for (String step : idField.split("\\.")) {
        value = value.path(step);
      }
      ids.add(value.asText());
    }
    return ids;
  }

  /** The documents among {@code ids} whose {@code field} holds {@code value}. */
  private static Map<String, ?> holding(
      String idField, Set<String> ids, String field, String value) {
    return Map.of(
        "bool",
        Map.of(
            "must",
            List.of(
                Map.of("terms", Map.of(idField, List.copyOf(ids))),
                Map.of("term", Map.of(field, value)))));
  }

  /** The documents among {@code ids} whose {@code field} does not hold {@code value}. */
  private static Map<String, ?> notHolding(
      String idField, Set<String> ids, String field, String value) {
    return Map.of(
        "bool",
        Map.of(
            "must",
            List.of(Map.of("terms", Map.of(idField, List.copyOf(ids)))),
            "must_not",
            List.of(Map.of("term", Map.of(field, value)))));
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
            "SearchAccessRulesIT");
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
                .withDomains(List.of(domain.getFullyQualifiedName())));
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

  /** A tag of the classification assets are certified with, deleted afterwards. */
  private static String certificationTag(
      OpenMetadataClient admin, String name, Deque<Runnable> cleanup) {
    Tag tag =
        admin
            .tags()
            .create(
                new CreateTag()
                    .withName(name)
                    .withDescription("Certification a deny rule hides")
                    .withClassification("Certification"));
    cleanup.push(() -> admin.tags().delete(tag.getId().toString(), Map.of("hardDelete", "true")));
    return tag.getFullyQualifiedName();
  }

  private static void certify(OpenMetadataClient admin, Pipeline pipeline, String certification)
      throws Exception {
    long now = System.currentTimeMillis();
    AssetCertification certified =
        new AssetCertification()
            .withTagLabel(tag(certification))
            .withAppliedDate(now)
            .withExpiryDate(now + Duration.ofDays(30).toMillis());
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/pipelines/" + pipeline.getId(),
            "[{\"op\":\"add\",\"path\":\"/certification\",\"value\":"
                + MAPPER.writeValueAsString(certified)
                + "}]",
            JSON_PATCH);
  }

  private static void patchTermTags(
      OpenMetadataClient admin, GlossaryTerm term, List<TagLabel> tags) throws Exception {
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/glossaryTerms/" + term.getId(),
            "[{\"op\":\"add\",\"path\":\"/tags\",\"value\":"
                + MAPPER.writeValueAsString(tags)
                + "}]",
            JSON_PATCH);
  }

  /** Renames the tag {@code fqn} to {@code name} and returns its new FQN. */
  private static String renameTag(OpenMetadataClient admin, String fqn, String name) {
    rename(admin, "/v1/tags/" + admin.tags().getByName(fqn).getId(), name);
    return fqn.substring(0, fqn.lastIndexOf('.') + 1) + name;
  }

  private static String renameGlossaryTerm(
      OpenMetadataClient admin, GlossaryTerm term, String name) {
    rename(admin, "/v1/glossaryTerms/" + term.getId(), name);
    String fqn = term.getFullyQualifiedName();
    return fqn.substring(0, fqn.lastIndexOf('.') + 1) + name;
  }

  /** Renames a top-level domain, whose FQN is its name. */
  private static String renameDomain(OpenMetadataClient admin, Domain domain, String name) {
    rename(admin, "/v1/domains/" + domain.getId(), name);
    return name;
  }

  private static void rename(OpenMetadataClient admin, String path, String name) {
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            path,
            "[{\"op\":\"replace\",\"path\":\"/name\",\"value\":\"" + name + "\"}]",
            JSON_PATCH);
  }

  /**
   * Creates a table whose column "labelled" carries {@code label}, and returns the FQN of its other
   * column, which carries no label.
   */
  private static String plainColumnNextTo(
      OpenMetadataClient admin, DatabaseSchema schema, String tableName, TagLabel label) {
    Table table =
        admin
            .tables()
            .create(
                new CreateTable()
                    .withName(tableName)
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withColumns(
                        List.of(
                            new Column()
                                .withName("labelled")
                                .withDataType(ColumnDataType.INT)
                                .withTags(List.of(label)),
                            new Column().withName("plain").withDataType(ColumnDataType.INT))));
    return table.getFullyQualifiedName() + ".plain";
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
    Domain domain =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Search access test domain"));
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

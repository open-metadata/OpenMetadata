package org.openmetadata.it.tests.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTermTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.ShortStackFactory;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.ReindexHelpers;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateDashboardDataModel;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DataModelType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.service.Entity;

/**
 * Consolidated regression gate for the four "doc survives a full recreate reindex" guards that
 * previously lived as one-test-per-class UIITs ({@code GlossaryRenameSearchUIIT},
 * {@code ClassificationRenameSearchUIIT}, {@code TestCaseResultReindexUIIT},
 * {@code TestCaseTierRebuildUIIT}). Each of those triggered its own full {@code recreateAllAndWait},
 * so on a shared/static cluster (where one recreate is ~10-12 min) they cost ~4x that serially.
 *
 * <p>The reindex is a global, singleton, expensive operation — there's no reason to run it per test.
 * This class seeds and mutates every fixture up front, runs the recreate reindex <b>once</b> in
 * {@code @BeforeAll}, then asserts each independent invariant in its own {@code @Test}: one reindex,
 * full fidelity (real recreate + alias swap + selective-field fetch), per-scenario reporting.
 *
 * <p>These are backend index assertions (via {@link SearchClient}) with no browser interaction, so
 * they belong in the {@code search-it} suite rather than the Playwright {@code ui-it} suite.
 */
// The catalog Tag entity is imported here, so the JUnit tag is written in full.
@org.junit.jupiter.api.Tag(TestLane.SEARCH_CLUSTER)
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(value = SharedResourceLocks.SEARCH_INDEX_APP, mode = ResourceAccessMode.READ_WRITE)
class ReindexDocSurvivalIT {

  private static final String ORIGINAL_DISPLAY_NAME = "CLV";
  // New name starts with the old one — the condition that triggered the double find-replace
  // (#28725).
  private static final String RENAMED_DISPLAY_NAME = "CLV Renamed";
  private static final String TIER_FQN = "Tier.Tier1";
  private static final String EXPECTED_STATUS = "Failed";

  private static final Duration PROPAGATION_TIMEOUT = ReindexHelpers.searchPropagationTimeout();
  private static final Duration REINDEX_TIMEOUT = ReindexHelpers.reindexTimeout();
  private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);

  private static ServerHandle server;
  private static SearchClient search;
  private static TestNamespace ns;

  private static String glossaryTermIndex;
  private static String classificationIndex;
  private static String testCaseIndex;
  private static String dashboardDataModelIndex;
  private static String glossaryTermId;
  private static String classificationId;
  private static String resultTestCaseId;
  private static String tierTestCaseId;
  private static String ddmDataModelId;
  private static String ddmColumnTagFqn;
  private static String ddmOldColumnTagFqn;
  private static String ddmColumnRefPropName;
  private static String ddmRefTeamId;

  @BeforeAll
  static void seedMutateAndReindex() throws Exception {
    server = OssTestServer.defaultHandle();
    SdkClients.useFluentApis(SdkClients.adminClient());
    search = new SearchClient(server);
    ns = new TestNamespace("ReindexDocSurvival");
    ns.setMethodId("shared");

    final IndexAliasInspector inspector = new IndexAliasInspector(server);
    glossaryTermIndex = inspector.indexNameFor(Entity.GLOSSARY_TERM);
    classificationIndex = inspector.indexNameFor(Entity.CLASSIFICATION);
    testCaseIndex = inspector.indexNameFor(Entity.TEST_CASE);
    dashboardDataModelIndex = inspector.indexNameFor(Entity.DASHBOARD_DATA_MODEL);

    seedGlossaryRename();
    seedClassificationRename();
    seedTestCaseResult();
    seedTestCaseTier();
    seedDashboardDataModelColumns();

    ReindexHelpers.recreateAllAndWait(server, REINDEX_TIMEOUT);
  }

  @AfterAll
  static void cleanup() {
    if (ns != null) {
      NamespaceCleanup.deleteRoots(ns.trackedRoots());
    }
    if (ddmColumnRefPropName != null) {
      CustomPropertyTestSupport.removeProperty(
          SdkClients.adminClient(), Entity.DASHBOARD_DATA_MODEL_COLUMN, ddmColumnRefPropName);
    }
  }

  @Test
  void glossaryTermRenameSurvivesReindexWithoutDoubleApply() {
    awaitIndexedField(
        glossaryTermIndex,
        glossaryTermId,
        "displayName",
        src -> src.path("displayName").asText(),
        RENAMED_DISPLAY_NAME,
        "glossaryTerm displayName == '" + RENAMED_DISPLAY_NAME + "' after recreate reindex");
  }

  @Test
  void classificationRenameSurvivesReindexWithoutDoubleApply() {
    awaitIndexedField(
        classificationIndex,
        classificationId,
        "displayName",
        src -> src.path("displayName").asText(),
        RENAMED_DISPLAY_NAME,
        "classification displayName == '" + RENAMED_DISPLAY_NAME + "' after recreate reindex");
  }

  @Test
  void testCaseResultStatusSurvivesRecreateReindex() {
    awaitIndexedField(
        testCaseIndex,
        resultTestCaseId,
        "testCaseResult",
        src -> src.path("testCaseResult").path("testCaseStatus").asText(),
        EXPECTED_STATUS,
        "recreate reindex must keep testCaseResult.testCaseStatus");
  }

  @Test
  void testCaseTierSurvivesRecreateReindex() {
    awaitIndexedField(
        testCaseIndex,
        tierTestCaseId,
        "tier",
        src -> src.path("tier").path("tagFQN").asText(),
        TIER_FQN,
        "recreate reindex must not strip Tier from the TestCase doc");
  }

  /**
   * A tag rename rewrites tag_usage but not the data model's stored column JSON, so only a reindex
   * that re-reads column tags (the "columns" field) indexes the new FQN instead of the old one.
   */
  @Test
  void dashboardDataModelColumnTagRenameSurvivesRecreateReindex() {
    awaitIndexedPredicate(
        dashboardDataModelIndex,
        ddmDataModelId,
        "tags",
        src -> hasTagFqn(src, ddmColumnTagFqn) && !hasTagFqn(src, ddmOldColumnTagFqn),
        "recreate reindex must index the renamed column tag '"
            + ddmColumnTagFqn
            + "' and not the old '"
            + ddmOldColumnTagFqn
            + "' in _source.tags[].tagFQN");
  }

  /** Reference custom property values live only in custom_property_reference, not the JSON. */
  @Test
  void dashboardDataModelColumnReferenceCustomPropertySurvivesRecreateReindex() {
    awaitIndexedPredicate(
        dashboardDataModelIndex,
        ddmDataModelId,
        "columns",
        ReindexDocSurvivalIT::hasColumnTeamReference,
        "recreate reindex must keep the column reference custom property '"
            + ddmColumnRefPropName
            + "' (refId="
            + ddmRefTeamId
            + ") in _source.columns[].customPropertiesTyped[]");
  }

  private static void seedGlossaryRename() {
    final Glossary glossary = ns.trackRoot(Entity.GLOSSARY, GlossaryTestFactory.createSimple(ns));
    final GlossaryTerm term =
        GlossaryTermTestFactory.createWithDisplayName(ns, glossary, "clv", ORIGINAL_DISPLAY_NAME);
    glossaryTermId = term.getId().toString();
    awaitDisplayName(
        glossaryTermIndex, glossaryTermId, ORIGINAL_DISPLAY_NAME, "glossaryTerm seeded");
    term.setDisplayName(RENAMED_DISPLAY_NAME);
    SdkClients.adminClient().glossaryTerms().update(glossaryTermId, term);
    awaitDisplayName(glossaryTermIndex, glossaryTermId, RENAMED_DISPLAY_NAME, "glossaryTerm live");
  }

  private static void seedClassificationRename() {
    final CreateClassification request =
        new CreateClassification()
            .withName(ns.prefix("clv"))
            .withDisplayName(ORIGINAL_DISPLAY_NAME)
            .withDescription("rename guard");
    final Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION, SdkClients.adminClient().classifications().create(request));
    classificationId = classification.getId().toString();
    awaitDisplayName(
        classificationIndex, classificationId, ORIGINAL_DISPLAY_NAME, "classification seeded");
    classification.setDisplayName(RENAMED_DISPLAY_NAME);
    SdkClients.adminClient().classifications().update(classificationId, classification);
    awaitDisplayName(
        classificationIndex, classificationId, RENAMED_DISPLAY_NAME, "classification live");
  }

  private static void seedTestCaseResult() {
    final Table table = ShortStackFactory.table(ns);
    final TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("tcresult"))
            .description("status-after-reindex guard")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    resultTestCaseId = testCase.getId().toString();
    final CreateTestCaseResult result =
        new CreateTestCaseResult()
            .withTimestamp(System.currentTimeMillis())
            .withTestCaseStatus(TestCaseStatus.Failed)
            .withResult("seeded failure for reindex guard");
    SdkClients.adminClient().testCaseResults().create(testCase.getFullyQualifiedName(), result);
  }

  private static void seedTestCaseTier() {
    final Table table = ShortStackFactory.table(ns);
    final TestCase testCase =
        TestCaseBuilder.create(SdkClients.adminClient())
            .name(ns.prefix("tctier"))
            .description("tier-after-rebuild guard")
            .forTable(table)
            .testDefinition("tableRowCountToEqual")
            .parameter("value", "100")
            .create();
    tierTestCaseId = testCase.getId().toString();
    final TagLabel tier =
        new TagLabel()
            .withTagFQN(TIER_FQN)
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL);
    testCase.setTags(List.of(tier));
    SdkClients.adminClient().testCases().update(tierTestCaseId, testCase);
  }

  /**
   * Seeds a data model column with a classification tag and a team reference custom property, then
   * renames the tag. Both are checked live first, so a later failure is the reindex, not the seed.
   */
  private static void seedDashboardDataModelColumns() throws Exception {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Team team =
        ns.trackRoot(
            Entity.TEAM,
            client
                .teams()
                .create(
                    new CreateTeam()
                        .withName(ns.prefix("refTeam"))
                        .withTeamType(CreateTeam.TeamType.GROUP)));
    ddmRefTeamId = team.getId().toString();
    ddmColumnRefPropName = ns.prefix("ddmTeamRefs");
    CustomPropertyTestSupport.registerProperty(
        client,
        Entity.DASHBOARD_DATA_MODEL_COLUMN,
        ddmColumnRefPropName,
        "entityReferenceList",
        List.of(Entity.TEAM));

    final Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION,
            client
                .classifications()
                .create(
                    new CreateClassification()
                        .withName(ns.prefix("DdmReindexCol"))
                        .withDescription("data model column tag reindex guard")));
    final Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("ColumnTag")
                    .withDescription("data model column tag reindex guard")
                    .withClassification(classification.getFullyQualifiedName()));
    ddmOldColumnTagFqn = tag.getFullyQualifiedName();

    final DashboardService service =
        ns.trackRoot(Entity.DASHBOARD_SERVICE, DashboardServiceTestFactory.createLooker(ns));
    final Map<String, Object> teamRef =
        Map.of(
            "id",
            ddmRefTeamId,
            "type",
            Entity.TEAM,
            "name",
            team.getName(),
            "fullyQualifiedName",
            team.getFullyQualifiedName());
    final Column metric =
        new Column()
            .withName("metric1")
            .withDataType(ColumnDataType.BIGINT)
            .withTags(
                List.of(
                    new TagLabel()
                        .withTagFQN(ddmOldColumnTagFqn)
                        .withSource(TagLabel.TagSource.CLASSIFICATION)))
            .withExtension(Map.of(ddmColumnRefPropName, List.of(teamRef)));
    final DashboardDataModel dataModel =
        client
            .dashboardDataModels()
            .create(
                new CreateDashboardDataModel()
                    .withName(ns.prefix("reindexDdm"))
                    .withService(service.getFullyQualifiedName())
                    .withDataModelType(DataModelType.LookMlView)
                    .withColumns(List.of(metric)));
    ddmDataModelId = dataModel.getId().toString();
    awaitIndexedPredicate(
        dashboardDataModelIndex,
        ddmDataModelId,
        "columns",
        ReindexDocSurvivalIT::hasColumnTeamReference,
        "BEFORE reindex: column reference custom property is live-indexed");

    tag.setName("ColumnTagRenamed");
    ddmColumnTagFqn = client.tags().update(tag.getId().toString(), tag).getFullyQualifiedName();
    awaitIndexedPredicate(
        dashboardDataModelIndex,
        ddmDataModelId,
        "tags",
        src -> hasTagFqn(src, ddmColumnTagFqn),
        "BEFORE reindex: renamed column tag is live-indexed");
  }

  private static void awaitDisplayName(
      final String index, final String id, final String expected, final String label) {
    awaitIndexedField(
        index, id, "displayName", src -> src.path("displayName").asText(), expected, label);
  }

  private static void awaitIndexedField(
      final String index,
      final String id,
      final String sourceField,
      final Function<JsonNode, String> extract,
      final String expected,
      final String description) {
    Awaitility.await(description)
        .atMost(PROPAGATION_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .pollDelay(Duration.ZERO)
        .ignoreNoExceptions()
        .untilAsserted(() -> assertIndexedField(index, id, sourceField, extract, expected));
  }

  private static void assertIndexedField(
      final String index,
      final String id,
      final String sourceField,
      final Function<JsonNode, String> extract,
      final String expected) {
    final String query =
        "{\"query\":{\"term\":{\"id.keyword\":\""
            + id
            + "\"}},\"_source\":[\""
            + sourceField
            + "\"]}";
    final JsonNode hits = search.search(index, query).path("hits").path("hits");
    assertThat(hits.size()).as("exactly one indexed doc for %s", id).isEqualTo(1);
    assertThat(extract.apply(hits.get(0).path("_source"))).isEqualTo(expected);
  }

  /**
   * Awaits a boolean predicate over the {@code _source} of the single doc matching {@code id}, with
   * a {@code _source} projection of {@code sourceField}. Used for list/object invariants (e.g.
   * "tags[] contains FQN", "columns[].customPropertiesTyped[] contains ref entry") that the
   * equality-based {@link #awaitIndexedField} can't express.
   */
  private static void awaitIndexedPredicate(
      final String index,
      final String id,
      final String sourceField,
      final Predicate<JsonNode> predicate,
      final String description) {
    Awaitility.await(description)
        .atMost(PROPAGATION_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .pollDelay(Duration.ZERO)
        .ignoreNoExceptions()
        .untilAsserted(
            () -> {
              final String query =
                  "{\"query\":{\"term\":{\"id.keyword\":\""
                      + id
                      + "\"}},\"_source\":[\""
                      + sourceField
                      + "\"]}";
              final JsonNode hits = search.search(index, query).path("hits").path("hits");
              assertThat(hits.size()).as("exactly one indexed doc for %s", id).isEqualTo(1);
              assertThat(predicate.test(hits.get(0).path("_source"))).as(description).isTrue();
            });
  }

  private static boolean hasTagFqn(final JsonNode src, final String tagFqn) {
    for (JsonNode tag : src.path("tags")) {
      if (tagFqn.equals(tag.path("tagFQN").asText())) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasColumnTeamReference(final JsonNode src) {
    for (JsonNode column : src.path("columns")) {
      for (JsonNode cp : column.path("customPropertiesTyped")) {
        if (ddmColumnRefPropName.equals(cp.path("name").asText())
            && ddmRefTeamId.equals(cp.path("refId").asText())
            && Entity.TEAM.equals(cp.path("refType").asText())) {
          return true;
        }
      }
    }
    return false;
  }
}

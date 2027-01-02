package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.analytics.ReportData;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AIFrameworkControl;
import org.openmetadata.schema.entity.ai.AIGovernanceFramework;
import org.openmetadata.schema.entity.ai.AIGovernancePolicy;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.ai.AuditReport;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpExecution;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.Chart;
import org.openmetadata.schema.entity.data.Container;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Directory;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.MetricGroup;
import org.openmetadata.schema.entity.data.MlModel;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.QueryCostRecord;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.data.Spreadsheet;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.data.Worksheet;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.ApiService;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.DriveService;
import org.openmetadata.schema.entity.services.LLMService;
import org.openmetadata.schema.entity.services.McpService;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.entity.services.MetadataService;
import org.openmetadata.schema.entity.services.MlModelService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.services.SearchService;
import org.openmetadata.schema.entity.services.SecurityService;
import org.openmetadata.schema.entity.services.StorageService;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.jdbi3.TestSuiteRepository;
import org.openmetadata.service.search.indexes.APICollectionIndex;
import org.openmetadata.service.search.indexes.APIEndpointIndex;
import org.openmetadata.service.search.indexes.APIServiceIndex;
import org.openmetadata.service.search.indexes.AggregatedCostAnalysisReportDataIndex;
import org.openmetadata.service.search.indexes.AiApplicationIndex;
import org.openmetadata.service.search.indexes.AiFrameworkControlIndex;
import org.openmetadata.service.search.indexes.AiGovernanceFrameworkIndex;
import org.openmetadata.service.search.indexes.AiGovernancePolicyIndex;
import org.openmetadata.service.search.indexes.AiSkillIndex;
import org.openmetadata.service.search.indexes.AuditReportIndex;
import org.openmetadata.service.search.indexes.ChartIndex;
import org.openmetadata.service.search.indexes.ClassificationIndex;
import org.openmetadata.service.search.indexes.ContainerIndex;
import org.openmetadata.service.search.indexes.DashboardDataModelIndex;
import org.openmetadata.service.search.indexes.DashboardIndex;
import org.openmetadata.service.search.indexes.DashboardServiceIndex;
import org.openmetadata.service.search.indexes.DataContractIndex;
import org.openmetadata.service.search.indexes.DataProductIndex;
import org.openmetadata.service.search.indexes.DatabaseIndex;
import org.openmetadata.service.search.indexes.DatabaseSchemaIndex;
import org.openmetadata.service.search.indexes.DatabaseServiceIndex;
import org.openmetadata.service.search.indexes.DirectoryIndex;
import org.openmetadata.service.search.indexes.DocBuildContext;
import org.openmetadata.service.search.indexes.DomainIndex;
import org.openmetadata.service.search.indexes.DriveServiceIndex;
import org.openmetadata.service.search.indexes.EntityReportDataIndex;
import org.openmetadata.service.search.indexes.FileIndex;
import org.openmetadata.service.search.indexes.FolderIndex;
import org.openmetadata.service.search.indexes.GlossaryIndex;
import org.openmetadata.service.search.indexes.GlossaryTermIndex;
import org.openmetadata.service.search.indexes.IngestionPipelineIndex;
import org.openmetadata.service.search.indexes.LlmModelIndex;
import org.openmetadata.service.search.indexes.LlmServiceIndex;
import org.openmetadata.service.search.indexes.McpExecutionIndex;
import org.openmetadata.service.search.indexes.McpServerIndex;
import org.openmetadata.service.search.indexes.McpServiceIndex;
import org.openmetadata.service.search.indexes.MessagingServiceIndex;
import org.openmetadata.service.search.indexes.MetadataServiceIndex;
import org.openmetadata.service.search.indexes.MetricGroupIndex;
import org.openmetadata.service.search.indexes.MetricIndex;
import org.openmetadata.service.search.indexes.MlModelIndex;
import org.openmetadata.service.search.indexes.MlModelServiceIndex;
import org.openmetadata.service.search.indexes.PipelineExecutionIndex;
import org.openmetadata.service.search.indexes.PipelineIndex;
import org.openmetadata.service.search.indexes.PipelineServiceIndex;
import org.openmetadata.service.search.indexes.PromptTemplateIndex;
import org.openmetadata.service.search.indexes.QueryCostRecordIndex;
import org.openmetadata.service.search.indexes.QueryIndex;
import org.openmetadata.service.search.indexes.RawCostAnalysisReportDataIndex;
import org.openmetadata.service.search.indexes.RelationshipTypeIndex;
import org.openmetadata.service.search.indexes.SearchEntityIndex;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.indexes.SearchServiceIndex;
import org.openmetadata.service.search.indexes.SecurityServiceIndex;
import org.openmetadata.service.search.indexes.SpreadsheetIndex;
import org.openmetadata.service.search.indexes.StorageServiceIndex;
import org.openmetadata.service.search.indexes.StoredProcedureIndex;
import org.openmetadata.service.search.indexes.TableIndex;
import org.openmetadata.service.search.indexes.TagIndex;
import org.openmetadata.service.search.indexes.TeamIndex;
import org.openmetadata.service.search.indexes.TestCaseIndex;
import org.openmetadata.service.search.indexes.TestCaseResolutionStatusIndex;
import org.openmetadata.service.search.indexes.TestCaseResultIndex;
import org.openmetadata.service.search.indexes.TestSuiteIndex;
import org.openmetadata.service.search.indexes.TopicIndex;
import org.openmetadata.service.search.indexes.UserIndex;
import org.openmetadata.service.search.indexes.WebAnalyticEntityViewReportDataIndex;
import org.openmetadata.service.search.indexes.WebAnalyticUserActivityReportDataIndex;
import org.openmetadata.service.search.indexes.WorksheetIndex;

class SearchIndexFactoryTest {

  private final SearchIndexFactory factory = new SearchIndexFactory();

  @BeforeAll
  static void setUpSearchRepository() {
    SearchRepository repository = mock(SearchRepository.class);
    when(repository.getSearchClient()).thenReturn(mock(SearchClient.class));
    Entity.setSearchRepository(repository);
  }

  @AfterAll
  static void clearSearchRepository() {
    Entity.setSearchRepository(null);
  }

  @ParameterizedTest
  @MethodSource("supportedIndexMappings")
  void buildIndexReturnsExpectedSearchIndex(
      String entityType, Supplier<Object> entitySupplier, Class<? extends SearchIndex> indexClass) {
    assertInstanceOf(indexClass, factory.buildIndex(entityType, entitySupplier.get()));
  }

  @Test
  void indexesSkillMetadataWithoutPublishingInstructionsOrFiles() {
    final AISkill skill =
        new AISkill()
            .withId(UUID.randomUUID())
            .withName("summarize")
            .withFullyQualifiedName("summarize")
            .withDescription("Summarizes a dataset")
            .withRuntime("Agent")
            .withInstructions("Private instructions")
            .withFiles(
                List.of(new AISkillFile().withPath("script.py").withContent("private file")));
    try (final var catalog = mockStatic(Entity.class)) {
      catalog.when(() -> Entity.getEntityTags(Entity.AI_SKILL, skill)).thenReturn(List.of());
      final var doc =
          factory
              .buildIndex(Entity.AI_SKILL, skill)
              .buildSearchIndexDoc(DocBuildContext.withUpstreamLineage(List.of()));

      assertEquals(Entity.AI_SKILL, doc.get("entityType"));
      assertEquals(skill.getDescription(), doc.get("description"));
      assertEquals(skill.getRuntime(), doc.get("runtime"));
      assertFalse(doc.containsKey("instructions"));
      assertFalse(doc.containsKey("files"));
    }
  }

  @Test
  void buildIndexRejectsUnknownEntityTypes() {
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class, () -> factory.buildIndex("unknownType", new Object()));

    org.junit.jupiter.api.Assertions.assertTrue(exception.getMessage().contains("unknownType"));
  }

  @ParameterizedTest
  @MethodSource("supportedIndexMappings")
  void reindexFieldsProbeSucceedsForEveryEntityType(
      String entityType, Supplier<Object> entitySupplier, Class<? extends SearchIndex> indexClass) {
    // The factory probes each Index with a null entity to read its static field declarations.
    // This asserts every Index constructor is null-safe and that a non-empty field set is returned.
    Set<String> fields = factory.getReindexFieldsFor(entityType);
    assertFalse(
        fields.isEmpty(),
        () -> "Reindex fields for " + entityType + " must not be empty; got " + fields);
  }

  @ParameterizedTest
  @MethodSource("supportedIndexMappings")
  void commonReindexFieldsPresentForEveryEntityType(
      String entityType, Supplier<Object> entitySupplier, Class<? extends SearchIndex> indexClass) {
    Set<String> fields = factory.getReindexFieldsFor(entityType);
    for (String common : SearchIndex.COMMON_REINDEX_FIELDS) {
      assertTrue(
          fields.contains(common),
          () -> entityType + " reindex fields missing common field '" + common + "': " + fields);
    }
  }

  @ParameterizedTest
  @MethodSource("supportedIndexMappings")
  void fieldsLoadedOnWriteAreAlsoReindexFields(
      String entityType, Supplier<Object> entitySupplier, Class<? extends SearchIndex> indexClass) {
    // A field loaded on a live write but skipped by reindex would be right until the next reindex
    // and then drop back to 0.
    Set<String> reindexFields = factory.getReindexFieldsFor(entityType);
    Set<String> loadedOnWrite = factory.getFieldsLoadedOnWriteFor(entityType);
    assertTrue(
        reindexFields.containsAll(loadedOnWrite),
        () -> entityType + " loads " + loadedOnWrite + " on write but reindexes " + reindexFields);
  }

  @Test
  void computedCountsAreLoadedOnWrite() {
    // Each count is computed on read and indexed as 0 when the written entity lacks it.
    assertEquals(Set.of("childrenCount"), factory.getFieldsLoadedOnWriteFor(Entity.METRIC));
    assertEquals(Set.of("metricCount"), factory.getFieldsLoadedOnWriteFor(Entity.METRIC_GROUP));
    assertEquals(Set.of("userCount"), factory.getFieldsLoadedOnWriteFor(Entity.TEAM));
    assertEquals(Set.of(), factory.getFieldsLoadedOnWriteFor(Entity.FOLDER));
    assertEquals(Set.of("childrenCount"), factory.getFieldsLoadedOnWriteFor(Entity.GLOSSARY_TERM));
  }

  // --- per-index reindex-field contract guards ------------------------------------
  // One test per Index class that overrides getRequiredReindexFields(). Each asserts the exact
  // fields that Index declares via fields.add(...). These fan-out fields are fields-gated in their
  // repositories (setFields/clearFields null them unless requested), so selective reindex drops
  // them from the ES doc unless the Index lists them here. A dropped field silently breaks a UI
  // feature after any reindex — these guards catch that at build time.

  @Test
  void tableReindexFieldsIncludeColumnsUsageAndTestSuite() {
    // testSuite is fields-gated in TableRepository (setFields/clearFields). Lineage nodes read
    // (node as Table).testSuite to render the data-observability / DQ summary; without it the
    // getDataQualityLineage view loses its test information after a reindex.
    assertReindexFields(Entity.TABLE, "columns", "usageSummary", "testSuite");
  }

  @Test
  void folderReindexFieldsIncludeParent() {
    assertReindexFields(Entity.FOLDER, "parent");
  }

  @Test
  void apiEndpointReindexFieldsIncludeSchemas() {
    assertReindexFields(Entity.API_ENDPOINT, "requestSchema", "responseSchema");
  }

  @Test
  void searchIndexReindexFieldsIncludeFields() {
    // Field-level tags are hydrated by SearchIndexRepository only when "fields" is requested, so a
    // reindex drops them from the search_index doc without this entry.
    assertReindexFields(Entity.SEARCH_INDEX, "fields");
  }

  @Test
  void containerReindexFieldsIncludeDataModel() {
    assertReindexFields(Entity.CONTAINER, "dataModel");
  }

  @Test
  void dashboardReindexFieldsIncludeChartsAndUsageSummary() {
    assertReindexFields(Entity.DASHBOARD, "charts", "usageSummary");
  }

  @Test
  void usageRankedAssetReindexFieldsIncludeUsageSummary() {
    // usageSummary is fields-gated in these repositories. A live usage report patches it into the
    // doc directly, but a full reindex or a rebuild by reference loads only these fields, so
    // without it the doc lost its usage and the usage-based ranking boosts had nothing.
    assertReindexFields(Entity.MLMODEL, "usageSummary");
    assertReindexFields(Entity.DATABASE_SCHEMA, "usageSummary");
  }

  @Test
  void databaseReindexFieldsIncludeUsageSummary() {
    assertReindexFields(Entity.DATABASE, "usageSummary");
  }

  @Test
  void storedProcedureReindexFieldsIncludeService() {
    // service is stripped from storage JSON (StoredProcedureRepository
    // .getFieldsStrippedFromStorageJson returns ["service"]) and re-derived from the parent schema
    // by setFieldsInBulk only when requested. Without it in the reindex field set the
    // ServiceBackedIndex mixin sees a null service and the stored_procedure_search_index doc loses
    // its service, breaking service-scoped Explore filters and aggregations for stored procedures.
    assertReindexFields(Entity.STORED_PROCEDURE, Entity.FIELD_SERVICE);
  }

  @Test
  void glossaryTermReindexFieldsIncludeRelatedTerms() {
    assertReindexFields(Entity.GLOSSARY_TERM, "relatedTerms", "childrenCount");
  }

  @Test
  void ingestionPipelineReindexFieldsIncludePipelineStatuses() {
    assertReindexFields(Entity.INGESTION_PIPELINE, "pipelineStatuses");
  }

  @Test
  void pageReindexFieldsIncludeHierarchyFields() {
    assertReindexFields(Entity.PAGE, "parent", "children", "editors", "relatedEntities");
  }

  @Test
  void pipelineReindexFieldsIncludeTasksUsageSummaryAndLatestRun() {
    assertReindexFields(Entity.PIPELINE, "tasks", "usageSummary", "pipelineStatus");
  }

  @Test
  void spreadsheetReindexFieldsIncludeWorksheets() {
    assertReindexFields(Entity.SPREADSHEET, "worksheets");
  }

  @Test
  void teamReindexFieldsIncludeParents() {
    assertReindexFields(Entity.TEAM, "parents");
  }

  @Test
  void topicReindexFieldsIncludeMessageSchema() {
    assertReindexFields(Entity.TOPIC, "messageSchema");
  }

  @Test
  void userReindexFieldsIncludeTeamsAndRoles() {
    assertReindexFields(Entity.USER, "teams", "roles", "inheritedRoles");
  }

  @Test
  void userReindexFieldsIncludeActivityTimes() {
    // UserRepository.clearFields nulls both unless requested; the Online Users search filters on
    // them, so after a reindex it listed nobody.
    assertReindexFields(Entity.USER, "lastLoginTime", "lastActivityTime");
  }

  @Test
  void contextFileReindexFieldsIncludeFolder() {
    // The Context Center Documents page filters search on folder.id.
    assertReindexFields(Entity.CONTEXT_FILE, "folder");
  }

  @Test
  void contextMemoryReindexFieldsIncludeLinkedEntities() {
    // The asset → memories listing filters search on primaryEntity.id and relatedEntities.id.
    assertReindexFields(
        Entity.CONTEXT_MEMORY, "primaryEntity", "relatedEntities", "sourceEntity", "sourceFile");
  }

  @Test
  void testCaseReindexFieldsIncludeSuiteDefinitionAndResult() {
    // testCaseResult is stripped from storage JSON and only fetched by setFieldsInBulk when
    // requested. Reindex without it produces docs missing testCaseStatus, blanking statuses in
    // the UI. incidentId is no longer required here: it is derived at index time.
    assertReindexFields(
        Entity.TEST_CASE,
        TestCaseRepository.TEST_SUITE_FIELD,
        Entity.FIELD_TEST_SUITES,
        TestCaseRepository.TEST_DEFINITION_FIELD,
        Entity.TEST_CASE_RESULT);
  }

  @Test
  void testSuiteReindexFieldsIncludeSummaryAndTests() {
    // TestSuiteRepository registers a fetcher for "summary" that populates testCaseResultSummary.
    // The DQ TestSuites list page sorts by lastResultTimestamp (computed in TestSuiteIndex from
    // that summary) and renders a success-% column. Without "summary" the fetcher never runs.
    assertReindexFields(Entity.TEST_SUITE, TestSuiteRepository.SUMMARY_FIELD, "tests");
  }

  private void assertReindexFields(String entityType, String... expectedFields) {
    Set<String> fields = factory.getReindexFieldsFor(entityType);
    for (String expected : expectedFields) {
      assertTrue(
          fields.contains(expected),
          () -> entityType + " reindex fields must include '" + expected + "'; got " + fields);
    }
  }

  @Test
  void queryReindexFieldsIncludeQueryUsedIn() {
    // Regression: queryUsedIn is stripped from storage JSON (QueryRepository
    // getFieldsStrippedFromStorageJson returns ["queryUsedIn", "users"]) and is only
    // populated by setFieldsInBulk when explicitly requested. Without it in the reindex field
    // set, QueryRepository.clearFields nulls queryUsedIn out and QueryIndex writes a doc with
    // no queryUsedIn array. Reload of Table → Queries tab then shows the "Add new query" empty
    // state even though the tab counter still says "1".
    Set<String> queryFields = factory.getReindexFieldsFor(Entity.QUERY);
    assertTrue(
        queryFields.contains("queryUsedIn"),
        () -> "Query reindex fields must include 'queryUsedIn'; got " + queryFields);
  }

  @Test
  void worksheetReindexFieldsIncludeColumns() {
    // Regression: WorksheetRepository.clearFields nulls columns when "columns" is not in the
    // fields set. WorksheetIndex.buildSearchIndexDocInternal then sees null and skips writing
    // columnNames / columnNamesFuzzy / columnDescriptionStatus / child tags. Column-name search
    // in Explore → Worksheets returns "No result found" for any worksheet after a reindex.
    Set<String> worksheetFields = factory.getReindexFieldsFor(Entity.WORKSHEET);
    assertTrue(
        worksheetFields.contains("columns"),
        () -> "Worksheet reindex fields must include 'columns'; got " + worksheetFields);
  }

  @Test
  void fileReindexFieldsIncludeColumns() {
    // Regression: FileRepository.clearFields nulls columns when "columns" is not in the fields
    // set, same pattern as Worksheet. File column-name search breaks after reindex.
    Set<String> fileFields = factory.getReindexFieldsFor(Entity.FILE);
    assertTrue(
        fileFields.contains("columns"),
        () -> "File reindex fields must include 'columns'; got " + fileFields);
  }

  @Test
  void dashboardDataModelReindexFieldsIncludeColumns() {
    // The column reference custom property merge needs both fields.
    assertReindexFields(Entity.DASHBOARD_DATA_MODEL, "columns", "extension");
  }

  @Test
  void domainReindexFieldsIncludeParent() {
    Set<String> domainFields = factory.getReindexFieldsFor(Entity.DOMAIN);
    assertTrue(
        domainFields.contains(Entity.FIELD_PARENT),
        () -> "Domain reindex fields must include 'parent'; got " + domainFields);
  }

  @Test
  void queryReindexFieldsIncludeUsers() {
    // users is stripped from storage JSON like queryUsedIn, and the Table → Queries panel renders
    // a query's users from its search hit.
    assertReindexFields(Entity.QUERY, "users");
  }

  @Test
  void reindexFieldsOmitKnownFanOutFields() {
    // These are the "blow up the heap" relationships we explicitly do NOT want fetched during
    // reindex. They either live in the Index's getExcludedFields() (stripped post-hoc) or
    // aren't read by buildSearchIndexDocInternal. Either way, asking setFields to load them
    // would be wasted work and risks OOM on large parents.
    assertFalse(factory.getReindexFieldsFor(Entity.DATABASE_SCHEMA).contains("tables"));
    assertFalse(factory.getReindexFieldsFor(Entity.DATABASE).contains("databaseSchemas"));
    assertFalse(factory.getReindexFieldsFor(Entity.TEAM).contains("users"));
    assertFalse(factory.getReindexFieldsFor(Entity.CONTAINER).contains("children"));
    assertFalse(factory.getReindexFieldsFor(Entity.API_COLLECTION).contains("apiEndpoints"));
    assertFalse(factory.getReindexFieldsFor(Entity.DASHBOARD).contains("dataModels"));
    assertFalse(factory.getReindexFieldsFor(Entity.GLOSSARY_TERM).contains("children"));
  }

  @Test
  void reindexFieldsUnknownEntityTypeFallsBackToCommon() {
    // Graceful degradation: if a new entity type is added and the factory can't probe it,
    // the reindex path still works with the common set rather than throwing.
    Set<String> fields = factory.getReindexFieldsFor("nonExistentEntityType");
    org.junit.jupiter.api.Assertions.assertEquals(SearchIndex.COMMON_REINDEX_FIELDS, fields);
  }

  private static Stream<Arguments> supportedIndexMappings() {
    return Stream.of(
        Arguments.of(Entity.TABLE, (Supplier<Object>) Table::new, TableIndex.class),
        Arguments.of(Entity.DASHBOARD, (Supplier<Object>) Dashboard::new, DashboardIndex.class),
        Arguments.of(Entity.TOPIC, (Supplier<Object>) Topic::new, TopicIndex.class),
        Arguments.of(Entity.PIPELINE, (Supplier<Object>) Pipeline::new, PipelineIndex.class),
        Arguments.of(
            Entity.INGESTION_PIPELINE,
            (Supplier<Object>) IngestionPipeline::new,
            IngestionPipelineIndex.class),
        Arguments.of(Entity.USER, (Supplier<Object>) User::new, UserIndex.class),
        Arguments.of(Entity.TEAM, (Supplier<Object>) Team::new, TeamIndex.class),
        Arguments.of(Entity.METRIC, (Supplier<Object>) Metric::new, MetricIndex.class),
        Arguments.of(
            Entity.METRIC_GROUP, (Supplier<Object>) MetricGroup::new, MetricGroupIndex.class),
        Arguments.of(Entity.FOLDER, (Supplier<Object>) Folder::new, FolderIndex.class),
        Arguments.of(Entity.GLOSSARY, (Supplier<Object>) Glossary::new, GlossaryIndex.class),
        Arguments.of(
            Entity.GLOSSARY_TERM, (Supplier<Object>) GlossaryTerm::new, GlossaryTermIndex.class),
        Arguments.of(
            Entity.RELATIONSHIP_TYPE,
            (Supplier<Object>) RelationshipType::new,
            RelationshipTypeIndex.class),
        Arguments.of(Entity.MLMODEL, (Supplier<Object>) MlModel::new, MlModelIndex.class),
        Arguments.of(Entity.LLM_MODEL, (Supplier<Object>) LLMModel::new, LlmModelIndex.class),
        Arguments.of(
            Entity.AI_APPLICATION, (Supplier<Object>) AIApplication::new, AiApplicationIndex.class),
        Arguments.of(Entity.AI_SKILL, (Supplier<Object>) AISkill::new, AiSkillIndex.class),
        Arguments.of(
            Entity.PROMPT_TEMPLATE,
            (Supplier<Object>) PromptTemplate::new,
            PromptTemplateIndex.class),
        Arguments.of(
            Entity.AI_GOVERNANCE_POLICY,
            (Supplier<Object>) AIGovernancePolicy::new,
            AiGovernancePolicyIndex.class),
        Arguments.of(
            Entity.AI_GOVERNANCE_FRAMEWORK,
            (Supplier<Object>) AIGovernanceFramework::new,
            AiGovernanceFrameworkIndex.class),
        Arguments.of(
            Entity.AI_FRAMEWORK_CONTROL,
            (Supplier<Object>) AIFrameworkControl::new,
            AiFrameworkControlIndex.class),
        Arguments.of(
            Entity.AUDIT_REPORT, (Supplier<Object>) AuditReport::new, AuditReportIndex.class),
        Arguments.of(
            Entity.DATA_CONTRACT, (Supplier<Object>) DataContract::new, DataContractIndex.class),
        Arguments.of(Entity.TAG, (Supplier<Object>) Tag::new, TagIndex.class),
        Arguments.of(
            Entity.CLASSIFICATION,
            (Supplier<Object>) Classification::new,
            ClassificationIndex.class),
        Arguments.of(Entity.QUERY, (Supplier<Object>) Query::new, QueryIndex.class),
        Arguments.of(
            Entity.QUERY_COST_RECORD,
            (Supplier<Object>) QueryCostRecord::new,
            QueryCostRecordIndex.class),
        Arguments.of(Entity.CONTAINER, (Supplier<Object>) Container::new, ContainerIndex.class),
        Arguments.of(Entity.DATABASE, (Supplier<Object>) Database::new, DatabaseIndex.class),
        Arguments.of(
            Entity.DATABASE_SCHEMA,
            (Supplier<Object>) DatabaseSchema::new,
            DatabaseSchemaIndex.class),
        Arguments.of(Entity.TEST_CASE, (Supplier<Object>) TestCase::new, TestCaseIndex.class),
        Arguments.of(Entity.TEST_SUITE, (Supplier<Object>) TestSuite::new, TestSuiteIndex.class),
        Arguments.of(Entity.CHART, (Supplier<Object>) Chart::new, ChartIndex.class),
        Arguments.of(
            Entity.DASHBOARD_DATA_MODEL,
            (Supplier<Object>) DashboardDataModel::new,
            DashboardDataModelIndex.class),
        Arguments.of(
            Entity.API_COLLECTION, (Supplier<Object>) APICollection::new, APICollectionIndex.class),
        Arguments.of(
            Entity.API_ENDPOINT, (Supplier<Object>) APIEndpoint::new, APIEndpointIndex.class),
        Arguments.of(
            Entity.DASHBOARD_SERVICE,
            (Supplier<Object>) DashboardService::new,
            DashboardServiceIndex.class),
        Arguments.of(
            Entity.DATABASE_SERVICE,
            (Supplier<Object>) DatabaseService::new,
            DatabaseServiceIndex.class),
        Arguments.of(
            Entity.MESSAGING_SERVICE,
            (Supplier<Object>) MessagingService::new,
            MessagingServiceIndex.class),
        Arguments.of(
            Entity.MLMODEL_SERVICE,
            (Supplier<Object>) MlModelService::new,
            MlModelServiceIndex.class),
        Arguments.of(Entity.LLM_SERVICE, (Supplier<Object>) LLMService::new, LlmServiceIndex.class),
        Arguments.of(Entity.MCP_SERVER, (Supplier<Object>) McpServer::new, McpServerIndex.class),
        Arguments.of(
            Entity.MCP_EXECUTION, (Supplier<Object>) McpExecution::new, McpExecutionIndex.class),
        Arguments.of(Entity.MCP_SERVICE, (Supplier<Object>) McpService::new, McpServiceIndex.class),
        Arguments.of(
            Entity.SEARCH_SERVICE, (Supplier<Object>) SearchService::new, SearchServiceIndex.class),
        Arguments.of(
            Entity.SECURITY_SERVICE,
            (Supplier<Object>) SecurityService::new,
            SecurityServiceIndex.class),
        Arguments.of(Entity.API_SERVICE, (Supplier<Object>) ApiService::new, APIServiceIndex.class),
        Arguments.of(
            Entity.SEARCH_INDEX,
            (Supplier<Object>) org.openmetadata.schema.entity.data.SearchIndex::new,
            SearchEntityIndex.class),
        Arguments.of(
            Entity.PIPELINE_SERVICE,
            (Supplier<Object>) PipelineService::new,
            PipelineServiceIndex.class),
        Arguments.of(
            Entity.STORAGE_SERVICE,
            (Supplier<Object>) StorageService::new,
            StorageServiceIndex.class),
        Arguments.of(
            Entity.DRIVE_SERVICE, (Supplier<Object>) DriveService::new, DriveServiceIndex.class),
        Arguments.of(Entity.DOMAIN, (Supplier<Object>) Domain::new, DomainIndex.class),
        Arguments.of(
            Entity.STORED_PROCEDURE,
            (Supplier<Object>) StoredProcedure::new,
            StoredProcedureIndex.class),
        Arguments.of(Entity.DIRECTORY, (Supplier<Object>) Directory::new, DirectoryIndex.class),
        Arguments.of(Entity.FILE, (Supplier<Object>) File::new, FileIndex.class),
        Arguments.of(
            Entity.SPREADSHEET, (Supplier<Object>) Spreadsheet::new, SpreadsheetIndex.class),
        Arguments.of(Entity.WORKSHEET, (Supplier<Object>) Worksheet::new, WorksheetIndex.class),
        Arguments.of(
            Entity.DATA_PRODUCT, (Supplier<Object>) DataProduct::new, DataProductIndex.class),
        Arguments.of(
            Entity.METADATA_SERVICE,
            (Supplier<Object>) MetadataService::new,
            MetadataServiceIndex.class),
        Arguments.of(
            Entity.ENTITY_REPORT_DATA,
            reportData(ReportData.ReportDataType.ENTITY_REPORT_DATA),
            EntityReportDataIndex.class),
        Arguments.of(
            Entity.WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA,
            reportData(ReportData.ReportDataType.WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA),
            WebAnalyticEntityViewReportDataIndex.class),
        Arguments.of(
            Entity.WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA,
            reportData(ReportData.ReportDataType.WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA),
            WebAnalyticUserActivityReportDataIndex.class),
        Arguments.of(
            Entity.RAW_COST_ANALYSIS_REPORT_DATA,
            reportData(ReportData.ReportDataType.RAW_COST_ANALYSIS_REPORT_DATA),
            RawCostAnalysisReportDataIndex.class),
        Arguments.of(
            Entity.AGGREGATED_COST_ANALYSIS_REPORT_DATA,
            reportData(ReportData.ReportDataType.AGGREGATED_COST_ANALYSIS_REPORT_DATA),
            AggregatedCostAnalysisReportDataIndex.class),
        Arguments.of(
            Entity.TEST_CASE_RESOLUTION_STATUS,
            (Supplier<Object>) TestCaseResolutionStatus::new,
            TestCaseResolutionStatusIndex.class),
        Arguments.of(
            Entity.TEST_CASE_RESULT,
            (Supplier<Object>) TestCaseResult::new,
            TestCaseResultIndex.class),
        Arguments.of(
            Entity.PIPELINE_EXECUTION,
            (Supplier<Object>)
                () ->
                    new PipelineExecutionIndex.PipelineExecutionData(
                        new Pipeline(), new PipelineStatus()),
            PipelineExecutionIndex.class));
  }

  private static Supplier<Object> reportData(ReportData.ReportDataType type) {
    return () -> new ReportData().withReportDataType(type);
  }
}

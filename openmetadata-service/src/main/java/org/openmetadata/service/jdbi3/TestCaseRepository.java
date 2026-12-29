package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.addField;
import static org.openmetadata.csv.CsvUtil.addGlossaryTerms;
import static org.openmetadata.csv.CsvUtil.addTagLabels;
import static org.openmetadata.schema.type.EventType.ENTITY_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE;
import static org.openmetadata.schema.type.EventType.LOGICAL_TEST_CASE_ADDED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_FOLLOWERS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_REVIEWERS;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.Entity.FIELD_TEST_SUITES;
import static org.openmetadata.service.Entity.INGESTION_BOT_NAME;
import static org.openmetadata.service.Entity.TABLE;
import static org.openmetadata.service.Entity.TEST_CASE;
import static org.openmetadata.service.Entity.TEST_CASE_RESULT;
import static org.openmetadata.service.Entity.TEST_DEFINITION;
import static org.openmetadata.service.Entity.TEST_SUITE;
import static org.openmetadata.service.Entity.getEntityTimeSeriesRepository;
import static org.openmetadata.service.Entity.populateEntityFieldTags;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityNotFound;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.Lists;
import jakarta.json.JsonObject;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.jetbrains.annotations.NotNull;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.csv.CsvSearchBatch;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.EntityTimeSeriesInterface;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseGeneratedBy;
import org.openmetadata.schema.tests.TestCaseParameter;
import org.openmetadata.schema.tests.TestCaseParameterValidationRule;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.tests.TestPlatform;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatus;
import org.openmetadata.schema.tests.type.TestCaseResolutionStatusTypes;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TestCaseParameterValidationRuleType;
import org.openmetadata.schema.type.TestDefinitionEntityType;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.csv.CsvAsyncJobArgs;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.events.lifecycle.EntityUpdateContext;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.EntityRelationshipNotFoundException;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.resources.dqtests.TestCaseResource;
import org.openmetadata.service.resources.dqtests.TestCaseWriteAuthRequests;
import org.openmetadata.service.resources.dqtests.TestSuiteMapper;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchResultListMapper;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.vector.TestCaseBodyTextContributor;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.mask.FailedRowsSamplePolicy;
import org.openmetadata.service.security.mask.FailedRowsSamplePolicy.TableDiffSettings;
import org.openmetadata.service.security.policyevaluator.DomainAccessFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;

@Slf4j
public class TestCaseRepository extends EntityRepository<TestCase> {
  static final int FAILING_ENTITY_BATCH_SIZE = 100;
  private static final String FAILING_ENTITY_FILTER_PREFIX = "entity";
  private static final String TABLE_DIFF_TEST_DEFINITION = "tableDiff";
  private static final String ORIGIN_ENTITY_FQN_FIELD = "originEntityFQN";
  private static final String TEST_CASE_STATUS_SEARCH_FIELD = "testCaseResult.testCaseStatus";
  public static final String TEST_SUITE_FIELD = "testSuite";
  public static final String FIELD_ENTITY_LINK = "entityLink";
  public static final String TEST_DEFINITION_FIELD = "testDefinition";
  public static final String INCIDENTS_FIELD = "incidentId";
  public static final String INCIDENT_STATUS_FIELD = "incidentStatus";
  public static final String DATA_QUALITY_DIMENSION_FIELD = "dataQualityDimension";
  // The search document denormalizes the dimension to its name under a dedicated key. The
  // EntityReference-typed DATA_QUALITY_DIMENSION_FIELD is never indexed, so a hit read back into a
  // TestCase can never carry a string where the POJO expects a reference.
  public static final String DATA_QUALITY_DIMENSION_NAME_FIELD = "dataQualityDimensionName";
  private static final String UPDATE_FIELDS =
      "owners,entityLink,testSuite,testSuites,testDefinition,dimensionColumns,topDimensions";
  private static final String PATCH_FIELDS =
      "owners,entityLink,testSuite,testSuites,testDefinition,computePassedFailedRowCount,useDynamicAssertion,dimensionColumns,topDimensions";
  private static final String PLATFORM_WIDE_EXPORT = "*";
  // `domains` is required so the CSV paths can post-filter on the domain each test case inherits
  // from its linked table — test cases never materialize a domain relationship of their own.
  private static final String EXPORT_FIELDS = "testDefinition,testSuite,domains";
  private static final String PLATFORM_WIDE_EXPORT_FIELDS =
      "testDefinition,testSuite,dataProducts,domains";
  private static final String EXPORT_ENTITY_NOT_FOUND =
      "Entity '%s' not found. Please provide a valid table FQN, test suite FQN, or '*' for platform-wide export.";
  private static final String OUT_OF_DOMAIN_MESSAGE =
      "Entity '%s' is outside the domains you have access to";
  // One message for "absent" and for "outside your domains" — telling them apart would turn the
  // row detail into a cross-domain existence oracle.
  private static final String TEST_SUITE_UNAVAILABLE_MESSAGE = "Test suite '%s' not found";
  public static final String FAILED_ROWS_SAMPLE_EXTENSION = "testCase.failedRowsSample";
  public static final String TEST_SUITES_REVISION_EXTENSION =
      "internal.testCase.testSuitesRevision";
  public static final String TEST_SUITES_REVISION_FIELD = "testSuitesRevision";
  private static final String TEST_SUITES_REVISION_SCHEMA = "testSuitesRevision";

  public TestCaseRepository() {
    super(
        TestCaseResource.COLLECTION_PATH,
        TEST_CASE,
        TestCase.class,
        Entity.getCollectionDAO().testCaseDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS);
    supportsSearch = true;
    TestCaseBodyTextContributor.INSTANCE.register();
    onlyReviewersDeleteInReview = true;
    approvalTaskReviewsEntityStatus = true;
    // Add the canonical name for test case results
    // As test case result` does not have its own repository
    EntityTimeSeriesInterface.CANONICAL_ENTITY_NAME_MAP.put(
        Entity.TEST_CASE_RESULT.toLowerCase(Locale.ROOT), Entity.TEST_CASE_RESULT);
  }

  @Override
  public void setFields(TestCase test, Fields fields, RelationIncludes relationIncludes) {
    test.setTestSuites(
        fields.contains(Entity.FIELD_TEST_SUITES) ? getTestSuites(test) : test.getTestSuites());
    test.setTestSuite(
        fields.contains(TEST_SUITE_FIELD)
            ? findExecutableTestSuiteForTestCase(test.getId())
            : test.getTestSuite());
    test.setTestDefinition(
        fields.contains(TEST_DEFINITION) ? getTestDefinition(test) : test.getTestDefinition());
    test.setTestCaseResult(
        fields.contains(TEST_CASE_RESULT) ? getTestCaseResult(test) : test.getTestCaseResult());
    test.setIncidentId(
        fields.contains(INCIDENTS_FIELD) ? getIncidentId(test) : test.getIncidentId());
    test.setIncidentStatus(
        fields.contains(INCIDENT_STATUS_FIELD)
            ? getIncidentStatus(test)
            : test.getIncidentStatus());
    // Always resolved rather than gated on `fields`: the dimension is not stored on the test case
    // and every consumer (search indexing, the UI, the DQ dashboards) expects it to be there.
    test.setDataQualityDimension(readDataQualityDimension(test.getId()));
  }

  /**
   * Reads the dimension straight off the relationship rather than through getFromEntityRef so the
   * inherited marker stored on the row survives into the reference the API returns.
   */
  private EntityReference readDataQualityDimension(UUID testCaseId) {
    List<CollectionDAO.EntityRelationshipRecord> records =
        findFromRecords(
            testCaseId, TEST_CASE, Relationship.RELATED_TO, Entity.DATA_QUALITY_DIMENSION);
    if (nullOrEmpty(records)) {
      return null;
    }
    CollectionDAO.EntityRelationshipRecord record = records.get(0);
    try {
      return Entity.getEntityReferenceById(Entity.DATA_QUALITY_DIMENSION, record.getId(), ALL)
          .withInherited(isInheritedMarker(record.getJson()));
    } catch (EntityNotFoundException e) {
      // Relationship left behind by a dimension that is gone: report no dimension rather than fail
      // the read of the test case.
      return null;
    }
  }

  /** True when the relationship row carries the marker written by {@link #inheritedMarker}. */
  static Boolean isInheritedMarker(String relationshipJson) {
    if (nullOrEmpty(relationshipJson)) {
      return null;
    }
    try {
      JsonNode node = JsonUtils.readTree(relationshipJson).get("inherited");
      return node != null && node.asBoolean() ? true : null;
    } catch (Exception e) {
      LOG.debug("Unreadable relationship json [{}]", relationshipJson, e);
      return null;
    }
  }

  private static final ThreadLocal<Map<String, Table>> linkedTablesCache = new ThreadLocal<>();

  @Override
  public void setFieldsInBulk(Fields fields, List<TestCase> testCases) {
    if (testCases == null || testCases.isEmpty()) {
      return;
    }

    if (fields.contains(TEST_DEFINITION)) {
      fetchAndSetTestDefinitions(testCases);
    }

    // Not gated on `fields`, mirroring setFields: the dimension lives only in the relationship
    // table, so it would otherwise come back null on every list response.
    fetchAndSetDataQualityDimensions(testCases);

    if (fields.contains(TEST_SUITE_FIELD) || fields.contains(Entity.FIELD_TEST_SUITES)) {
      fetchAndSetTestSuitesData(
          testCases, fields.contains(TEST_SUITE_FIELD), fields.contains(Entity.FIELD_TEST_SUITES));
    }

    if (fields.contains(TEST_CASE_RESULT) || fields.contains(INCIDENTS_FIELD)) {
      fetchAndSetTestCaseResultsAndIncidents(
          testCases, fields.contains(TEST_CASE_RESULT), fields.contains(INCIDENTS_FIELD));
    }

    if (fields.contains(INCIDENT_STATUS_FIELD)) {
      fetchAndSetIncidentStatuses(testCases);
    }

    Set<String> linkedTableFields = resolveLinkedTableFields(testCases, fields);
    if (!linkedTableFields.isEmpty()) {
      Map<String, Table> tableCache = batchLoadLinkedTables(testCases, linkedTableFields);
      linkedTablesCache.set(tableCache);
    }

    try {
      if (fields.contains(FIELD_TAGS)) {
        fetchAndSetTags(testCases);
      }
      super.setFieldsInBulk(fields, testCases);
    } finally {
      linkedTablesCache.remove();
    }
  }

  @Override
  public ResultList<TestCase> listFromSearchWithOffset(
      UriInfo uriInfo,
      Fields fields,
      SearchListFilter searchListFilter,
      int limit,
      int offset,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SecurityContext securityContext)
      throws IOException {
    ResultList<TestCase> resultList =
        super.listFromSearchWithOffset(
            uriInfo,
            fields,
            searchListFilter,
            limit,
            offset,
            searchSortFilter,
            q,
            queryString,
            securityContext);
    if (fields.contains(INCIDENT_STATUS_FIELD) && !nullOrEmpty(resultList.getData())) {
      fetchAndSetIncidentStatuses(resultList.getData());
    }
    return resultList;
  }

  /** The result index authorizes against these tables, even for cases with explicit domains. */
  public Map<String, Table> getLinkedTablesForResults(
      List<TestCase> testCases, boolean includeCertification) {
    return batchLoadLinkedTables(
        testCases,
        includeCertification ? Set.of(FIELD_DOMAINS, "certification") : Set.of(FIELD_DOMAINS));
  }

  private Map<String, Table> batchLoadLinkedTables(
      List<TestCase> testCases, Set<String> tableFields) {
    if (tableFields == null || tableFields.isEmpty()) {
      return new HashMap<>();
    }

    Map<String, String> fqnToEntityLink = new HashMap<>();
    for (TestCase tc : testCases) {
      try {
        EntityLink link = EntityLink.parse(tc.getEntityLink());
        fqnToEntityLink.putIfAbsent(link.getEntityFQN(), tc.getEntityLink());
      } catch (Exception e) {
        LOG.warn("Failed to parse entity link for test case {}: {}", tc.getId(), e.getMessage());
      }
    }

    if (fqnToEntityLink.isEmpty()) {
      return new HashMap<>();
    }

    TableRepository tableRepo = (TableRepository) Entity.getEntityRepository(TABLE);
    List<Table> tables =
        tableRepo.getDao().findEntityByNames(new ArrayList<>(fqnToEntityLink.keySet()), ALL);
    tableRepo.setFieldsInBulk(
        new Fields(
            Set.of(
                "tags",
                "columns",
                FIELD_OWNERS,
                "domains",
                "dataProducts",
                FIELD_FOLLOWERS,
                "certification"),
            String.join(",", tableFields)),
        tables);

    return tables.stream()
        .collect(Collectors.toMap(Table::getFullyQualifiedName, Function.identity(), (a, b) -> a));
  }

  private Set<String> resolveLinkedTableFields(List<TestCase> testCases, Fields fields) {
    Set<String> tableFields = new HashSet<>();
    if (fields.contains(FIELD_OWNERS)) {
      tableFields.add(FIELD_OWNERS);
    }
    if (fields.contains("domains")) {
      tableFields.add("domains");
    }
    if (fields.contains(FIELD_DATA_PRODUCTS)) {
      tableFields.add(FIELD_DATA_PRODUCTS);
    }
    if (fields.contains(FIELD_FOLLOWERS)) {
      tableFields.add(FIELD_FOLLOWERS);
    }
    if (fields.contains(FIELD_TAGS)) {
      tableFields.add(FIELD_TAGS);
      if (hasColumnScopedEntityLink(testCases)) {
        tableFields.add("columns");
      }
    }
    return tableFields;
  }

  private boolean hasColumnScopedEntityLink(List<TestCase> testCases) {
    for (TestCase testCase : testCases) {
      try {
        EntityLink entityLink = EntityLink.parse(testCase.getEntityLink());
        if ("columns".equals(entityLink.getFieldName())) {
          return true;
        }
      } catch (Exception e) {
        LOG.warn(
            "Failed to parse entity link for test case {}: {}", testCase.getId(), e.getMessage());
      }
    }
    return false;
  }

  private void fetchAndSetTestDefinitions(List<TestCase> testCases) {
    List<String> testCaseIds =
        testCases.stream().map(TestCase::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> testDefinitionRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                testCaseIds, Relationship.CONTAINS.ordinal(), TEST_DEFINITION, TEST_CASE);

    List<UUID> testDefIds =
        testDefinitionRecords.stream().map(r -> UUID.fromString(r.getFromId())).distinct().toList();
    List<EntityReference> refs = Entity.getEntityReferencesByIds(TEST_DEFINITION, testDefIds, ALL);
    Map<UUID, EntityReference> refMap =
        refs.stream().collect(Collectors.toMap(EntityReference::getId, Function.identity()));

    Map<UUID, EntityReference> testDefinitionMap = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject testRecord : testDefinitionRecords) {
      UUID testCaseId = UUID.fromString(testRecord.getToId());
      UUID testDefId = UUID.fromString(testRecord.getFromId());
      EntityReference testDefRef = refMap.get(testDefId);
      if (testDefRef != null) {
        testDefinitionMap.put(testCaseId, testDefRef);
      }
    }

    for (TestCase testCase : testCases) {
      testCase.setTestDefinition(testDefinitionMap.get(testCase.getId()));
    }
  }

  private void fetchAndSetDataQualityDimensions(List<TestCase> testCases) {
    List<String> testCaseIds =
        testCases.stream().map(TestCase::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> dimensionRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                testCaseIds,
                Relationship.RELATED_TO.ordinal(),
                Entity.DATA_QUALITY_DIMENSION,
                TEST_CASE);
    if (dimensionRecords.isEmpty()) {
      return;
    }

    List<UUID> dimensionIds =
        dimensionRecords.stream().map(r -> UUID.fromString(r.getFromId())).distinct().toList();
    Map<UUID, EntityReference> refMap =
        Entity.getEntityReferencesByIds(Entity.DATA_QUALITY_DIMENSION, dimensionIds, ALL).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity()));

    Map<UUID, EntityReference> byTestCase = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject relation : dimensionRecords) {
      EntityReference ref = refMap.get(UUID.fromString(relation.getFromId()));
      if (ref != null) {
        // Copied per test case: the same dimension reference is shared across the page, but the
        // inherited marker is a property of each individual relationship row.
        byTestCase.put(
            UUID.fromString(relation.getToId()),
            new EntityReference()
                .withId(ref.getId())
                .withType(ref.getType())
                .withName(ref.getName())
                .withFullyQualifiedName(ref.getFullyQualifiedName())
                .withDisplayName(ref.getDisplayName())
                .withDescription(ref.getDescription())
                .withDeleted(ref.getDeleted())
                .withInherited(isInheritedMarker(relation.getJson())));
      }
    }

    for (TestCase testCase : testCases) {
      testCase.setDataQualityDimension(byTestCase.get(testCase.getId()));
    }
  }

  private void fetchAndSetTestSuitesData(
      List<TestCase> testCases, boolean setBasicSuite, boolean setAllSuites) {
    List<String> testCaseIds =
        testCases.stream().map(TestCase::getId).map(UUID::toString).distinct().toList();

    List<CollectionDAO.EntityRelationshipObject> testSuiteRecords =
        daoCollection
            .relationshipDAO()
            .findFromBatch(testCaseIds, Relationship.CONTAINS.ordinal(), TEST_SUITE, TEST_CASE);

    Set<UUID> uniqueSuiteIds = new HashSet<>();
    for (CollectionDAO.EntityRelationshipObject record : testSuiteRecords) {
      uniqueSuiteIds.add(UUID.fromString(record.getFromId()));
    }

    TestSuiteRepository testSuiteRepo =
        (TestSuiteRepository) Entity.getEntityRepository(TEST_SUITE);
    List<TestSuite> allSuites =
        testSuiteRepo.getDao().findEntitiesByIds(new ArrayList<>(uniqueSuiteIds), ALL);

    Set<UUID> liveSuiteIds = allSuites.stream().map(TestSuite::getId).collect(Collectors.toSet());
    cleanupOrphanTestSuiteRelationships(testSuiteRecords, liveSuiteIds);

    if (setAllSuites) {
      // As getTestSuites reads them for one test case: the reviewers too, which its test cases
      // inherit from the suites listed here.
      testSuiteRepo.setFieldsInBulk(
          new Fields(Set.of(FIELD_OWNERS, "domains", FIELD_REVIEWERS), "owners,domains,reviewers"),
          allSuites);
    }

    Map<UUID, TestSuite> suiteMap =
        allSuites.stream()
            .collect(Collectors.toMap(TestSuite::getId, Function.identity(), (a, b) -> a));

    if (setBasicSuite) {
      Map<UUID, EntityReference> testCaseToBasicSuite = new HashMap<>();
      Map<UUID, EntityReference> testCaseToFirstSuite = new HashMap<>();
      for (CollectionDAO.EntityRelationshipObject record : testSuiteRecords) {
        UUID testCaseId = UUID.fromString(record.getToId());
        UUID suiteId = UUID.fromString(record.getFromId());
        TestSuite suite = suiteMap.get(suiteId);
        if (suite != null) {
          testCaseToFirstSuite.putIfAbsent(testCaseId, suite.getEntityReference());
          if (Boolean.TRUE.equals(suite.getBasic())) {
            testCaseToBasicSuite.put(testCaseId, suite.getEntityReference());
          }
        }
      }
      for (TestCase testCase : testCases) {
        EntityReference basicRef = testCaseToBasicSuite.get(testCase.getId());
        testCase.setTestSuite(
            basicRef != null ? basicRef : testCaseToFirstSuite.get(testCase.getId()));
      }
    }

    if (setAllSuites) {
      Map<UUID, List<TestSuite>> testCaseToTestSuites = new HashMap<>();
      for (CollectionDAO.EntityRelationshipObject record : testSuiteRecords) {
        UUID testCaseId = UUID.fromString(record.getToId());
        UUID suiteId = UUID.fromString(record.getFromId());
        TestSuite suite = suiteMap.get(suiteId);
        if (suite != null) {
          TestSuite copy =
              JsonUtils.readValue(JsonUtils.pojoToJson(suite), TestSuite.class)
                  .withInherited(true)
                  .withChangeDescription(null);
          testCaseToTestSuites.computeIfAbsent(testCaseId, k -> new ArrayList<>()).add(copy);
        }
      }
      for (TestCase testCase : testCases) {
        List<TestSuite> suiteList = testCaseToTestSuites.get(testCase.getId());
        testCase.setTestSuites(suiteList != null ? suiteList : new ArrayList<>());
      }
    }
  }

  private void cleanupOrphanTestSuiteRelationships(
      List<CollectionDAO.EntityRelationshipObject> records, Set<UUID> liveSuiteIds) {
    for (CollectionDAO.EntityRelationshipObject record : records) {
      UUID suiteId = UUID.fromString(record.getFromId());
      if (liveSuiteIds.contains(suiteId)) {
        continue;
      }
      UUID testCaseId = UUID.fromString(record.getToId());
      LOG.warn(
          "Cleaning up orphan relationship: test case {} -> missing test suite {}",
          testCaseId,
          suiteId);
      try {
        daoCollection
            .relationshipDAO()
            .delete(suiteId, TEST_SUITE, testCaseId, TEST_CASE, Relationship.CONTAINS.ordinal());
      } catch (Exception ex) {
        LOG.debug(
            "Failed to delete orphan relationship {}->{}: {}",
            suiteId,
            testCaseId,
            ex.getMessage());
      }
    }
  }

  private void fetchAndSetTestCaseResultsAndIncidents(
      List<TestCase> testCases, boolean setResults, boolean setIncidents) {
    List<String> fqns = testCases.stream().map(TestCase::getFullyQualifiedName).distinct().toList();

    if (fqns.isEmpty()) {
      return;
    }

    Map<String, String> fqnHashToFqn = new HashMap<>();
    for (String fqn : fqns) {
      fqnHashToFqn.put(FullyQualifiedName.buildHash(fqn), fqn);
    }

    Map<String, TestCaseResult> fqnToResult = new HashMap<>();
    if (setResults) {
      List<CollectionDAO.LatestRecordWithFQNHash> records =
          daoCollection.dataQualityDataTimeSeriesDao().getLatestRecordBatch(fqns);
      for (CollectionDAO.LatestRecordWithFQNHash record : records) {
        String fqn = fqnHashToFqn.get(record.getEntityFQNHash());
        if (fqn != null && record.getJson() != null) {
          TestCaseResult result = JsonUtils.readValue(record.getJson(), TestCaseResult.class);
          if (result != null) {
            fqnToResult.put(fqn, result);
          }
        }
      }
    }

    // Ongoing incident = latest unresolved resolution-status record, not the result's stamped id.
    Map<String, UUID> fqnToOngoingIncident = new HashMap<>();
    if (setIncidents) {
      List<CollectionDAO.LatestRecordWithFQNHash> incidentRecords =
          daoCollection.testCaseResolutionStatusTimeSeriesDao().getLatestRecordBatch(fqns);
      for (CollectionDAO.LatestRecordWithFQNHash record : incidentRecords) {
        String fqn = fqnHashToFqn.get(record.getEntityFQNHash());
        if (fqn != null && record.getJson() != null) {
          TestCaseResolutionStatus latest =
              JsonUtils.readValue(record.getJson(), TestCaseResolutionStatus.class);
          if (latest != null
              && latest.getStateId() != null
              && !TestCaseResolutionStatusTypes.Resolved.equals(
                  latest.getTestCaseResolutionStatusType())) {
            fqnToOngoingIncident.put(fqn, latest.getStateId());
          }
        }
      }
    }

    for (TestCase testCase : testCases) {
      if (setResults) {
        testCase.setTestCaseResult(fqnToResult.get(testCase.getFullyQualifiedName()));
      }
      if (setIncidents) {
        testCase.setIncidentId(fqnToOngoingIncident.get(testCase.getFullyQualifiedName()));
      }
    }
  }

  private void fetchAndSetIncidentStatuses(List<TestCase> testCases) {
    List<String> fqns =
        testCases.stream()
            .map(TestCase::getFullyQualifiedName)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

    List<CollectionDAO.LatestRecordWithFQNHash> records =
        daoCollection.testCaseResolutionStatusTimeSeriesDao().getLatestRecordBatch(fqns);

    Map<String, TestCaseResolutionStatus> hashToStatus = new HashMap<>();
    for (CollectionDAO.LatestRecordWithFQNHash record : records) {
      if (record.getJson() != null) {
        hashToStatus.put(
            record.getEntityFQNHash(),
            JsonUtils.readValue(record.getJson(), TestCaseResolutionStatus.class));
      }
    }

    for (TestCase testCase : testCases) {
      testCase.setIncidentStatus(
          hashToStatus.get(FullyQualifiedName.buildHash(testCase.getFullyQualifiedName())));
    }
  }

  private void fetchAndSetTags(List<TestCase> testCases) {
    Map<String, Table> tableCache = linkedTablesCache.get();
    if (tableCache == null) {
      Set<String> tableFields = new HashSet<>();
      tableFields.add(FIELD_TAGS);
      if (hasColumnScopedEntityLink(testCases)) {
        tableFields.add("columns");
      }
      tableCache = batchLoadLinkedTables(testCases, tableFields);
    }

    for (TestCase testCase : testCases) {
      try {
        EntityLink entityLink = EntityLink.parse(testCase.getEntityLink());
        Table table = tableCache.get(entityLink.getEntityFQN());
        if (table == null) {
          testCase.setTags(new ArrayList<>());
          continue;
        }
        List<TagLabel> tags =
            table.getTags() != null ? new ArrayList<>(table.getTags()) : new ArrayList<>();

        if (entityLink.getFieldName() != null && entityLink.getFieldName().equals("columns")) {
          Optional.ofNullable(
                  ColumnUtil.resolveColumnByPath(
                      table.getColumns(), entityLink.getArrayFieldName()))
              .ifPresent(column -> tags.addAll(column.getTags()));
        }

        testCase.setTags(tags);
      } catch (Exception e) {
        LOG.warn("Failed to fetch tags for test case {}: {}", testCase.getId(), e.getMessage());
        testCase.setTags(new ArrayList<>());
      }
    }
  }

  @Override
  public void setInheritedFields(TestCase testCase, Fields fields) {
    Map<String, Table> tableCache = linkedTablesCache.get();
    EntityLink entityLink = EntityLink.parse(testCase.getEntityLink());
    Table table = tableCache != null ? tableCache.get(entityLink.getEntityFQN()) : null;

    if (table == null) {
      Set<String> linkedTableFields = resolveLinkedTableFields(List.of(testCase), fields);
      if (!linkedTableFields.isEmpty()) {
        table = Entity.getEntity(entityLink, String.join(",", linkedTableFields), ALL);
      }
    }

    if (table != null) {
      inheritOwners(testCase, fields, table);
      inheritDomains(testCase, fields, table);
      inheritDataProducts(testCase, fields, table);
      inheritTags(testCase, fields, table);
      inheritFollowers(testCase, fields, table);
    }

    if (fields.contains(FIELD_REVIEWERS)) {
      // The suites are read here unless they were requested too: an unrequested testSuites is an
      // empty list, not null, and reading it would drop the reviewers the suites pass down.
      List<TestSuite> testSuites =
          fields.contains(Entity.FIELD_TEST_SUITES) && testCase.getTestSuites() != null
              ? testCase.getTestSuites()
              : getTestSuites(testCase);
      for (TestSuite testSuite : testSuites) {
        inheritReviewers(testCase, fields, testSuite);
      }
    }
  }

  @Override
  protected void setInheritedFields(List<TestCase> testCases, Fields fields) {
    Map<String, Table> tableCache = linkedTablesCache.get();
    if (tableCache == null) {
      Set<String> linkedTableFields = resolveLinkedTableFields(testCases, fields);
      tableCache = batchLoadLinkedTables(testCases, linkedTableFields);
    }

    Map<UUID, List<TestSuite>> testCaseToSuites = null;
    if (fields.contains(FIELD_REVIEWERS)) {
      testCaseToSuites = new HashMap<>();
      // An unrequested testSuites is an empty list, not null: read the suites unless requested.
      boolean suitesLoaded = fields.contains(Entity.FIELD_TEST_SUITES);
      List<TestCase> missingTestSuites = new ArrayList<>();
      for (TestCase tc : testCases) {
        if (suitesLoaded && tc.getTestSuites() != null) {
          testCaseToSuites.put(tc.getId(), tc.getTestSuites());
        } else {
          missingTestSuites.add(tc);
        }
      }

      if (!missingTestSuites.isEmpty()) {
        List<String> missingIds =
            missingTestSuites.stream().map(TestCase::getId).map(UUID::toString).distinct().toList();
        List<CollectionDAO.EntityRelationshipObject> suiteRecords =
            daoCollection
                .relationshipDAO()
                .findFromBatch(missingIds, Relationship.CONTAINS.ordinal(), TEST_SUITE, TEST_CASE);

        Set<UUID> suiteIds = new HashSet<>();
        for (CollectionDAO.EntityRelationshipObject rec : suiteRecords) {
          suiteIds.add(UUID.fromString(rec.getFromId()));
        }
        TestSuiteRepository testSuiteRepo =
            (TestSuiteRepository) Entity.getEntityRepository(TEST_SUITE);
        List<TestSuite> suites =
            testSuiteRepo.getDao().findEntitiesByIds(new ArrayList<>(suiteIds), ALL);
        testSuiteRepo.setFieldsInBulk(new Fields(Set.of(FIELD_REVIEWERS), "reviewers"), suites);
        Map<UUID, TestSuite> suiteMap =
            suites.stream()
                .collect(Collectors.toMap(TestSuite::getId, Function.identity(), (a, b) -> a));

        for (CollectionDAO.EntityRelationshipObject rec : suiteRecords) {
          UUID testCaseId = UUID.fromString(rec.getToId());
          UUID suiteId = UUID.fromString(rec.getFromId());
          TestSuite suite = suiteMap.get(suiteId);
          if (suite != null) {
            testCaseToSuites.computeIfAbsent(testCaseId, k -> new ArrayList<>()).add(suite);
          }
        }
      }
    }

    for (TestCase testCase : testCases) {
      EntityLink entityLink = EntityLink.parse(testCase.getEntityLink());
      Table table = tableCache.get(entityLink.getEntityFQN());
      if (table != null) {
        inheritOwners(testCase, fields, table);
        inheritDomains(testCase, fields, table);
        inheritDataProducts(testCase, fields, table);
        inheritTags(testCase, fields, table);
        inheritFollowers(testCase, fields, table);
      }

      if (fields.contains(FIELD_REVIEWERS) && testCaseToSuites != null) {
        List<TestSuite> suites = testCaseToSuites.getOrDefault(testCase.getId(), List.of());
        for (TestSuite testSuite : suites) {
          inheritReviewers(testCase, fields, testSuite);
        }
      }
    }
  }

  private void inheritTags(TestCase testCase, Fields fields, Table table) {
    if (fields.contains(FIELD_TAGS)) {
      EntityLink entityLink = EntityLink.parse(testCase.getEntityLink());
      List<TagLabel> testCaseTags =
          testCase.getTags() != null ? new ArrayList<>(testCase.getTags()) : new ArrayList<>();
      List<TagLabel> tableTags =
          table.getTags() != null ? new ArrayList<>(table.getTags()) : new ArrayList<>();
      EntityUtil.mergeTags(testCaseTags, filterMutuallyExclusiveConflicts(testCaseTags, tableTags));
      if (entityLink.getFieldName() != null && entityLink.getFieldName().equals("columns")) {
        Optional.ofNullable(
                ColumnUtil.resolveColumnByPath(table.getColumns(), entityLink.getArrayFieldName()))
            .ifPresent(
                column ->
                    EntityUtil.mergeTags(
                        testCaseTags,
                        filterMutuallyExclusiveConflicts(testCaseTags, column.getTags())));
      }
      testCase.setTags(testCaseTags);
    }
  }

  /**
   * Filter out incoming tags that conflict with mutually exclusive tags already present. The test
   * case's own tags take precedence over inherited table/column tags.
   */
  private List<TagLabel> filterMutuallyExclusiveConflicts(
      List<TagLabel> existingTags, List<TagLabel> incomingTags) {
    if (nullOrEmpty(incomingTags) || nullOrEmpty(existingTags)) {
      return incomingTags != null ? incomingTags : new ArrayList<>();
    }
    Set<String> existingExclusiveParents =
        existingTags.stream()
            .filter(
                tag -> {
                  try {
                    return TagLabelUtil.mutuallyExclusive(tag);
                  } catch (Exception e) {
                    return false;
                  }
                })
            .map(tag -> FullyQualifiedName.getParentFQN(tag.getTagFQN()))
            .collect(Collectors.toSet());
    if (existingExclusiveParents.isEmpty()) {
      return incomingTags;
    }
    return incomingTags.stream()
        .filter(
            tag ->
                !existingExclusiveParents.contains(
                    FullyQualifiedName.getParentFQN(tag.getTagFQN())))
        .toList();
  }

  @Override
  public EntityInterface<?> getParentEntity(TestCase entity, String fields) {
    EntityReference testSuite = entity.getTestSuite();

    if (testSuite == null) {
      // Parent is a table (or other entity) via entityLink
      EntityLink entityLink = EntityLink.parse(entity.getEntityLink());
      String filteredFields = EntityUtil.getFilteredFields(entityLink.getEntityType(), fields);
      return Entity.getEntity(entityLink, filteredFields, ALL);
    } else {
      // Parent is a test suite
      String filteredFields = EntityUtil.getFilteredFields(TEST_SUITE, fields);
      return Entity.getEntity(testSuite, filteredFields, ALL);
    }
  }

  @Override
  public void clearFields(TestCase test, Fields fields) {
    test.setTestSuites(fields.contains(Entity.FIELD_TEST_SUITES) ? test.getTestSuites() : null);
    test.setTestSuite(fields.contains(TEST_SUITE_FIELD) ? test.getTestSuite() : null);
    test.setTestDefinition(fields.contains(TEST_DEFINITION) ? test.getTestDefinition() : null);
    test.setTestCaseResult(fields.contains(TEST_CASE_RESULT) ? test.getTestCaseResult() : null);
  }

  @Override
  public void setFullyQualifiedName(TestCase test) {
    EntityLink entityLink = EntityLink.parse(test.getEntityLink());
    test.setFullyQualifiedName(
        FullyQualifiedName.add(
            entityLink.getFullyQualifiedFieldValue(),
            EntityInterfaceUtil.quoteName(test.getName())));
    test.setEntityFQN(entityLink.getFullyQualifiedFieldValue());
  }

  @Override
  public void prepare(TestCase test, boolean update) {
    if (!update) {
      GeneratedTestScope.requireUnsetOnCreate(test);
    } else if (test.getGeneratedBy() != null) {
      // Before the parameter checks, so a change to what the shape freezes says where the test
      // comes from instead of which parameter it breaks.
      GeneratedTestScope.requireUnchanged(
          get(null, test.getId(), getFields(TEST_DEFINITION), ALL, false), test);
    }
    Table table = validateForWrite(test, update);
    // Create/resolve the basic test suite only after all validations pass.
    // This avoids creating side entities when request validation fails early.
    // PATCH carries the stored suite, so a null check would not re-resolve it after an entityLink
    // move.
    test.setTestSuite(getOrCreateTestSuite(test, table));
  }

  /**
   * Prepares a PUT, given the test the PUT finds by name, or null when it creates one. A stored
   * test that comes from a shape is checked before the parameters, so a change to what the shape
   * freezes says where the test comes from.
   */
  public void prepareInternal(TestCase test, TestCase stored) {
    requireGeneratedScope(test, stored);
    prepareInternal(test, stored != null);
  }

  /**
   * A stored test that comes from a shape keeps what the shape freezes. The real import and its
   * dry run run this same check, so the dry run reports a row that changes what the shape freezes.
   */
  private void requireGeneratedScope(TestCase test, TestCase stored) {
    if (stored != null && stored.getGeneratedBy() != null) {
      GeneratedTestScope.requireFrozenFieldsUnchanged(
          new TestCase()
              .withGeneratedBy(stored.getGeneratedBy())
              .withEntityLink(stored.getEntityLink())
              .withParameterValues(stored.getParameterValues())
              .withTestDefinition(getTestDefinition(stored)),
          test);
    }
  }

  /**
   * What a dry-run row leaves for the next row of the same test case: the parsed row plus what the
   * real import keeps from the stored test case, namely its id and its generatedBy, so a later row
   * still has the parameters a shape freezes checked.
   */
  static TestCase dryRunSnapshot(TestCase parsed, TestCase stored) {
    TestCase snapshot = JsonUtils.deepCopy(parsed, TestCase.class);
    if (stored != null && snapshot.getGeneratedBy() == null) {
      snapshot.setGeneratedBy(stored.getGeneratedBy());
    }
    if (snapshot.getId() == null) {
      snapshot.setId(stored != null ? stored.getId() : UUID.randomUUID());
    }
    return snapshot;
  }

  /**
   * Runs the checks {@link #prepareInternal} runs for a test case, minus the basic test suite, so a
   * CSV dry run creates nothing. The dry run and the real import run the same check of what a
   * shape freezes, so the dry run reports a row that changes it. It takes the stored test the row
   * names, or null when the row creates one.
   */
  void checkForImport(TestCase test, TestCase stored) {
    final boolean isUpdate = stored != null;
    requireGeneratedScope(test, stored);
    validateTags(test);
    validateForWrite(test, isUpdate);
    validateExtension(test, isUpdate);
    if (!isUpdate) {
      prepareCertification(test);
    }
  }

  private Table validateForWrite(TestCase test, boolean update) {
    EntityLink entityLink = EntityLink.parse(test.getEntityLink());
    EntityUtil.validateEntityLink(entityLink);

    // Load the linked table for prepare-time validation only.
    // setInheritedFields() will resolve the table again (or use bulk cache in setFieldsInBulk).
    // Avoid storing single-entity prepare state in ThreadLocal across the full request lifecycle.
    Table table = Entity.getEntity(entityLink, "owners,domains,tags,columns,followers", ALL);

    // validate test definition
    TestDefinition testDefinition =
        Entity.getEntity(test.getTestDefinition(), "", Include.NON_DELETED);
    test.setTestDefinition(testDefinition.getEntityReference());

    // Validate that the test definition is enabled (only for new test cases, not updates)
    if (!update && Boolean.FALSE.equals(testDefinition.getEnabled())) {
      throw new IllegalArgumentException(
          String.format(
              "Test definition '%s' is disabled and cannot be used to create test cases",
              testDefinition.getName()));
    }

    validateTestParameters(
        test.getParameterValues(),
        testDefinition.getParameterDefinition(),
        testDefinition.getTestPlatforms(),
        testDefinition);
    validateColumnTestCase(table, entityLink, testDefinition.getEntityType());
    validateDimensionColumns(test, table);
    setDataQualityDimension(test, testDefinition);

    if (!update) {
      TestCaseDefinitionConformance.validate(test, testDefinition, table, entityLink);
    }
    return table;
  }

  /*
   * Get the test suite for a test case. We'll use the entity linked to the test case
   * to find the basic test suite. If it doesn't exist, create a new one.
   */
  private EntityReference getOrCreateTestSuite(TestCase test, EntityInterface<?> tableEntity) {
    try {
      return getTestSuite(tableEntity.getId(), TEST_SUITE, TABLE, Direction.TO);
    } catch (EntityNotFoundException e) {
      var entityLink = EntityLink.parse(test.getEntityLink());
      var testSuiteRepository = (TestSuiteRepository) Entity.getEntityRepository(Entity.TEST_SUITE);
      var mapper = new TestSuiteMapper();
      var createTestSuite =
          new CreateTestSuite()
              .withName(entityLink.getEntityFQN() + ".testSuite")
              .withBasicEntityReference(entityLink.getEntityFQN());
      var testSuite = mapper.createToEntity(createTestSuite, INGESTION_BOT_NAME);
      testSuite.setBasic(true);
      testSuiteRepository.create(null, testSuite);
      return testSuite.getEntityReference();
    }
  }

  private EntityReference getTestSuite(UUID id, String to, String from, Direction direction)
      throws EntityNotFoundException {
    // `testSuite` field returns the executable `testSuite` linked to that testCase
    List<CollectionDAO.EntityRelationshipRecord> records = new ArrayList<>();
    switch (direction) {
      case FROM -> records = findFromRecords(id, to, Relationship.CONTAINS, from);
      case TO -> records = findToRecords(id, from, Relationship.CONTAINS, to);
    }
    for (CollectionDAO.EntityRelationshipRecord testSuiteId : records) {
      TestSuite testSuite = Entity.getEntity(TEST_SUITE, testSuiteId.getId(), "", Include.ALL);
      if (Boolean.TRUE.equals(testSuite.getBasic())) {
        return testSuite.getEntityReference();
      }
    }
    throw new EntityNotFoundException(
        String.format(
                "Error occurred when retrieving executable test suite for testCase %s. ",
                id.toString())
            + "No executable test suite was found.");
  }

  /**
   * Resolve the executable test suite for a test case while tolerating relationships that point
   * to a hard-deleted test suite. Returns null when no live executable suite is found; orphan
   * relationships discovered along the way are deleted so the next read self-heals.
   */
  private EntityReference findExecutableTestSuiteForTestCase(UUID testCaseId) {
    List<CollectionDAO.EntityRelationshipRecord> records =
        findFromRecords(testCaseId, entityType, Relationship.CONTAINS, TEST_SUITE);
    for (CollectionDAO.EntityRelationshipRecord record : records) {
      TestSuite testSuite = loadTestSuiteOrCleanup(testCaseId, record.getId());
      if (testSuite != null && Boolean.TRUE.equals(testSuite.getBasic())) {
        return testSuite.getEntityReference();
      }
    }
    return null;
  }

  private TestSuite loadTestSuiteOrCleanup(UUID testCaseId, UUID testSuiteId) {
    try {
      return Entity.getEntity(TEST_SUITE, testSuiteId, "", Include.ALL);
    } catch (EntityNotFoundException ex) {
      LOG.warn(
          "Cleaning up orphan relationship: test case {} -> missing test suite {}",
          testCaseId,
          testSuiteId);
      try {
        daoCollection
            .relationshipDAO()
            .delete(
                testSuiteId, TEST_SUITE, testCaseId, TEST_CASE, Relationship.CONTAINS.ordinal());
      } catch (Exception cleanupEx) {
        LOG.debug(
            "Failed to delete orphan relationship {}->{}: {}",
            testSuiteId,
            testCaseId,
            cleanupEx.getMessage());
      }
      return null;
    }
  }

  private List<TestSuite> getTestSuites(TestCase test) {
    // `testSuites` field returns all the `testSuite` (executable and logical) linked to that
    // testCase
    List<CollectionDAO.EntityRelationshipRecord> records =
        findFromRecords(test.getId(), entityType, Relationship.CONTAINS, TEST_SUITE);
    List<TestSuite> suites = new ArrayList<>(records.size());
    for (CollectionDAO.EntityRelationshipRecord record : records) {
      try {
        TestSuite suite =
            Entity.<TestSuite>getEntity(
                    TEST_SUITE, record.getId(), "owners,domains,reviewers", Include.ALL, false)
                .withInherited(true)
                .withChangeDescription(null);
        suites.add(suite);
      } catch (EntityNotFoundException ex) {
        LOG.warn(
            "Cleaning up orphan relationship: test case {} -> missing test suite {}",
            test.getId(),
            record.getId());
        try {
          daoCollection
              .relationshipDAO()
              .delete(
                  record.getId(),
                  TEST_SUITE,
                  test.getId(),
                  TEST_CASE,
                  Relationship.CONTAINS.ordinal());
        } catch (Exception cleanupEx) {
          LOG.debug(
              "Failed to delete orphan relationship {}->{}: {}",
              record.getId(),
              test.getId(),
              cleanupEx.getMessage());
        }
      }
    }
    return suites;
  }

  private EntityReference getTestDefinition(TestCase test) {
    return getFromEntityRef(test.getId(), Relationship.CONTAINS, TEST_DEFINITION, true);
  }

  private void validateTestParameters(
      List<TestCaseParameterValue> parameterValues,
      List<TestCaseParameter> parameterDefinition,
      List<TestPlatform> testPlatforms,
      TestDefinition testDefinition) {
    if (parameterValues != null) {

      if (parameterDefinition.isEmpty() && !parameterValues.isEmpty()) {
        throw new IllegalArgumentException(
            "Parameter Values doesn't match Test Definition Parameters");
      }

      if (!testPlatforms.contains(TestPlatform.GREAT_EXPECTATIONS)
          && !testDefinition.getName().equals(TABLE_DIFF_TEST_DEFINITION)) {
        Set<String> definedParameterNames =
            parameterDefinition.stream()
                .map(TestCaseParameter::getName)
                .collect(Collectors.toSet());

        Map<String, Object> values = getParameterValuesMap(parameterValues, definedParameterNames);
        for (TestCaseParameter parameter : parameterDefinition) {
          if (Boolean.TRUE.equals(parameter.getRequired())
              && (!values.containsKey(parameter.getName())
                  || values.get(parameter.getName()) == null)) {
            throw new IllegalArgumentException(
                "Required parameter " + parameter.getName() + " is not passed in parameterValues");
          }
          validateParameterRule(parameter, values);
        }
        TestCaseThresholdValidator.validate(testDefinition, values).forEach(LOG::warn);
      }
    }
  }

  private @NotNull Map<String, Object> getParameterValuesMap(
      List<TestCaseParameterValue> parameterValues, Set<String> definedParameterNames) {
    Map<String, Object> values = new HashMap<>();

    for (TestCaseParameterValue testCaseParameterValue : parameterValues) {
      String parameterName = testCaseParameterValue.getName();

      if (!definedParameterNames.contains(parameterName)) {
        throw new IllegalArgumentException(
            String.format(
                "Parameter '%s' is not defined in the test definition. Defined parameters are: %s",
                parameterName, definedParameterNames));
      }

      values.put(parameterName, testCaseParameterValue.getValue());
    }
    return values;
  }

  private void validateColumnTestCase(
      Table table, EntityLink entityLink, TestDefinitionEntityType testDefinitionEntityType) {
    if (testDefinitionEntityType.equals(TestDefinitionEntityType.COLUMN)) {
      if (entityLink.getFieldName() == null) {
        throw new IllegalArgumentException(
            "Column test case must have a field name and an array field name in the entity link."
                + " e.g. <#E::table::{entityFqn}::columns::{columnName}>");
      }
      if (!entityLink.getFieldName().equals("columns")) {
        throw new IllegalArgumentException(
            String.format(
                "Invalid field name '%s' for column test case. It should be 'columns'."
                    + " e.g. <#E::table::{entityFqn}::columns::{columnName}>",
                entityLink.getFieldName()));
      }
      if (entityLink.getArrayFieldName() != null) {
        ColumnUtil.validateColumnPath(table.getColumns(), entityLink.getArrayFieldName());
      }
    }
  }

  private void validateDimensionColumns(TestCase test, Table table) {
    if (test.getDimensionColumns() != null && !test.getDimensionColumns().isEmpty()) {
      for (String dimensionColumn : test.getDimensionColumns()) {
        // Top-level only: the ingestion runner resolves dimensions against the top-level SQL
        // columns (SQAValidatorMixin.get_column_from_list), so a nested path accepted here would
        // be silently dropped at run time as an Aborted dimension.
        validateColumn(table, dimensionColumn, Boolean.FALSE);
      }
    }
  }

  /**
   * A test case points at a dimension entity — a system one or a custom one created in Settings >
   * Preferences > Data Quality. When none is given, the test case inherits the dimension of its
   * test definition, so that clearing the field resets it to that default.
   */
  static void setDataQualityDimension(TestCase test, TestDefinition testDefinition) {
    EntityReference dimension = test.getDataQualityDimension();
    if (dimension != null) {
      // Include.ALL rather than NON_DELETED: setFields resolves the dimension of an existing test
      // case with ALL, so a soft-deleted dimension comes back on the entity and re-resolving it
      // strictly here would make that test case permanently un-updatable — nothing ever flips the
      // relationship row to deleted, so there would be no way out of the state.
      // Explicitly supplied, so it is the test case's own dimension: inherited stays unset and the
      // relationship is left alone when the test definition is later reclassified.
      test.setDataQualityDimension(
          Entity.getEntityReference(dimension.withType(Entity.DATA_QUALITY_DIMENSION), ALL)
              .withInherited(null));
      return;
    }
    String defaultDimension = testDefinition.getDataQualityDimension();
    // NoDimension is the "unset" marker and has no dimension entity seeded for it, so it means the
    // test case has no dimension rather than a reference to resolve.
    if (defaultDimension == null
        || DataQualityDimensionRepository.NO_DIMENSION.equals(defaultDimension)) {
      test.setDataQualityDimension(null);
      return;
    }
    // A dimension is a label: one that has since been deleted must not make the test type
    // uncreatable, so a default that no longer resolves degrades to no dimension at all.
    try {
      // Marked inherited so that reclassifying the test definition later moves this test case with
      // it, while a dimension the user picked themselves stays put. The marker is persisted on the
      // relationship row by storeRelationships.
      test.setDataQualityDimension(
          Entity.getEntityReferenceByName(Entity.DATA_QUALITY_DIMENSION, defaultDimension, ALL)
              .withInherited(true));
    } catch (EntityNotFoundException e) {
      LOG.warn(
          "Test definition [{}] is classified under data quality dimension [{}], which no longer "
              + "exists. Test case [{}] is created without a dimension.",
          testDefinition.getName(),
          defaultDimension,
          test.getName());
      test.setDataQualityDimension(null);
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    // The dimension is stored as a relationship only, so renaming, recolouring or deleting a
    // dimension is reflected on every test case that uses it without rewriting them.
    return List.of(
        "testSuite",
        "testSuites",
        "testDefinition",
        "testCaseResult",
        DATA_QUALITY_DIMENSION_FIELD,
        INCIDENTS_FIELD);
  }

  @Override
  public void storeEntity(TestCase test, boolean update) {
    store(test, update);
  }

  @Override
  public void storeEntities(List<TestCase> testCases) {
    storeMany(testCases);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<TestCase> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(TestCase::getId).toList();
    deleteToMany(ids, Entity.TEST_CASE, Relationship.CONTAINS, Entity.TEST_SUITE);
    deleteToMany(ids, Entity.TEST_CASE, Relationship.CONTAINS, Entity.TEST_DEFINITION);
    deleteToMany(ids, Entity.TEST_CASE, Relationship.RELATED_TO, Entity.DATA_QUALITY_DIMENSION);
  }

  @Override
  public void storeRelationships(TestCase test) {
    EntityLink entityLink = EntityLink.parse(test.getEntityLink());
    EntityUtil.validateEntityLink(entityLink);
    // Add relationship from testSuite to test
    addRelationship(
        test.getTestSuite().getId(), test.getId(), TEST_SUITE, TEST_CASE, Relationship.CONTAINS);
    // Add relationship from test definition to test
    addRelationship(
        test.getTestDefinition().getId(),
        test.getId(),
        TEST_DEFINITION,
        TEST_CASE,
        Relationship.CONTAINS);
    // RELATED_TO rather than CONTAINS: a dimension does not own its test cases, so deleting one
    // must not be blocked by (or cascade into) the test cases that reference it.
    if (test.getDataQualityDimension() != null) {
      addRelationship(
          test.getDataQualityDimension().getId(),
          test.getId(),
          Entity.DATA_QUALITY_DIMENSION,
          TEST_CASE,
          Relationship.RELATED_TO,
          inheritedMarker(test.getDataQualityDimension()),
          false);
    }
  }

  /**
   * Relationship payload marking a dimension the test case took from its test definition rather
   * than one the user chose. {@link TestDefinitionRepository} reclassifies only the marked rows, so
   * a dimension set on the test case itself survives a reclassification of its test definition.
   */
  static String inheritedMarker(EntityReference dimension) {
    return Boolean.TRUE.equals(dimension.getInherited()) ? INHERITED_DIMENSION_JSON : null;
  }

  public static final String INHERITED_DIMENSION_JSON = "{\"inherited\":true}";

  @Override
  protected void postDelete(TestCase testCase, boolean hardDelete) {
    super.postDelete(testCase, hardDelete);
    updateTestSuite(testCase);
  }

  @Override
  protected void postCreate(TestCase testCase) {
    super.postCreate(testCase);
    updateTestSuite(testCase);
  }

  @Override
  public void clearParentCache() {
    super.clearParentCache();
    linkedTablesCache.remove();
  }

  private void updateTestSuite(TestCase testCase) {
    if (testCase.getTestSuite() != null) {
      try {
        var testSuiteRepository =
            (TestSuiteRepository) Entity.getEntityRepository(Entity.TEST_SUITE);
        TestSuite testSuite = Entity.getEntity(testCase.getTestSuite(), "*", ALL);
        var original = TestSuiteRepository.copyTestSuite(testSuite);
        testSuiteRepository.postUpdate(original, testSuite);
      } catch (EntityNotFoundException ignored) {
        // TestSuite already deleted as part of the same cascade — nothing to update.
      }
    }
  }

  private void updateLogicalTestSuite(LogicalSuiteRelationshipChange relationshipChange) {
    if (relationshipChange.isEmpty()) {
      return;
    }
    var cachedReadBundle = CacheBundle.getCachedReadBundle();
    if (cachedReadBundle != null) {
      cachedReadBundle.invalidate(TEST_SUITE, relationshipChange.testSuiteId());
    }
    TestSuite testSuite = Entity.getEntity(TEST_SUITE, relationshipChange.testSuiteId(), "*", ALL);
    FieldChange testsChange =
        new FieldChange().withName("tests").withNewValue(listOrEmpty(testSuite.getTests()));
    ChangeDescription changeDescription =
        new ChangeDescription()
            .withPreviousVersion(testSuite.getVersion())
            .withFieldsUpdated(List.of(testsChange));
    testSuite.setChangeDescription(changeDescription);
    testSuite.setIncrementalChangeDescription(changeDescription);
    EntityLifecycleEventDispatcher.getInstance()
        .onEntitiesUpdated(
            List.of(testSuite),
            null,
            null,
            new EntityUpdateContext(
                Map.of(testSuite.getId(), relationshipChange.relationshipRevision())));
    RdfUpdater.updateEntity(testSuite);
  }

  @Override
  protected Runnable preparePostDeleteCleanup(List<TestCase> testCases) {
    final List<String> testCaseFQNs = fullyQualifiedNames(testCases);
    return () -> deleteAllTestCaseResults(testCaseFQNs);
  }

  private static List<String> fullyQualifiedNames(List<TestCase> testCases) {
    return testCases.stream()
        .map(TestCase::getFullyQualifiedName)
        .filter(Objects::nonNull)
        .toList();
  }

  /**
   * Deletes the incidents here because this hook runs in the transaction that deletes the test
   * cases, single or cascade, while their links still exist, so no incident is left without its
   * test case (ADR:2026-12-23-a-test-case-and-its-incidents-are-deleted-in-one-transaction). A
   * retry runs it again, so the search cleanup waits for the commit.
   */
  @Override
  protected void lockRowsForDelete(List<TestCase> testCases) {
    super.lockRowsForDelete(testCases);
    deleteIncidents(testCases);
  }

  private void deleteIncidents(List<TestCase> testCases) {
    final List<String> testCaseFQNs = fullyQualifiedNames(testCases);
    final var statusDAO = daoCollection.testCaseResolutionStatusTimeSeriesDao();
    // Parent links retain stable ownership after a test moves; the summary's latestRecordId
    // still links pruned incidents whose audit rows have already expired.
    final Set<UUID> childIds = new HashSet<>(resolutionStatusChildren(testCases));
    final Set<String> incidentIds =
        new HashSet<>(
            EntityDAO.queryInChunks(
                testCases.stream().map(testCase -> testCase.getId().toString()).toList(),
                statusDAO::listIncidentIdsForTestCaseIds));
    // Legacy rows without parent links fall back to the FQN, unless a surviving owner claims them.
    if (!testCaseFQNs.isEmpty()) {
      childIds.addAll(EntityDAO.queryInChunks(testCaseFQNs, statusDAO::listStatusIdsForTestCases));
      incidentIds.addAll(
          EntityDAO.queryInChunks(testCaseFQNs, statusDAO::listIncidentIdsForTestCases));
    }
    // Historical links can identify older incidents that no longer have the test's current FQN.
    if (!childIds.isEmpty()) {
      incidentIds.addAll(
          EntityDAO.queryInChunks(
              childIds.stream().map(UUID::toString).toList(),
              statusDAO::listIncidentIdsForStatusRecords));
    }
    final Set<UUID> removedIds = new HashSet<>();
    deleteIncidentHistory(
        daoCollection, List.copyOf(childIds), List.copyOf(incidentIds), removedIds::addAll);
    if (!removedIds.isEmpty()) {
      final Set<UUID> removedSnapshot = Set.copyOf(removedIds);
      PostCommitActionQueue.runOrDefer(() -> scheduleIncidentSearchCleanup(removedSnapshot));
    }
  }

  private List<UUID> resolutionStatusChildren(List<TestCase> testCases) {
    final List<String> ids =
        testCases.stream().map(testCase -> testCase.getId().toString()).toList();
    return daoCollection
        .relationshipDAO()
        .findToBatchAllTypes(ids, List.of(Relationship.PARENT_OF.ordinal()), ALL)
        .stream()
        .filter(child -> Entity.TEST_CASE.equals(child.getFromEntity()))
        .filter(child -> Entity.TEST_CASE_RESOLUTION_STATUS.equals(child.getToEntity()))
        .map(child -> UUID.fromString(child.getToId()))
        .distinct()
        .toList();
  }

  private void scheduleIncidentSearchCleanup(Set<UUID> removedIds) {
    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.TEST_CASE_CLEANUP,
            "resolution-status:" + removedIds.iterator().next(),
            () -> {
              for (UUID id : removedIds) {
                searchRepository.deleteTimeSeriesEntityById(
                    new TestCaseResolutionStatus().withId(id));
              }
            });
  }

  static void deleteIncidentHistory(
      CollectionDAO collection,
      List<UUID> childIds,
      List<String> incidentIds,
      Consumer<Set<UUID>> onBatchDeleted) {
    for (List<String> batch : Lists.partition(incidentIds, BULK_MATCH_WRITE_BATCH_SIZE)) {
      Set<UUID> removed =
          collection.inTransaction(
              transaction -> {
                var statusDAO = transaction.testCaseResolutionStatusTimeSeriesDao();
                Set<UUID> statusIds = new HashSet<>(statusDAO.listStatusIdsForIncidents(batch));
                transaction
                    .relationshipDAO()
                    .batchDeleteRelationships(
                        List.copyOf(statusIds), Entity.TEST_CASE_RESOLUTION_STATUS);
                statusDAO.deleteIncidentsByStateIds(batch);
                return Set.copyOf(statusIds);
              });
      onBatchDeleted.accept(removed);
    }
    // Captured links may outlive pruned audit rows, and legacy records may have no incident ID.
    for (List<UUID> batch : Lists.partition(childIds, BULK_MATCH_WRITE_BATCH_SIZE)) {
      collection.inTransaction(
          transaction -> {
            transaction
                .relationshipDAO()
                .batchDeleteRelationships(batch, Entity.TEST_CASE_RESOLUTION_STATUS);
            transaction
                .testCaseResolutionStatusTimeSeriesDao()
                .deleteStatusRecordsWithoutIncident(batch.stream().map(UUID::toString).toList());
            return null;
          });
      onBatchDeleted.accept(Set.copyOf(batch));
    }
  }

  private void deleteAllTestCaseResults(List<String> testCaseFQNs) {
    if (testCaseFQNs.isEmpty()) {
      return;
    }
    TestCaseResultRepository testCaseResultRepository =
        (TestCaseResultRepository) Entity.getEntityTimeSeriesRepository(TEST_CASE_RESULT);
    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.TEST_CASE_CLEANUP,
            "test-results:" + testCaseFQNs.size(),
            () -> {
              try {
                testCaseResultRepository.deleteAllTestCaseResults(testCaseFQNs);
              } catch (RuntimeException e) {
                LOG.error(
                    "Error deleting test case results for {} test cases", testCaseFQNs.size(), e);
              }
            });
  }

  /**
   * Of {@code entityFqns}, the ones with at least one test case whose latest result failed. A
   * column-level test counts toward its table. Reads the status stored on the test case search
   * document, the same one the asset's own data quality views show, in one query per batch.
   */
  public Set<String> getEntitiesWithFailingTests(List<String> entityFqns, Include include)
      throws IOException {
    Set<String> failing = new HashSet<>();
    for (List<String> batch : Lists.partition(entityFqns, FAILING_ENTITY_BATCH_SIZE)) {
      JsonObject aggregations =
          searchRepository.aggregate(
              failingTestsQuery(batch),
              TEST_CASE,
              failingTestsAggregation(batch),
              new SearchListFilter(include));
      failing.addAll(entitiesWithFailures(batch, aggregations));
    }
    return failing;
  }

  static String failingTestsQuery(List<String> entityFqns) {
    return JsonUtils.pojoToJson(
        Map.of(
            "bool",
            Map.of(
                "filter",
                List.of(
                    Map.of("terms", Map.of(ORIGIN_ENTITY_FQN_FIELD, entityFqns)),
                    Map.of(
                        "term",
                        Map.of(TEST_CASE_STATUS_SEARCH_FIELD, TestCaseStatus.Failed.value()))))));
  }

  /** One filter per entity, named by position: search rejects some FQN characters in names. */
  static SearchAggregation failingTestsAggregation(List<String> entityFqns) {
    SearchAggregationNode root = new SearchAggregationNode("root", "root", null);
    for (int i = 0; i < entityFqns.size(); i++) {
      root.addChild(
          SearchAggregation.filter(
              FAILING_ENTITY_FILTER_PREFIX + i,
              JsonUtils.pojoToJson(
                  Map.of("term", Map.of(ORIGIN_ENTITY_FQN_FIELD, entityFqns.get(i))))));
    }
    return SearchAggregation.fromTree(root);
  }

  static Set<String> entitiesWithFailures(List<String> entityFqns, JsonObject aggregations) {
    Set<String> failing = new HashSet<>();
    for (int i = 0; i < entityFqns.size(); i++) {
      String key = "filter#" + FAILING_ENTITY_FILTER_PREFIX + i;
      JsonObject bucket = aggregations == null ? null : aggregations.getJsonObject(key);
      // A missing bucket means the response shape is not the one asked for; reading it as "no
      // failure" would hide failures again, so fail loudly instead.
      if (bucket == null) {
        throw new IllegalStateException(
            "Search response has no aggregation " + key + " for entity " + entityFqns.get(i));
      }
      if (bucket.getJsonNumber("doc_count").longValue() > 0) {
        failing.add(entityFqns.get(i));
      }
    }
    return failing;
  }

  @SneakyThrows
  private TestCaseResult getTestCaseResult(TestCase testCase) {
    TestCaseResult testCaseResult = null;
    if (testCase.getTestCaseResult() != null) {
      // we'll return the saved state if it exists otherwise we'll fetch it from the database
      // Should be the case if listing from the search repo. as the test case result
      // is stored with the test case entity (denormalized)
      return testCase.getTestCaseResult();
    }
    SearchListFilter searchListFilter = new SearchListFilter();
    searchListFilter.addQueryParam("testCaseFQN", testCase.getFullyQualifiedName());
    TestCaseResultRepository timeSeriesRepository =
        (TestCaseResultRepository) getEntityTimeSeriesRepository(TEST_CASE_RESULT);
    try {
      testCaseResult =
          timeSeriesRepository.latestFromSearch(Fields.EMPTY_FIELDS, searchListFilter, null);
    } catch (Exception e) {
      LOG.debug(
          "Error fetching test case result from search. Fetching from test case results from database",
          e);
    }
    if (nullOrEmpty(testCaseResult)) {
      testCaseResult =
          timeSeriesRepository.listLastTestCaseResult(testCase.getFullyQualifiedName());
    }
    return testCaseResult;
  }

  /** StateId of the test case's ongoing incident: latest unresolved record, or null if resolved. */
  private UUID getIncidentId(TestCase test) {
    TestCaseResolutionStatusRepository tcrsRepo =
        (TestCaseResolutionStatusRepository)
            Entity.getEntityTimeSeriesRepository(Entity.TEST_CASE_RESOLUTION_STATUS);
    return tcrsRepo.getOngoingIncidentStateId(test.getFullyQualifiedName());
  }

  private TestCaseResolutionStatus getIncidentStatus(TestCase test) {
    TestCaseResolutionStatusRepository tcrsRepo =
        (TestCaseResolutionStatusRepository)
            Entity.getEntityTimeSeriesRepository(Entity.TEST_CASE_RESOLUTION_STATUS);
    return tcrsRepo.getLatestRecord(test.getFullyQualifiedName());
  }

  public int getTestCaseCount(List<UUID> testCaseIds) {
    return daoCollection.testCaseDAO().countOfTestCases(testCaseIds);
  }

  public void isTestSuiteBasic(String testSuiteFqn) {
    if (testSuiteFqn == null) {
      // If the test suite FQN is not provided, we'll assume it's a basic test suite
      return;
    }

    TestSuite testSuite = Entity.getEntityByName(Entity.TEST_SUITE, testSuiteFqn, null, null);
    if (Boolean.FALSE.equals(testSuite.getBasic())) {
      throw new IllegalArgumentException(
          "Test suite "
              + testSuite.getName()
              + " is not basic. Cannot create test cases for non-basic test suites.");
    }
  }

  public RestUtil.PutResponse<TestSuite> addTestCasesToLogicalTestSuite(
      TestSuite testSuite, List<UUID> testCaseIds) {
    AtomicReference<LogicalSuiteRelationshipChange> relationshipChange =
        new AtomicReference<>(LogicalSuiteRelationshipChange.empty());
    flushInOneTransaction(
        () ->
            relationshipChange.set(
                addTestCasesToLogicalTestSuiteFlush(testSuite.getId(), testCaseIds)));

    postLogicalSuiteRelationshipUpdate(relationshipChange.get());
    updateLogicalTestSuite(relationshipChange.get());
    return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, LOGICAL_TEST_CASE_ADDED);
  }

  private LogicalSuiteRelationshipChange addTestCasesToLogicalTestSuiteFlush(
      UUID testSuiteId, List<UUID> testCaseIds) {
    List<EntityReference> originalTestCaseReferences =
        findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE);
    bulkAddToRelationship(testSuiteId, testCaseIds, TEST_SUITE, TEST_CASE, Relationship.CONTAINS);

    List<EntityReference> updatedTestCaseReferences =
        findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE);
    Set<UUID> originalIds =
        originalTestCaseReferences.stream().map(EntityReference::getId).collect(Collectors.toSet());
    List<EntityReference> addedTestCases =
        updatedTestCaseReferences.stream()
            .filter(ref -> !originalIds.contains(ref.getId()))
            .toList();
    return prepareLogicalSuiteRelationshipChange(testSuiteId, addedTestCases);
  }

  public RestUtil.PutResponse<TestSuite> addAllTestCasesToLogicalTestSuite(
      TestSuite testSuite, List<UUID> excludedTestCaseIds) {
    AtomicReference<LogicalSuiteRelationshipChange> relationshipChange =
        new AtomicReference<>(LogicalSuiteRelationshipChange.empty());
    flushInOneTransaction(
        () ->
            relationshipChange.set(
                addAllTestCasesToLogicalTestSuiteFlush(testSuite.getId(), excludedTestCaseIds)));

    postLogicalSuiteRelationshipUpdatesInBatches(relationshipChange.get());
    updateLogicalTestSuite(relationshipChange.get());
    return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, LOGICAL_TEST_CASE_ADDED);
  }

  private void postLogicalSuiteRelationshipUpdatesInBatches(
      LogicalSuiteRelationshipChange relationshipChange) {
    for (List<EntityReference> batch :
        Lists.partition(
            relationshipChange.testCaseReferences(), LOGICAL_SUITE_POST_UPDATE_BATCH_SIZE)) {
      Map<UUID, Long> batchRevisions = new HashMap<>();
      for (EntityReference testCase : batch) {
        batchRevisions.put(
            testCase.getId(), relationshipChange.testCaseRevisions().get(testCase.getId()));
      }
      postLogicalSuiteRelationshipUpdate(List.copyOf(batch), batchRevisions);
    }
  }

  private LogicalSuiteRelationshipChange addAllTestCasesToLogicalTestSuiteFlush(
      UUID testSuiteId, List<UUID> excludedTestCaseIds) {
    List<EntityReference> originalTestCaseReferences =
        findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE);

    String tableName = daoCollection.testCaseDAO().getTableName();
    if (nullOrEmpty(excludedTestCaseIds)) {
      daoCollection
          .relationshipDAO()
          .bulkInsertAllToRelationship(
              testSuiteId, TEST_SUITE, TEST_CASE, Relationship.CONTAINS.ordinal(), tableName);
    } else {
      daoCollection
          .relationshipDAO()
          .bulkInsertAllToRelationshipWithExclusions(
              excludedTestCaseIds.stream().map(UUID::toString).toList(),
              testSuiteId,
              TEST_SUITE,
              TEST_CASE,
              Relationship.CONTAINS.ordinal(),
              tableName);
    }

    List<EntityReference> updatedTestCaseReferences =
        findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE);

    Set<UUID> originalIds =
        originalTestCaseReferences.stream().map(EntityReference::getId).collect(Collectors.toSet());
    List<EntityReference> addedTestCases =
        updatedTestCaseReferences.stream()
            .filter(ref -> !originalIds.contains(ref.getId()))
            .toList();
    return prepareLogicalSuiteRelationshipChange(testSuiteId, addedTestCases);
  }

  private static final int BULK_MATCH_SEARCH_BATCH_SIZE = 1000;
  // Cap each relationship write + post-update so a large filtered selection cannot exceed DB
  // statement/bind limits or transaction memory (the unfiltered "all" path batches similarly).
  private static final int BULK_MATCH_WRITE_BATCH_SIZE = 500;
  private static final int LOGICAL_SUITE_POST_UPDATE_BATCH_SIZE = 100;

  /**
   * Add every test case matching the given search/filter (as shown in the UI) to the bundle suite,
   * minus excludeIds. Enumerates all matches via search_after so the count is not capped by the
   * search engine's max_result_window, and writes them in bounded batches.
   */
  public RestUtil.PutResponse<TestSuite> addMatchingTestCasesToLogicalTestSuite(
      TestSuite testSuite, String searchFilter, String query, List<UUID> excludeIds) {
    List<UUID> matchingIds =
        resolveMatchingTestCaseIds(searchFilter, query, excludeIds, Integer.MAX_VALUE);
    if (matchingIds.isEmpty()) {
      return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, ENTITY_NO_CHANGE);
    }
    AtomicReference<LogicalSuiteRelationshipChange> relationshipChange =
        new AtomicReference<>(LogicalSuiteRelationshipChange.empty());
    flushInOneTransaction(
        () ->
            relationshipChange.set(
                addMatchingTestCasesToLogicalTestSuiteFlush(testSuite.getId(), matchingIds)));

    postLogicalSuiteRelationshipUpdatesInBatches(relationshipChange.get());
    updateLogicalTestSuite(relationshipChange.get());
    return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, LOGICAL_TEST_CASE_ADDED);
  }

  private LogicalSuiteRelationshipChange addMatchingTestCasesToLogicalTestSuiteFlush(
      UUID testSuiteId, List<UUID> matchingIds) {
    List<EntityReference> originalTestCaseReferences =
        findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE);
    for (List<UUID> batch : Lists.partition(matchingIds, BULK_MATCH_WRITE_BATCH_SIZE)) {
      bulkAddToRelationship(testSuiteId, batch, TEST_SUITE, TEST_CASE, Relationship.CONTAINS);
    }

    List<EntityReference> updatedTestCaseReferences =
        findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE);
    Set<UUID> originalIds =
        originalTestCaseReferences.stream().map(EntityReference::getId).collect(Collectors.toSet());
    List<EntityReference> addedTestCases =
        updatedTestCaseReferences.stream()
            .filter(ref -> !originalIds.contains(ref.getId()))
            .toList();
    return prepareLogicalSuiteRelationshipChange(testSuiteId, addedTestCases);
  }

  private List<UUID> resolveMatchingTestCaseIds(
      String searchFilter, String query, List<UUID> excludeIds, int maxMatches) {
    Set<String> excluded = excludeIds.stream().map(UUID::toString).collect(Collectors.toSet());
    SearchRepository searchRepository = Entity.getSearchRepository();
    // Sort on the keyword subfield (fullyQualifiedName is analyzed text): a unique, stable key
    // for search_after paging, matching how the search layer sorts FQN elsewhere.
    SearchSortFilter sortFilter =
        new SearchSortFilter("fullyQualifiedName.keyword", "asc", null, null);
    List<UUID> matchingIds = new ArrayList<>();
    Object[] searchAfter = null;
    while (true) {
      SearchResultListMapper page =
          fetchTestCaseIdPage(searchRepository, query, searchFilter, sortFilter, searchAfter);
      List<Map<String, Object>> hits = page.getResults();
      if (nullOrEmpty(hits)) {
        break;
      }
      collectTestCaseIds(hits, excluded, matchingIds);
      searchAfter = page.getLastDocumentsInBatch();
      if (matchingIds.size() >= maxMatches
          || hits.size() < BULK_MATCH_SEARCH_BATCH_SIZE
          || searchAfter == null
          || searchAfter.length == 0) {
        break;
      }
    }
    return matchingIds.size() > maxMatches ? matchingIds.subList(0, maxMatches) : matchingIds;
  }

  private SearchResultListMapper fetchTestCaseIdPage(
      SearchRepository searchRepository,
      String query,
      String searchFilter,
      SearchSortFilter sortFilter,
      Object[] searchAfter) {
    try {
      return searchRepository.listWithDeepPagination(
          TEST_CASE,
          query,
          searchFilter,
          new String[] {"id"},
          sortFilter,
          BULK_MATCH_SEARCH_BATCH_SIZE,
          searchAfter);
    } catch (IOException e) {
      throw new UnhandledServerException("Failed to resolve matching test cases for bulk add", e);
    }
  }

  private void collectTestCaseIds(
      List<Map<String, Object>> hits, Set<String> excluded, List<UUID> matchingIds) {
    for (Map<String, Object> hit : hits) {
      Object id = hit.get("id");
      if (id != null && !excluded.contains(id.toString())) {
        matchingIds.add(UUID.fromString(id.toString()));
      }
    }
  }

  public RestUtil.DeleteResponse<TestCase> deleteTestCaseFromLogicalTestSuite(
      UUID testSuiteId, UUID testCaseId) {
    TestCase testCase = Entity.getEntity(Entity.TEST_CASE, testCaseId, null, null);
    AtomicReference<LogicalSuiteRelationshipChange> relationshipChange =
        new AtomicReference<>(LogicalSuiteRelationshipChange.empty());
    flushInOneTransaction(
        () -> {
          deleteRelationship(testSuiteId, TEST_SUITE, testCaseId, TEST_CASE, Relationship.CONTAINS);
          relationshipChange.set(
              prepareLogicalSuiteRelationshipChange(
                  testSuiteId, List.of(testCase.getEntityReference())));
        });

    TestCase updatedTestCase =
        postLogicalSuiteRelationshipUpdate(relationshipChange.get()).getFirst();
    updateLogicalTestSuite(relationshipChange.get());
    testCase.setTestSuite(updatedTestCase.getTestSuite());
    testCase.setTestSuites(updatedTestCase.getTestSuites());
    return new RestUtil.DeleteResponse<>(testCase, ENTITY_DELETED);
  }

  public RestUtil.DeleteResponse<TestSuite> deleteTestCasesFromLogicalTestSuite(
      TestSuite testSuite, List<UUID> testCaseIds) {
    AtomicReference<LogicalSuiteRelationshipChange> relationshipChange =
        new AtomicReference<>(LogicalSuiteRelationshipChange.empty());
    flushInOneTransaction(
        () ->
            relationshipChange.set(
                deleteTestCasesFromLogicalTestSuiteFlush(testSuite.getId(), testCaseIds)));

    postLogicalSuiteRelationshipUpdate(relationshipChange.get());
    updateLogicalTestSuite(relationshipChange.get());
    return new RestUtil.DeleteResponse<>(testSuite, ENTITY_DELETED);
  }

  /**
   * The ids among {@code testCaseIds} that the logical test suite currently contains, in suite
   * order and without duplicates. Callers use this to narrow a bulk request down to the
   * memberships that are actually going to change before they authorize it.
   */
  public List<UUID> getLogicalTestSuiteMemberIds(UUID testSuiteId, List<UUID> testCaseIds) {
    if (nullOrEmpty(testCaseIds)) {
      return List.of();
    }
    return logicalTestSuiteMembers(testSuiteId, testCaseIds).stream()
        .map(EntityReference::getId)
        .toList();
  }

  private List<EntityReference> logicalTestSuiteMembers(UUID testSuiteId, List<UUID> testCaseIds) {
    Set<UUID> requestedIds = new HashSet<>(testCaseIds);
    return findTo(testSuiteId, TEST_SUITE, Relationship.CONTAINS, TEST_CASE).stream()
        .filter(ref -> requestedIds.contains(ref.getId()))
        .toList();
  }

  private LogicalSuiteRelationshipChange deleteTestCasesFromLogicalTestSuiteFlush(
      UUID testSuiteId, List<UUID> testCaseIds) {
    // Only the test cases the suite actually contains are removed, so that the relationship change
    // published afterwards describes what really changed
    List<EntityReference> removedTestCaseReferences =
        logicalTestSuiteMembers(testSuiteId, testCaseIds);
    if (removedTestCaseReferences.isEmpty()) {
      return LogicalSuiteRelationshipChange.empty();
    }

    // Removed one by one, as the single test case removal does, so that the RDF store and the
    // caches on both sides of every relationship are kept in step
    removedTestCaseReferences.forEach(
        ref ->
            deleteRelationship(
                testSuiteId, TEST_SUITE, ref.getId(), TEST_CASE, Relationship.CONTAINS));
    return prepareLogicalSuiteRelationshipChange(testSuiteId, removedTestCaseReferences);
  }

  private List<TestCase> getLogicalSuiteUpdatedTestCase(List<EntityReference> testCaseReferences) {
    List<TestCase> testCases = Entity.getEntities(testCaseReferences, "*", Include.ALL);
    testCases.forEach(
        tc -> {
          FieldChange relationshipChange =
              new FieldChange()
                  .withName(FIELD_TEST_SUITES)
                  .withNewValue(listOrEmpty(tc.getTestSuites()));
          ChangeDescription changeDescription =
              new ChangeDescription()
                  .withPreviousVersion(tc.getVersion())
                  .withFieldsUpdated(List.of(relationshipChange));
          tc.setChangeDescription(changeDescription);
          tc.setIncrementalChangeDescription(changeDescription);
        });
    return testCases;
  }

  private LogicalSuiteRelationshipChange prepareLogicalSuiteRelationshipChange(
      UUID testSuiteId, List<EntityReference> testCaseReferences) {
    if (nullOrEmpty(testCaseReferences)) {
      return LogicalSuiteRelationshipChange.empty();
    }

    List<UUID> testCaseIds =
        testCaseReferences.stream().map(EntityReference::getId).distinct().sorted().toList();
    daoCollection
        .entityExtensionDAO()
        .incrementRevisions(
            testCaseIds, TEST_SUITES_REVISION_EXTENSION, TEST_SUITES_REVISION_SCHEMA);
    daoCollection
        .entityExtensionDAO()
        .incrementRevisions(
            List.of(testSuiteId),
            TestSuiteRepository.TESTS_REVISION_EXTENSION,
            TestSuiteRepository.getTestsRevisionSchema());
    Map<UUID, Long> testCaseRevisions =
        getTestSuiteRelationshipRevisions(daoCollection, testCaseIds);
    if (testCaseRevisions.size() != testCaseIds.size()) {
      throw new IllegalStateException(
          String.format(
              "Read back %d of %d test suite relationship revisions for test suite '%s'",
              testCaseRevisions.size(), testCaseIds.size(), testSuiteId));
    }
    Long relationshipRevision =
        TestSuiteRepository.getTestsRelationshipRevisions(daoCollection, List.of(testSuiteId))
            .get(testSuiteId);
    if (relationshipRevision == null) {
      throw new IllegalStateException(
          String.format("Read back no tests revision for test suite '%s'", testSuiteId));
    }

    return new LogicalSuiteRelationshipChange(
        testSuiteId, testCaseReferences, testCaseRevisions, relationshipRevision);
  }

  public static Map<UUID, Long> getTestSuiteRelationshipRevisions(List<UUID> testCaseIds) {
    return getTestSuiteRelationshipRevisions(Entity.getCollectionDAO(), testCaseIds);
  }

  /**
   * Reads the revisions through the caller's own DAO, so a caller that has just written them reads
   * them back over the same connection and therefore inside the same transaction.
   *
   * <p>The no-DAO overload resolves {@link Entity#getCollectionDAO()}, which is a mutable global that
   * the application and the integration-test bootstrap each set to an on-demand DAO over their own
   * {@link org.jdbi.v3.core.Jdbi}. A repository captures {@code daoCollection} once at construction,
   * so the two can name different instances — and then a write made on one connection is read back on
   * another. MySQL pins a REPEATABLE READ snapshot at the transaction's first read and so cannot see
   * the other connection's later commit at all, which surfaced as this method reporting rows it had
   * just written as missing. Postgres re-snapshots per statement and hid the same bug.
   */
  public static Map<UUID, Long> getTestSuiteRelationshipRevisions(
      CollectionDAO collectionDAO, List<UUID> testCaseIds) {
    if (nullOrEmpty(testCaseIds)) {
      return Map.of();
    }
    if (collectionDAO == null || collectionDAO.entityExtensionDAO() == null) {
      return Map.of();
    }
    Map<UUID, Long> revisions = new HashMap<>();
    for (CollectionDAO.ExtensionRecordWithId record :
        collectionDAO
            .entityExtensionDAO()
            .getExtensionBatch(
                testCaseIds.stream().map(UUID::toString).toList(),
                TEST_SUITES_REVISION_EXTENSION)) {
      TestSuiteRelationshipRevision revision =
          JsonUtils.readValue(record.extensionJson(), TestSuiteRelationshipRevision.class);
      revisions.put(record.id(), revision.revision());
    }
    return revisions;
  }

  /**
   * Publishes logical-suite relationship changes from committed database state. Relationship rows
   * do not modify the stored {@link TestCase} JSON, so publication invalidates the hydrated read
   * bundle and reloads the replacement snapshot after the transaction that advances durable
   * revisions for every affected test case and the logical suite. Higher revisions therefore reload
   * after every lower revision's relationship commit. Search applies snapshots whose revision is not
   * older than the indexed one, while ordinary TestCase and logical TestSuite writes preserve these
   * revision-owned fields, so publications may run concurrently across service nodes without
   * allowing a late request to overwrite newer relationship state.
   */
  private List<TestCase> postLogicalSuiteRelationshipUpdate(
      LogicalSuiteRelationshipChange relationshipChange) {
    return postLogicalSuiteRelationshipUpdate(
        relationshipChange.testCaseReferences(), relationshipChange.testCaseRevisions());
  }

  private List<TestCase> postLogicalSuiteRelationshipUpdate(
      List<EntityReference> testCaseReferences, Map<UUID, Long> testCaseRevisions) {
    if (testCaseReferences.isEmpty()) {
      return List.of();
    }

    var cachedReadBundle = CacheBundle.getCachedReadBundle();
    if (cachedReadBundle != null) {
      testCaseReferences.forEach(
          reference -> cachedReadBundle.invalidate(entityType, reference.getId()));
    }
    List<TestCase> updatedTestCases = getLogicalSuiteUpdatedTestCase(testCaseReferences);
    EntityLifecycleEventDispatcher.getInstance()
        .onEntitiesUpdated(
            updatedTestCases, null, null, new EntityUpdateContext(testCaseRevisions));
    updatedTestCases.forEach(RdfUpdater::updateEntity);
    return updatedTestCases;
  }

  private record TestSuiteRelationshipRevision(long revision) {}

  private record LogicalSuiteRelationshipChange(
      UUID testSuiteId,
      List<EntityReference> testCaseReferences,
      Map<UUID, Long> testCaseRevisions,
      long relationshipRevision) {
    private LogicalSuiteRelationshipChange {
      testCaseReferences = List.copyOf(testCaseReferences);
      testCaseRevisions = Map.copyOf(testCaseRevisions);
    }

    private boolean isEmpty() {
      return testSuiteId == null;
    }

    private static LogicalSuiteRelationshipChange empty() {
      return new LogicalSuiteRelationshipChange(null, List.of(), Map.of(), 0L);
    }
  }

  @Override
  public EntityRepository<TestCase>.EntityUpdater getUpdater(
      TestCase original, TestCase updated, Operation operation, ChangeSource changeSource) {
    return new TestUpdater(original, updated, operation);
  }

  @Transaction
  public TestCase addFailedRowsSample(
      TestCase testCase, TableData tableData, boolean validateColumns) {
    EntityLink entityLink = EntityLink.parse(testCase.getEntityLink());
    Table table = Entity.getEntity(entityLink, FIELD_OWNERS, ALL);
    // Validate all the columns
    if (validateColumns) {
      for (String columnName : tableData.getColumns()) {
        validateColumn(table, columnName, Boolean.FALSE);
      }
    }
    // Make sure each row has number values for all the columns
    for (List<Object> row : tableData.getRows()) {
      if (row.size() != tableData.getColumns().size()) {
        throw new IllegalArgumentException(
            String.format(
                "Number of columns is %d but row has %d sample values",
                tableData.getColumns().size(), row.size()));
      }
    }
    daoCollection
        .entityExtensionDAO()
        .insert(
            testCase.getId(),
            FAILED_ROWS_SAMPLE_EXTENSION,
            "failedRowsSample",
            JsonUtils.pojoToJson(tableData));
    setFieldsInternal(testCase, Fields.EMPTY_FIELDS);
    // deep copy the test case to avoid updating the cached entity
    testCase = JsonUtils.deepCopy(testCase, TestCase.class);
    return testCase.withFailedRowsSample(tableData);
  }

  @Transaction
  public TestCase addInspectionQuery(UriInfo uri, UUID testCaseId, String sql) {
    TestCase original = get(uri, testCaseId, getFields("*"));
    TestCase updated =
        JsonUtils.readValue(JsonUtils.pojoToJson(original), TestCase.class)
            .withInspectionQuery(sql);
    EntityUpdater entityUpdater = getUpdater(original, updated, Operation.PATCH, null);
    entityUpdater.update();
    return updated;
  }

  /**
   * Rewrites what a test generated from a shape check holds, in place, so the test keeps its id and
   * its results. Only the reconcile that keeps such tests in step with their shapes calls it.
   */
  public TestCase updateGenerated(
      UUID testCaseId,
      String entityLink,
      List<TestCaseParameterValue> parameterValues,
      String inspectionQuery,
      TestCaseGeneratedBy generatedBy,
      String user) {
    TestCase original = get(null, testCaseId, getFields("*"));
    TestCase updated =
        JsonUtils.readValue(JsonUtils.pojoToJson(original), TestCase.class)
            .withEntityLink(entityLink)
            .withParameterValues(parameterValues)
            .withInspectionQuery(inspectionQuery)
            .withGeneratedBy(generatedBy)
            .withUpdatedBy(user)
            .withUpdatedAt(System.currentTimeMillis());
    try (GeneratedTestScope.Handle ignored = GeneratedTestScope.enter()) {
      getUpdater(original, updated, Operation.PATCH, null).update();
    }
    return updated;
  }

  @Transaction
  public RestUtil.DeleteResponse<TableData> deleteTestCaseFailedRowsSample(UUID id) {
    daoCollection.entityExtensionDAO().delete(id, FAILED_ROWS_SAMPLE_EXTENSION);
    return new RestUtil.DeleteResponse<>(null, ENTITY_DELETED);
  }

  public class TestUpdater extends EntityUpdater {
    public TestUpdater(TestCase original, TestCase updated, Operation operation) {
      super(original, updated, operation);
    }

    private void updateBasicTestSuite() {
      EntityReference originalSuite = original.getTestSuite();
      EntityReference updatedSuite = updated.getTestSuite();
      if (!recordChange(
          TEST_SUITE_FIELD, originalSuite, updatedSuite, true, entityReferenceMatch)) {
        return;
      }
      // Logical suites use CONTAINS too; replace only the previous basic-suite relationship.
      if (originalSuite != null) {
        deleteRelationship(
            originalSuite.getId(), TEST_SUITE, updated.getId(), TEST_CASE, Relationship.CONTAINS);
      }
      if (updatedSuite != null) {
        addRelationship(
            updatedSuite.getId(), updated.getId(), TEST_SUITE, TEST_CASE, Relationship.CONTAINS);
      }
    }

    /**
     * Rewrites the dimension relationship by hand rather than through updateFromRelationship: the
     * generic helper cannot carry the inherited marker, and losing it would make a dimension the
     * user picked look inherited and get overwritten the next time its test definition is
     * reclassified.
     */
    private void updateDataQualityDimension() {
      EntityReference originalDimension = original.getDataQualityDimension();
      EntityReference updatedDimension = updated.getDataQualityDimension();
      recordChange("dataQualityDimension", originalDimension, updatedDimension, true);

      if (originalDimension != null) {
        deleteRelationship(
            originalDimension.getId(),
            Entity.DATA_QUALITY_DIMENSION,
            original.getId(),
            TEST_CASE,
            Relationship.RELATED_TO);
      }
      if (updatedDimension != null) {
        addRelationship(
            updatedDimension.getId(),
            original.getId(),
            Entity.DATA_QUALITY_DIMENSION,
            TEST_CASE,
            Relationship.RELATED_TO,
            inheritedMarker(updatedDimension),
            false);
      }
    }

    private void validateChangedConformance() {
      TestCaseDefinitionConformance.validateUpdate(
          original,
          updated,
          () -> Entity.getEntity(updated.getTestDefinition(), "", ALL),
          () -> Entity.getEntity(EntityLink.parse(updated.getEntityLink()), "columns", ALL));
    }

    @Override
    protected boolean consolidateChanges(TestCase original, TestCase updated, Operation operation) {
      return false;
    }

    // An entityLink patch also changes these relationship-backed fields.
    @Override
    protected boolean shouldCompare(String fieldName) {
      return super.shouldCompare(fieldName)
          || (("entity".equals(fieldName) || TEST_SUITE_FIELD.equals(fieldName))
              && super.shouldCompare(FIELD_ENTITY_LINK));
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      if (operation == Operation.PUT && updated.getGeneratedBy() == null) {
        // A request body cannot carry generatedBy, so a PUT keeps the stored one.
        updated.setGeneratedBy(original.getGeneratedBy());
      }
      GeneratedTestScope.requireUnchanged(original, updated);
      validateChangedConformance();
      compareAndUpdate(
          FIELD_ENTITY_LINK,
          () -> recordChange(FIELD_ENTITY_LINK, original.getEntityLink(), updated.getEntityLink()));
      compareAndUpdate(
          "entity",
          () -> {
            EntityLink origEntityLink = EntityLink.parse(original.getEntityLink());
            EntityReference origTableRef = EntityUtil.validateEntityLink(origEntityLink);

            EntityLink updatedEntityLink = EntityLink.parse(updated.getEntityLink());
            EntityReference updatedTableRef = EntityUtil.validateEntityLink(updatedEntityLink);

            updateFromRelationship(
                "entity",
                updatedTableRef.getType(),
                origTableRef,
                updatedTableRef,
                Relationship.CONTAINS,
                TEST_CASE,
                updated.getId());
          });
      compareAndUpdate(TEST_SUITE_FIELD, this::updateBasicTestSuite);
      compareAndUpdate(
          TEST_DEFINITION,
          () ->
              updateFromRelationship(
                  TEST_DEFINITION,
                  TEST_DEFINITION,
                  original.getTestDefinition(),
                  updated.getTestDefinition(),
                  Relationship.CONTAINS,
                  TEST_CASE,
                  updated.getId()));
      compareAndUpdate(
          "parameterValues",
          () ->
              recordChange(
                  "parameterValues", original.getParameterValues(), updated.getParameterValues()));
      compareAndUpdate(
          "inspectionQuery",
          () ->
              recordChange(
                  "inspectionQuery", original.getInspectionQuery(), updated.getInspectionQuery()));
      compareAndUpdate(
          "generatedBy",
          () -> recordChange("generatedBy", original.getGeneratedBy(), updated.getGeneratedBy()));
      compareAndUpdate(
          "computePassedFailedRowCount",
          () ->
              recordChange(
                  "computePassedFailedRowCount",
                  original.getComputePassedFailedRowCount(),
                  updated.getComputePassedFailedRowCount()));
      compareAndUpdate(
          "autoCloseIncident",
          () ->
              recordChange(
                  "autoCloseIncident",
                  original.getAutoCloseIncident(),
                  updated.getAutoCloseIncident()));
      compareAndUpdate(
          "useDynamicAssertion",
          () ->
              recordChange(
                  "useDynamicAssertion",
                  original.getUseDynamicAssertion(),
                  updated.getUseDynamicAssertion()));
      compareAndUpdate(
          "dimensionColumns",
          () ->
              recordChange(
                  "dimensionColumns",
                  original.getDimensionColumns(),
                  updated.getDimensionColumns()));
      compareAndUpdate(
          "topDimensions",
          () ->
              recordChange(
                  "topDimensions", original.getTopDimensions(), updated.getTopDimensions()));
      compareAndUpdate("dataQualityDimension", this::updateDataQualityDimension);
      compareAndUpdate(
          "testCaseStatus",
          () ->
              recordChange(
                  "testCaseStatus", original.getTestCaseStatus(), updated.getTestCaseStatus()));
      compareAndUpdate(
          "testCaseResult",
          () ->
              recordChange(
                  "testCaseResult", original.getTestCaseResult(), updated.getTestCaseResult()));
    }
  }

  public TableData getSampleData(TestCase testCase, boolean authorizePII) {
    if (authorizePII) {
      // Preserve the linked-table existence check on the unmasked read.
      Entity.getEntity(EntityLink.parse(testCase.getEntityLink()), FIELD_OWNERS, ALL);
    }
    final TableData sampleData =
        JsonUtils.readValue(
            daoCollection
                .entityExtensionDAO()
                .getExtension(testCase.getId(), FAILED_ROWS_SAMPLE_EXTENSION),
            TableData.class);
    if (sampleData == null
        || (!authorizePII && !FailedRowsSamplePolicy.hasValidShape(sampleData))) {
      throw new EntityNotFoundException(
          entityNotFound(FAILED_ROWS_SAMPLE_EXTENSION, testCase.getId()));
    }
    return authorizePII ? sampleData : maskFailedRowsSample(testCase, sampleData);
  }

  private TableData maskFailedRowsSample(TestCase testCase, TableData sample) {
    TableData masked;
    try {
      final TestDefinition definition =
          Entity.getEntity(getTestDefinition(testCase), "", NON_DELETED);
      if (definition == null) {
        masked = FailedRowsSamplePolicy.mask(sample, null);
      } else {
        final String tableFqn = EntityLink.parse(testCase.getEntityLink()).getEntityFQN();
        final Table table = readFailedRowsSource(tableFqn);
        masked =
            TABLE_DIFF_TEST_DEFINITION.equals(definition.getName())
                    && definition.getProvider() == ProviderType.SYSTEM
                ? maskComparisonSample(sample, table, testCase.getParameterValues())
                : FailedRowsSamplePolicy.mask(sample, table);
      }
    } catch (EntityNotFoundException
        | EntityRelationshipNotFoundException
        | IllegalArgumentException failure) {
      LOG.debug("Failed-row source metadata is unavailable for {}", testCase.getId());
      masked = FailedRowsSamplePolicy.mask(sample, null);
    }
    return masked;
  }

  private TableData maskComparisonSample(
      TableData sample, Table table, List<TestCaseParameterValue> parameters) {
    final TableDiffSettings settings = TableDiffSettings.fromParameters(parameters);
    final Table comparison =
        settings.tableFqn() == null ? null : readFailedRowsSource(settings.tableFqn());
    return FailedRowsSamplePolicy.maskComparison(sample, table, comparison, settings);
  }

  private Table readFailedRowsSource(String tableFqn) {
    final Table table = Entity.getEntityByName(TABLE, tableFqn, FIELD_OWNERS, NON_DELETED);
    populateEntityFieldTags(TABLE, table.getColumns(), table.getFullyQualifiedName(), true);
    table.setTags(daoCollection.tagUsageDAO().getTags(table.getFullyQualifiedName()));
    return table;
  }

  private void validateParameterRule(TestCaseParameter parameter, Map<String, Object> values) {
    if (parameter.getValidationRule() != null) {
      TestCaseParameterValidationRule testCaseParameterValidationRule =
          parameter.getValidationRule();
      String parameterFieldToValidateAgainst =
          testCaseParameterValidationRule.getParameterField(); // parameter name to validate against
      Object valueToValidateAgainst =
          values.get(parameterFieldToValidateAgainst); // value to validate against
      Object valueToValidate = values.get(parameter.getName()); // value to validate

      if (valueToValidateAgainst != null && valueToValidate != null) {
        // we only validate if the value to validate are not null
        compareValue(
            valueToValidate.toString(),
            valueToValidateAgainst.toString(),
            testCaseParameterValidationRule.getRule());
      }
    }
  }

  private void compareValue(
      String valueToValidate,
      String valueToValidateAgainst,
      TestCaseParameterValidationRuleType validationRule) {
    Double valueToValidateDouble = parseStringToDouble(valueToValidate);
    Double valueToValidateAgainstDouble = parseStringToDouble(valueToValidateAgainst);
    if (valueToValidateDouble != null && valueToValidateAgainstDouble != null) {
      compareAndValidateParameterRule(
          validationRule, valueToValidateDouble, valueToValidateAgainstDouble);
    } else {
      LOG.warn(
          "One of the 2 values to compare is not a number. Cannot compare values {} and {}. Skipping parameter validation",
          valueToValidate,
          valueToValidateAgainst);
    }
  }

  private Double parseStringToDouble(String value) {
    try {
      return Double.parseDouble(value);
    } catch (NumberFormatException e) {
      LOG.warn("Failed to parse value {} to double", value, e);
      return null;
    }
  }

  private void compareAndValidateParameterRule(
      TestCaseParameterValidationRuleType validationRule,
      Double valueToValidate,
      Double valueToValidateAgainst) {
    String message = "Value %s %s %s";
    switch (validationRule) {
      case GREATER_THAN_OR_EQUALS -> {
        if (valueToValidate < valueToValidateAgainst) {
          throw new IllegalArgumentException(
              String.format(
                  message, valueToValidate, " is not greater than ", valueToValidateAgainst));
        }
      }
      case LESS_THAN_OR_EQUALS -> {
        if (valueToValidate > valueToValidateAgainst) {
          throw new IllegalArgumentException(
              String.format(
                  message, valueToValidate, " is not less than ", valueToValidateAgainst));
        }
      }
      case EQUALS -> {
        // we'll compare the values with a tolerance of 0.0001 as we are dealing with double values
        if (Math.abs(valueToValidate - valueToValidateAgainst) > 0.0001) {
          throw new IllegalArgumentException(
              String.format(message, valueToValidate, " is not equal to ", valueToValidateAgainst));
        }
      }
      case NOT_EQUALS -> {
        // we'll compare the values with a tolerance of 0.0001 as we are dealing with double values
        if ((Math.abs(valueToValidate - valueToValidateAgainst) < 0.0001)) {
          throw new IllegalArgumentException(
              String.format(message, valueToValidate, " is equal to ", valueToValidateAgainst));
        }
      }
    }
  }

  private enum Direction {
    TO,
    FROM
  }

  @Override
  public void postUpdate(TestCase original, TestCase updated) {
    hydrateTestSuiteFieldsForSearch(updated);
    super.postUpdate(original, updated);
  }

  private void hydrateTestSuiteFieldsForSearch(TestCase updated) {
    setFieldsInternal(updated, getFields(TEST_SUITE_FIELD + "," + Entity.FIELD_TEST_SUITES));
  }

  @Override
  public String exportToCsv(String name, String user, boolean recursive) throws IOException {
    return exportToCsv(name, user, recursive, null);
  }

  @Override
  public String exportToCsv(
      String name, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    return exportCsv(getTestCasesForExport(name, recursive), user, callback);
  }

  /**
   * Exports the test cases in scope ({@code name}: a table FQN, a test suite FQN or "*") that match
   * the list filters, one page at a time. Matches are resolved through search, like the filtered
   * bundle-suite add, so the export selects exactly what the filtered list shows; the rows
   * themselves are read from the database. Without filters or a page this is the plain export.
   * ADR:2026-10-12-filtered-test-case-exports-match-through-search
   */
  public String exportToCsv(
      String name,
      String user,
      CsvAsyncJobArgs.TestCaseExportArgs exportArgs,
      CsvExportProgressCallback callback)
      throws IOException {
    return hasExportCriteria(exportArgs)
        ? exportCsv(getFilteredTestCasesForExport(name, exportArgs), user, callback)
        : exportToCsv(name, user, false, callback);
  }

  private String exportCsv(
      List<TestCase> testCases, String user, CsvExportProgressCallback callback)
      throws IOException {
    List<TestCase> visibleTestCases =
        DomainAccessFilter.retainAccessible(testCases, SubjectContext.getSubjectContext(user));
    setOwnTagsForExport(visibleTestCases);
    return new TestCaseCsv(user, null).exportCsv(visibleTestCases, callback);
  }

  /**
   * An import replaces a test case's tags with its row's, so the row must carry them. They are read
   * without the {@code tags} field: that merges in the linked table's and column's tags under their
   * own label type, which a re-import would then store as the test case's own.
   */
  private void setOwnTagsForExport(List<TestCase> testCases) {
    Map<String, List<TagLabel>> ownTags =
        batchFetchTags(testCases.stream().map(TestCase::getFullyQualifiedName).toList());
    testCases.forEach(testCase -> testCase.setTags(ownTags.get(testCase.getFullyQualifiedName())));
  }

  private static boolean hasExportCriteria(CsvAsyncJobArgs.TestCaseExportArgs exportArgs) {
    return exportArgs != null
        && (exportArgs.getTestCaseStatus() != null
            || exportArgs.getTestCaseType() != null
            || exportArgs.getEntityFQN() != null
            || exportArgs.getTags() != null
            || exportArgs.getTier() != null
            || exportArgs.getOwnerIds() != null
            || exportArgs.getQ() != null
            || exportArgs.getTestPlatforms() != null
            || exportArgs.getDataQualityDimension() != null
            || exportArgs.getServiceName() != null
            || exportArgs.getDataProductFqn() != null
            || exportArgs.getStartTimestamp() != null
            || exportArgs.getLimit() != null
            || (exportArgs.getOffset() != null && exportArgs.getOffset() > 0));
  }

  private List<TestCase> getFilteredTestCasesForExport(
      String name, CsvAsyncJobArgs.TestCaseExportArgs exportArgs) {
    SearchListFilter filter =
        new SearchListFilter(Include.NON_DELETED)
            .addQueryParam("testCaseStatus", exportArgs.getTestCaseStatus())
            .addQueryParam("testCaseType", exportArgs.getTestCaseType())
            .addQueryParam("tags", exportArgs.getTags())
            .addQueryParam("tier", exportArgs.getTier())
            .addQueryParam("owners", exportArgs.getOwnerIds())
            .addQueryParam("q", exportArgs.getQ())
            .addQueryParam("testPlatforms", exportArgs.getTestPlatforms())
            .addQueryParam("dataQualityDimension", exportArgs.getDataQualityDimension())
            .addQueryParam("serviceName", exportArgs.getServiceName())
            .addQueryParam("dataProductFqn", exportArgs.getDataProductFqn());
    if (exportArgs.getStartTimestamp() != null) {
      filter
          .addQueryParam("startTimestamp", exportArgs.getStartTimestamp().toString())
          .addQueryParam("endTimestamp", exportArgs.getEndTimestamp().toString());
    }
    addExportScope(name, exportArgs.getEntityFQN(), filter);

    int offset = exportArgs.getOffset() == null ? 0 : exportArgs.getOffset();
    int maxMatches =
        exportArgs.getLimit() == null
            ? Integer.MAX_VALUE
            : (int) Math.min((long) offset + exportArgs.getLimit(), Integer.MAX_VALUE);
    List<UUID> matchingIds =
        resolveMatchingTestCaseIds(
            filter.getCondition(TEST_CASE), exportArgs.getQ(), List.of(), maxMatches);
    if (offset >= matchingIds.size()) {
      return List.of();
    }
    String fields = PLATFORM_WIDE_EXPORT.equals(name) ? PLATFORM_WIDE_EXPORT_FIELDS : EXPORT_FIELDS;
    return findInOrder(
        matchingIds.subList(offset, matchingIds.size()), new Fields(allowedFields, fields));
  }

  /**
   * An {@code entityFQN} filter inside a table export must stay within that table, otherwise it
   * would read test cases the caller was not authorized for. Checked when the export is requested
   * so the async endpoint rejects it up front instead of failing the job.
   */
  public void validateExportScope(String name, String entityFQN) {
    if (entityFQN == null || PLATFORM_WIDE_EXPORT.equals(name)) {
      return;
    }
    Table table = Entity.findEntityByNameOrNull(TABLE, name, Include.NON_DELETED);
    if (table != null && !isWithinTable(entityFQN, table.getFullyQualifiedName())) {
      throw new IllegalArgumentException(
          String.format(
              "entityFQN '%s' is not part of table '%s'",
              entityFQN, table.getFullyQualifiedName()));
    }
  }

  private static boolean isWithinTable(String entityFQN, String tableFqn) {
    return entityFQN.equals(tableFqn) || entityFQN.startsWith(tableFqn + Entity.SEPARATOR);
  }

  private void addExportScope(String name, String entityFQN, SearchListFilter filter) {
    if (entityFQN != null) {
      filter.addQueryParam("entityFQN", entityFQN).addQueryParam("includeAllTests", true);
    }
    if (PLATFORM_WIDE_EXPORT.equals(name)) {
      return;
    }
    Table table = Entity.findEntityByNameOrNull(TABLE, name, Include.NON_DELETED);
    if (table != null) {
      validateExportScope(name, entityFQN);
      filter.addQueryParam("includeAllTests", true);
      if (entityFQN == null) {
        filter.addQueryParam("entityFQN", table.getFullyQualifiedName());
      }
      return;
    }
    TestSuite testSuite = Entity.findEntityByNameOrNull(TEST_SUITE, name, Include.NON_DELETED);
    if (testSuite == null) {
      throw new IllegalArgumentException(String.format(EXPORT_ENTITY_NOT_FOUND, name));
    }
    filter.addQueryParam("testSuiteId", testSuite.getId().toString());
  }

  // find(ids) returns rows in storage order; the page must keep the search order to be stable.
  private List<TestCase> findInOrder(List<UUID> ids, Fields fields) {
    Map<UUID, TestCase> byId =
        find(ids, Include.NON_DELETED).stream()
            .collect(Collectors.toMap(TestCase::getId, testCase -> testCase));
    List<TestCase> testCases = ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    setFieldsInBulk(fields, testCases);
    return testCases;
  }

  @Override
  public CsvImportResult importFromCsv(
      String name, String csv, boolean dryRun, String user, boolean recursive) {
    throw new IllegalArgumentException(
        "TestCase CSV import requires 'targetEntityType' parameter. "
            + "Specify 'table' when importing from a table context, or 'testSuite' when importing from a Bundle Suite Context.");
  }

  @Override
  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      CsvImportProgressCallback callback)
      throws IOException {
    // if we end up here it means we are importing test cases from the obs page
    return new TestCaseCsv(user, null).importTestCases(csv, dryRun);
  }

  @Override
  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      String targetEntityType)
      throws IOException {
    TestSuite targetBundleSuite = resolveTargetBundleSuite(name, targetEntityType, user);
    return new TestCaseCsv(user, targetBundleSuite).importTestCases(csv, dryRun);
  }

  @Override
  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      String targetEntityType,
      CsvImportProgressCallback callback)
      throws IOException {
    TestSuite targetBundleSuite = resolveTargetBundleSuite(name, targetEntityType, user);
    return new TestCaseCsv(user, targetBundleSuite).importTestCases(csv, dryRun);
  }

  /**
   * Resolves the Bundle Suite the imported test cases get attached to, rejecting a suite outside the
   * importing user's domains — attaching test cases to it is a write the domain policy must gate.
   */
  private TestSuite resolveTargetBundleSuite(String name, String targetEntityType, String user) {
    TestSuite targetBundleSuite = null;
    if (TEST_SUITE.equals(targetEntityType)) {
      // Unlike the per-row suite, this one distinguishes 403 (exists, foreign) from 404 (absent).
      // Nothing is written yet, so refusing loudly is the useful behaviour, and the bit it reveals
      // is already available from GET /v1/dataQuality/testSuites/name/{fqn}.
      targetBundleSuite = Entity.getEntityByName(TEST_SUITE, name, FIELD_DOMAINS, Include.ALL);
      SubjectContext subjectContext = SubjectContext.getSubjectContext(user);
      if (!DomainAccessFilter.isAccessible(subjectContext, targetBundleSuite.getDomains())) {
        throw new AuthorizationException(
            String.format(OUT_OF_DOMAIN_MESSAGE, targetBundleSuite.getFullyQualifiedName()));
      }
    }
    return targetBundleSuite;
  }

  private List<TestCase> getTestCasesForExport(String name, boolean recursive) {
    // The name parameter can be:
    // 1. A table FQN - export test cases for that table
    // 2. A test suite FQN - export test cases in that test suite
    // 3. "*" - export all test cases (platform-wide)

    if (PLATFORM_WIDE_EXPORT.equals(name)) {
      // Platform-wide export
      return listAll(new Fields(allowedFields, PLATFORM_WIDE_EXPORT_FIELDS), new ListFilter());
    }

    // Try to determine if name is a table or test suite
    try {
      // Try as table first
      Table table = Entity.getEntityByName(TABLE, name, "", Include.NON_DELETED);
      return getTestCasesForTable(table.getFullyQualifiedName());
    } catch (EntityNotFoundException e) {
      // Not a table, try as test suite
      try {
        TestSuite testSuite = Entity.getEntityByName(TEST_SUITE, name, "", Include.NON_DELETED);
        return getTestCasesForTestSuite(testSuite.getId());
      } catch (EntityNotFoundException ex) {
        throw new IllegalArgumentException(String.format(EXPORT_ENTITY_NOT_FOUND, name));
      }
    }
  }

  private List<TestCase> getTestCasesForTable(String tableFqn) {
    // Get table-level test cases using database filter
    ListFilter filter = new ListFilter(ALL);
    filter.addQueryParam("entityFQN", tableFqn);
    filter.addQueryParam("includeAllTests", "true");
    return new ArrayList<>(listAll(new Fields(allowedFields, EXPORT_FIELDS), filter));
  }

  private List<TestCase> getTestCasesForTestSuite(UUID testSuiteId) {
    ListFilter filter = new ListFilter(Include.NON_DELETED);
    filter.addQueryParam("testSuiteId", testSuiteId.toString());
    return listAll(new Fields(allowedFields, EXPORT_FIELDS), filter);
  }

  public static class TestCaseCsv extends EntityCsv<TestCase> {
    public static final CsvDocumentation DOCUMENTATION = getCsvDocumentation(TEST_CASE, false);
    public static final List<CsvHeader> HEADERS = DOCUMENTATION.getHeaders();
    private final TestSuite targetBundleSuite;
    private boolean hasBatchedIndexUpdates;
    private final List<UUID> importedTestCaseIds = new ArrayList<>();
    private final Map<String, UUID> importedTestSuiteIds = new HashMap<>();
    private final Map<String, TestCase> dryRunTestCases = new HashMap<>();
    private final EntityRepository<EntityInterface<?>> versioningRepo =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(TEST_SUITE);
    private final SubjectContext subjectContext;

    TestCaseCsv(String user, TestSuite targetBundleSuite) {
      super(TEST_CASE, HEADERS, user);
      this.targetBundleSuite = targetBundleSuite;
      this.subjectContext = SubjectContext.getSubjectContext(user);
    }

    private CsvImportResult importTestCases(final String csv, final boolean dryRun)
        throws IOException {
      final CsvImportResult result = importCsv(csv, dryRun);
      if (hasBatchedIndexUpdates) {
        // The Data Quality tab reads search once as soon as the import finishes.
        final SearchRepository search = Entity.getSearchRepository();
        try {
          search.getSearchClient().refreshIndex(search.getIndexOrAliasName(TEST_CASE));
        } catch (IOException | RuntimeException e) {
          LOG.warn(
              "Test case edits were written but may not be visible until the next search refresh",
              e);
        }
      }
      return result;
    }

    private void collectSearchUpdates(final CsvSearchBatch batch) {
      if (pendingSearchIndexUpdates.addAll(batch.close())) {
        hasBatchedIndexUpdates = true;
      }
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> csvRecords) throws IOException {
      // Process each test case record using getNextRecord to increment recordIndex
      CsvSearchBatch searchBatch =
          Boolean.FALSE.equals(importResult.getDryRun()) ? CsvSearchBatch.open(TEST_CASE) : null;
      int writesInBatch = 0;
      try {
        while (recordIndex < csvRecords.size()) {
          // getTagLabels aborts a row by clearing this flag. Reset it per row so one bad row
          // does not drop the tags of every row after it.
          processRecord = true;
          CSVRecord csvRecord = getNextRecord(printer, csvRecords);
          if (csvRecord == null) {
            return; // Error has already been logged by getNextRecord
          }

          try {
            // Parse CSV record
            String name = csvRecord.get(0);
            String displayName = nullOrEmpty(csvRecord.get(1)) ? null : csvRecord.get(1);
            String description = nullOrEmpty(csvRecord.get(2)) ? null : csvRecord.get(2);
            String testDefinitionFqn = csvRecord.get(3);
            String entityFQN = csvRecord.get(4);
            String testSuiteFqn = nullOrEmpty(csvRecord.get(5)) ? null : csvRecord.get(5);
            String parameterValuesStr = nullOrEmpty(csvRecord.get(6)) ? null : csvRecord.get(6);
            String computePassedFailedRowCountStr =
                nullOrEmpty(csvRecord.get(7)) ? null : csvRecord.get(7);
            String useDynamicAssertionStr = nullOrEmpty(csvRecord.get(8)) ? null : csvRecord.get(8);
            String inspectionQuery = nullOrEmpty(csvRecord.get(9)) ? null : csvRecord.get(9);

            // Rows may target any entity, not just the one the endpoint was authorized against, so
            // the domain policy has to be enforced per row before anything is created or updated.
            String entityLink = resolveAccessibleTargetLink(printer, csvRecord, entityFQN);
            if (entityLink == null) {
              continue;
            }

            // Get test definition (hits EntityCsv's bounded per-import lookup cache)
            TestDefinition testDefinition =
                (TestDefinition) getEntityByName(TEST_DEFINITION, testDefinitionFqn);
            if (testDefinition == null) {
              throw EntityNotFoundException.byMessage(
                  CatalogExceptionMessage.entityNotFound(TEST_DEFINITION, testDefinitionFqn));
            }

            // Parse parameter values
            List<TestCaseParameterValue> parameterValues = parseParameterValues(parameterValuesStr);

            // Create test case
            TestCase testCase = new TestCase();
            testCase.withName(name);
            testCase.withDisplayName(displayName);
            testCase.withDescription(description);
            testCase.withTestDefinition(testDefinition.getEntityReference());
            testCase.withEntityLink(entityLink);
            testCase.withParameterValues(parameterValues);

            if (computePassedFailedRowCountStr != null) {
              testCase.withComputePassedFailedRowCount(
                  Boolean.parseBoolean(computePassedFailedRowCountStr));
            }
            if (useDynamicAssertionStr != null) {
              testCase.withUseDynamicAssertion(Boolean.parseBoolean(useDynamicAssertionStr));
            }
            if (inspectionQuery != null) {
              testCase.withInspectionQuery(inspectionQuery);
            }

            // Parse and set tags and glossary terms
            List<TagLabel> tagLabels =
                getTagLabels(
                    printer,
                    csvRecord,
                    List.of(
                        Pair.of(10, TagLabel.TagSource.CLASSIFICATION),
                        Pair.of(11, TagLabel.TagSource.GLOSSARY)));
            if (!processRecord) {
              continue;
            }
            testCase.withTags(tagLabels);

            // Get repository instance first
            TestCaseRepository repository =
                (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);

            // Compute and set FQN manually (same logic as setFullyQualifiedName)
            EntityLink parsedLink = EntityLink.parse(entityLink);
            String testCaseFqn =
                FullyQualifiedName.add(
                    parsedLink.getFullyQualifiedFieldValue(), EntityInterfaceUtil.quoteName(name));
            testCase.setFullyQualifiedName(testCaseFqn);
            testCase.setEntityFQN(parsedLink.getFullyQualifiedFieldValue());
            TestCase stored =
                importResult.getDryRun() && dryRunTestCases.containsKey(testCaseFqn)
                    ? dryRunTestCases.get(testCaseFqn)
                    : TestCaseWriteAuthRequests.loadStoredForUpdate(repository, testCaseFqn);
            boolean isUpdate = stored != null;
            if (isUpdate) {
              // The CSV format has no owner column, so keep the stored direct owners instead of
              // letting updateOwnersForImport clear them.
              testCase.setOwners(TestCaseWriteAuthRequests.directOwners(stored.getOwners()));
            }

            // A row can name any table, so it is checked as the matching REST write,
            // before anything is created for it (e.g. the table's test suite)
            authorizeRowForAny(
                () ->
                    isUpdate
                        ? TestCaseWriteAuthRequests.forImportUpdate(stored, testCase)
                        : TestCaseWriteAuthRequests.forCreate(testCase));

            if (testSuiteFqn != null && !testSuiteFqn.trim().isEmpty()) {
              TestSuite testSuite = resolveAccessibleTestSuite(printer, csvRecord, testSuiteFqn);
              if (testSuite == null) {
                continue;
              }
              validateRowTestSuite(testSuite, entityLink);
            }

            if (importResult.getDryRun()) {
              repository.checkForImport(testCase, stored);
              TestCase dryRunSnapshot = dryRunSnapshot(testCase, stored);
              dryRunTestCases.put(testCaseFqn, dryRunSnapshot);
              importSuccess(printer, csvRecord, isUpdate ? ENTITY_UPDATED : ENTITY_CREATED);
            } else {
              repository.prepareInternal(testCase, stored);
              importedTestSuiteIds.putIfAbsent(
                  testCase.getTestSuite().getFullyQualifiedName(), testCase.getTestSuite().getId());
              if (testCase.getId() == null) {
                testCase.setId(UUID.randomUUID());
              }
              if (testCase.getUpdatedAt() == null) {
                testCase.setUpdatedAt(System.currentTimeMillis());
              }
              if (testCase.getUpdatedBy() == null) {
                testCase.setUpdatedBy(importedBy);
              }
              RestUtil.PutResponse<TestCase> response =
                  searchBatch.execute(
                      testCase,
                      () ->
                          isUpdate
                              ? repository.updateForImportIfCurrent(
                                  null, stored, testCase, importedBy)
                              : repository.createForImport(null, testCase, importedBy),
                      RestUtil.PutResponse::getEntity);
              if (targetBundleSuite != null) {
                importedTestCaseIds.add(response.getEntity().getId());
              }
              if (response.getStatus() == Response.Status.CREATED) {
                importSuccess(printer, csvRecord, ENTITY_CREATED);
              } else {
                importSuccess(printer, csvRecord, ENTITY_UPDATED);
              }
              writesInBatch++;
              if (writesInBatch >= DEFAULT_BATCH_SIZE) {
                collectSearchUpdates(searchBatch);
                flushPendingSearchIndexUpdates();
                searchBatch = CsvSearchBatch.open(TEST_CASE);
                writesInBatch = 0;
              }
            }

          } catch (Exception ex) {
            importFailure(printer, ex.getMessage(), csvRecord);
            importResult.withStatus(ApiStatus.FAILURE);
          }
        }
      } finally {
        if (searchBatch != null) {
          collectSearchUpdates(searchBatch);
        }
      }

      if (targetBundleSuite != null
          && !importedTestCaseIds.isEmpty()
          && !importResult.getDryRun()) {
        try {
          TestCaseRepository repository =
              (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);
          repository.addTestCasesToLogicalTestSuite(targetBundleSuite, importedTestCaseIds);
          LOG.info(
              "Attached {} test cases to Bundle Suite '{}'",
              importedTestCaseIds.size(),
              targetBundleSuite.getFullyQualifiedName());
        } catch (Exception e) {
          LOG.error(
              "Failed to attach test cases to Bundle Suite '{}': {}",
              targetBundleSuite.getFullyQualifiedName(),
              e.getMessage());
          throw new IllegalStateException(
              String.format(
                  "%d test cases were imported successfully, but failed to attach them to Bundle suite '%s': %s. "
                      + "The test cases exist and can be manually added to the Bundle Suite.",
                  importedTestCaseIds.size(), targetBundleSuite.getName(), e.getMessage()),
              e);
        }
      }

      if (!importResult.getDryRun()
          && importResult.getStatus() != ApiStatus.ABORTED
          && importResult.getNumberOfRowsProcessed() > 1) {
        List<UUID> affectedTestSuiteIds = new ArrayList<>(importedTestSuiteIds.values());
        for (UUID affectedTestSuiteId : affectedTestSuiteIds) {
          try {
            versioningRepo.createChangeEventForBulkOperation(
                versioningRepo.get(
                    null,
                    affectedTestSuiteId,
                    new Fields(versioningRepo.getAllowedFields(), ""),
                    NON_DELETED,
                    false),
                importResult,
                importedBy);
          } catch (Exception e) {
            LOG.error(
                "Failed to update version for Test Suite with id '{}': {}",
                affectedTestSuiteId,
                e.getMessage());
          }
        }
      }
    }

    /**
     * Resolves the entity link for the row's target, or reports the row as failed and returns null.
     * The row is reported as a failure rather than aborting the whole import: rows are applied one
     * by one and are not rolled back, so aborting would misreport the rows already written.
     *
     * <p>For a domain-restricted subject, a target that cannot be resolved at all and one that
     * resolves outside their domains take the identical branch, so the row detail is the same for
     * both and the response cannot be used as a cross-domain existence oracle — the rule {@link
     * #resolveAccessibleTestSuite} applies to the CSV-supplied suite. Resolution has to happen
     * inside this gate rather than before it: {@link #convertFQNToEntityLink} looks the FQN up to
     * decide whether it names a table or a column, so leaving it outside would report "no such
     * table" for an absent target before the gate ever ran. Subjects the filter does not apply to
     * keep the underlying resolution error, which is what tells them their CSV is wrong.
     */
    private String resolveAccessibleTargetLink(
        CSVPrinter printer, CSVRecord csvRecord, String entityFQN) throws IOException {
      String entityLink;
      if (DomainAccessFilter.shouldApply(subjectContext)) {
        entityLink = resolveInDomainTargetLink(entityFQN);
        if (entityLink == null) {
          importFailure(printer, String.format(OUT_OF_DOMAIN_MESSAGE, entityFQN), csvRecord);
          importResult.withStatus(ApiStatus.FAILURE);
        }
      } else {
        entityLink = convertFQNToEntityLink(entityFQN);
      }
      return entityLink;
    }

    /**
     * Returns the entity link of a target the subject may write to, or null when the CSV-supplied
     * FQN names nothing, cannot be resolved to a table or column, or sits outside their domains.
     *
     * <p>The lookup is per row rather than batched because the row's target is only known once the
     * row is parsed; it reads through the 30-second entity cache, so a CSV repeating a table costs
     * one query, not one per row.
     */
    private String resolveInDomainTargetLink(String entityFQN) {
      String entityLink = null;
      try {
        String candidate = convertFQNToEntityLink(entityFQN);
        EntityInterface<?> target =
            Entity.getEntity(EntityLink.parse(candidate), FIELD_DOMAINS, Include.NON_DELETED);
        if (subjectContext.hasDomains(target.getDomains())) {
          entityLink = candidate;
        }
      } catch (EntityNotFoundException | IllegalArgumentException e) {
        LOG.debug("Target '{}' named in the imported CSV is unavailable", entityFQN);
      }
      return entityLink;
    }

    private void validateRowTestSuite(TestSuite testSuite, String entityLink) {
      Table table = Entity.getEntity(EntityLink.parse(entityLink), TEST_SUITE_FIELD, NON_DELETED);
      if (!Boolean.TRUE.equals(testSuite.getBasic())
          || table.getTestSuite() == null
          || !table.getTestSuite().getId().equals(testSuite.getId())) {
        throw new IllegalArgumentException(
            String.format(
                "Test suite '%s' must be the basic test suite for table '%s'",
                testSuite.getFullyQualifiedName(), table.getFullyQualifiedName()));
      }
    }

    /**
     * Resolves the test suite named by the row, or reports the row as failed and returns null. The
     * CSV-supplied suite needs the same domain gate as the row's target entity: attaching a test
     * case adds a CONTAINS relationship from the suite and bumps its version, so an
     * attacker-controlled column must not reach a suite outside the importing user's domains.
     *
     * <p>"Does not exist" and "outside your domains" deliberately take the identical branch, so the
     * row detail is the same for both and the response cannot be used as a cross-domain existence
     * oracle. (The status set here is advisory only — {@code EntityCsv.setFinalStatus} recomputes the
     * reported status from the row counts — but taking one branch keeps the two indistinguishable
     * regardless of what any future caller does with it.)
     */
    private TestSuite resolveAccessibleTestSuite(
        CSVPrinter printer, CSVRecord csvRecord, String testSuiteFqn) throws IOException {
      TestSuite testSuite = null;
      try {
        TestSuite candidate =
            Entity.getEntityByName(TEST_SUITE, testSuiteFqn, FIELD_DOMAINS, Include.NON_DELETED);
        if (DomainAccessFilter.isAccessible(subjectContext, candidate.getDomains())) {
          testSuite = candidate;
        }
      } catch (EntityNotFoundException e) {
        LOG.debug("Test suite '{}' named in the imported CSV does not exist", testSuiteFqn);
      }
      if (testSuite == null) {
        importFailure(
            printer, String.format(TEST_SUITE_UNAVAILABLE_MESSAGE, testSuiteFqn), csvRecord);
        importResult.withStatus(ApiStatus.ABORTED);
      }
      return testSuite;
    }

    @Override
    protected void addRecord(CsvFile csvFile, TestCase testCase) {
      // Headers: name, displayName, description, testDefinition, entityFQN, testSuite,
      // parameterValues, computePassedFailedRowCount, useDynamicAssertion, inspectionQuery,
      // tags, glossaryTerms
      List<String> recordList = new ArrayList<>();

      // Basic fields
      addField(recordList, testCase.getName());
      addField(recordList, testCase.getDisplayName());
      addField(recordList, testCase.getDescription());

      // Test definition
      addField(
          recordList,
          testCase.getTestDefinition() != null
              ? testCase.getTestDefinition().getFullyQualifiedName()
              : "");

      // Use entityFQN if available, otherwise convert EntityLink to FQN
      String entityFQN =
          testCase.getEntityFQN() != null
              ? testCase.getEntityFQN()
              : convertEntityLinkToFQN(testCase.getEntityLink());
      addField(recordList, entityFQN);

      // Test suite
      addField(
          recordList,
          testCase.getTestSuite() != null ? testCase.getTestSuite().getFullyQualifiedName() : "");

      // Parameter values - serialize as JSON objects separated by ';'
      String parameterValuesStr = serializeParameterValues(testCase.getParameterValues());
      addField(recordList, parameterValuesStr);

      // Boolean flags
      addField(
          recordList,
          testCase.getComputePassedFailedRowCount() != null
              ? testCase.getComputePassedFailedRowCount().toString()
              : "");
      addField(
          recordList,
          testCase.getUseDynamicAssertion() != null
              ? testCase.getUseDynamicAssertion().toString()
              : "");

      // Inspection query
      addField(recordList, testCase.getInspectionQuery());

      // Tags and glossary terms
      addTagLabels(recordList, testCase.getTags());
      addGlossaryTerms(recordList, testCase.getTags());

      // Add record to CSV
      addRecord(csvFile, recordList);
    }

    private String convertEntityLinkToFQN(String entityLink) {
      // Convert EntityLink format to simple FQN
      // <#E::table::service.database.schema.table> -> service.database.schema.table
      // <#E::table::service.database.schema.table::columns::column> ->
      // service.database.schema.table.column
      if (entityLink == null) {
        return "";
      }

      EntityLink link = EntityLink.parse(entityLink);
      String fqn = link.getEntityFQN();

      if (link.getFieldName() != null && link.getFieldName().equals("columns")) {
        // Column test case - compose the column path segment by segment so a nested path
        // (address.city) stays separate FQN segments and round-trips through columnPathOf
        fqn = ColumnUtil.columnFqn(fqn, link.getArrayFieldName());
      }

      return fqn;
    }

    private String convertFQNToEntityLink(String fqn) {
      // Convert simple FQN to EntityLink format
      // service.database.schema.table -> <#E::table::service.database.schema.table>
      // service.database.schema.table.column ->
      // <#E::table::service.database.schema.table::columns::column>

      // First, try to find if this is a table or column
      try {
        // Try as table first
        Table table = Entity.getEntityByName(TABLE, fqn, "", Include.NON_DELETED);
        return String.format("<#E::table::%s>", table.getFullyQualifiedName());
      } catch (EntityNotFoundException e) {
        // Not a table, try as column
        // Parse FQN to extract table FQN and column name using FQN parser
        String tableFqn = FullyQualifiedName.getTableFQN(fqn);
        String columnPath = columnPathOf(fqn);

        // Validate that the table and column exist
        Table table = Entity.getEntityByName(TABLE, tableFqn, "columns", Include.NON_DELETED);
        ColumnUtil.validateColumnPath(table.getColumns(), columnPath);

        return String.format(
            "<#E::table::%s::columns::%s>", table.getFullyQualifiedName(), columnPath);
      }
    }

    /**
     * The dotted path of the column within its table, quoted per segment — a nested column's FQN
     * {@code service.db.schema.tbl.address.city} yields {@code address.city}, and a literal column
     * name containing a dot stays quoted.
     */
    private String columnPathOf(String columnFqn) {
      String[] parts = FullyQualifiedName.split(columnFqn);
      return Arrays.stream(parts)
          .skip(4)
          .map(FullyQualifiedName::quoteName)
          .collect(Collectors.joining("."));
    }

    private String serializeParameterValues(List<TestCaseParameterValue> parameterValues) {
      if (nullOrEmpty(parameterValues)) {
        return "";
      }
      return parameterValues.stream().map(JsonUtils::pojoToJson).collect(Collectors.joining(";"));
    }

    private List<TestCaseParameterValue> parseParameterValues(String parameterValuesStr) {
      if (nullOrEmpty(parameterValuesStr)) {
        return new ArrayList<>();
      }

      String normalized = RestUtil.normalizeQuotes(parameterValuesStr.trim());
      List<String> jsonObjects = RestUtil.extractJsonObjects(normalized);

      return jsonObjects.stream()
          .map(json -> JsonUtils.readValue(json, TestCaseParameterValue.class))
          .collect(Collectors.toList());
    }
  }
}

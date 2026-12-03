package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_SOFT_DELETED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.TABLE;
import static org.openmetadata.service.Entity.TEST_CASE;
import static org.openmetadata.service.Entity.TEST_CASE_RESULT;
import static org.openmetadata.service.Entity.TEST_SUITE;
import static org.openmetadata.service.Entity.getEntity;
import static org.openmetadata.service.Entity.getEntityTimeSeriesRepository;
import static org.openmetadata.service.search.SearchUtils.getAggregationBuckets;
import static org.openmetadata.service.search.SearchUtils.getAggregationKeyValue;
import static org.openmetadata.service.search.SearchUtils.getAggregationObject;
import static org.openmetadata.service.util.FullyQualifiedName.quoteName;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonPatch;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineStatusType;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.DataQualityReportBatchRequest;
import org.openmetadata.schema.tests.DataQualityReportBatchResponse;
import org.openmetadata.schema.tests.ResultSummary;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.ColumnTestSummaryDefinition;
import org.openmetadata.schema.tests.type.DataQualityReportRequest;
import org.openmetadata.schema.tests.type.DataQualityReportResult;
import org.openmetadata.schema.tests.type.TestSummary;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventHandler;
import org.openmetadata.service.resources.dqtests.TestSuiteResource;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.vector.TestSuiteBodyTextContributor;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.DeleteEntityResponse;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.WebsocketNotificationHandler;

@Slf4j
public class TestSuiteRepository extends EntityRepository<TestSuite> {
  public static final String SUMMARY_FIELD = "summary";
  public static final String TESTS_REVISION_EXTENSION = "internal.testSuite.testsRevision";
  public static final String TESTS_REVISION_FIELD = "testsRevision";
  private static final String TESTS_REVISION_SCHEMA = "testsRevision";
  private static final String UPDATE_FIELDS = "tests";
  private static final String PATCH_FIELDS = "tests";
  private static final int MAX_CONCURRENT_REPORT_QUERIES = 10;

  private static final String ENTITY_EXECUTION_SUMMARY_FILTER =
      """
  {
      "query": {
          "bool": {
              "must": [
                  {
                      "bool": {
                          "should": [
                              {
                                  "nested": {
                                      "path": "testSuites",
                                      "query": {
                                          "term": {
                                              "testSuites.id": "%1$s"
                                          }
                                      }
                                  }
                              },
                              {
                                  "term": {
                                      "testSuite.id": "%1$s"
                                  }
                              }
                          ]
                      }
                  },
                  {
                      "term": {
                          "deleted": false
                      }
                  }
              ]
          }
      }
  }
  """;

  public TestSuiteRepository() {
    super(
        TestSuiteResource.COLLECTION_PATH,
        TEST_SUITE,
        TestSuite.class,
        Entity.getCollectionDAO().testSuiteDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS);
    quoteFqn = false;
    supportsSearch = true;
    TestSuiteBodyTextContributor.INSTANCE.register();
    EntityLifecycleEventDispatcher.getInstance()
        .registerHandler(new TestSuitePipelineStatusHandler());
    fieldFetchers.put(SUMMARY_FIELD, this::fetchAndSetTestCaseResultSummary);
    fieldFetchers.put("pipelines", this::fetchAndSetIngestionPipelines);
  }

  public static Map<UUID, Long> getTestsRelationshipRevisions(List<UUID> testSuiteIds) {
    return getTestsRelationshipRevisions(Entity.getCollectionDAO(), testSuiteIds);
  }

  /**
   * Reads the revisions through the caller's own DAO, so a caller that has just written them reads
   * them back over the same connection and therefore inside the same transaction. See {@link
   * TestCaseRepository#getTestSuiteRelationshipRevisions(CollectionDAO, List)} for why resolving the
   * mutable global instead lets a write and its read-back land on two different connections.
   */
  public static Map<UUID, Long> getTestsRelationshipRevisions(
      CollectionDAO collectionDAO, List<UUID> testSuiteIds) {
    if (nullOrEmpty(testSuiteIds)) {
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
                testSuiteIds.stream().map(UUID::toString).toList(), TESTS_REVISION_EXTENSION)) {
      TestsRelationshipRevision revision =
          JsonUtils.readValue(record.extensionJson(), TestsRelationshipRevision.class);
      revisions.put(record.id(), revision.revision());
    }
    return revisions;
  }

  static String getTestsRevisionSchema() {
    return TESTS_REVISION_SCHEMA;
  }

  private record TestsRelationshipRevision(long revision) {}

  /**
   * {@code TestSuiteDAO} list/count queries inner-join test cases unless {@code
   * includeEmptyTestSuites} is set, which left suites without test cases out of every reindex.
   */
  @Override
  public ListFilter getReindexFilter() {
    return super.getReindexFilter().addQueryParam("includeEmptyTestSuites", true);
  }

  @Override
  public ResultList<TestSuite> listFromSearchWithOffset(
      UriInfo uriInfo,
      EntityUtil.Fields fields,
      SearchListFilter searchListFilter,
      int limit,
      int offset,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SecurityContext securityContext)
      throws IOException {
    ResultList<TestSuite> resultList =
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
    if (!resultList.getData().isEmpty()) {
      fetchAndSetFields(resultList.getData(), fields);
      setInheritedFields(resultList.getData(), fields);
      resultList.getData().forEach(entity -> clearFieldsInternal(entity, fields));
    }
    return resultList;
  }

  @Override
  public void setFields(
      TestSuite entity, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    entity.setPipelines(
        fields.contains("pipelines") ? getIngestionPipelines(entity) : entity.getPipelines());
    entity.setTests(fields.contains("tests") ? getTestCases(entity) : entity.getTests());
    entity.setTestCaseResultSummary(
        fields.contains(SUMMARY_FIELD)
            ? getResultSummary(entity.getId())
            : entity.getTestCaseResultSummary());
    if (fields.contains(SUMMARY_FIELD)) {
      TestSummary summary = getTestSummary(entity.getTestCaseResultSummary());
      summary.setTotal(
          batchGetTestCaseCounts(List.of(entity.getId())).getOrDefault(entity.getId(), 0));
      entity.setSummary(summary);
    }

    // Ensure tests is never null, default to empty list
    if (entity.getTests() == null) {
      entity.setTests(new ArrayList<>());
    }
  }

  @Override
  public void setInheritedFields(TestSuite testSuite, EntityUtil.Fields fields) {
    if (Boolean.TRUE.equals(testSuite.getBasic()) && testSuite.getBasicEntityReference() != null) {
      Table table =
          Entity.getEntityOrNull(testSuite.getBasicEntityReference(), "owners,domains", ALL);
      if (table != null) {
        inheritOwners(testSuite, fields, table);
        inheritDomains(testSuite, fields, table);
      }
    }
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<TestSuite> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    var testsMap = batchFetchTestCases(entities);
    entities.forEach(
        entity -> entity.setTests(testsMap.getOrDefault(entity.getId(), new ArrayList<>())));
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    entities.forEach(entity -> clearFieldsInternal(entity, fields));
  }

  private Map<UUID, List<EntityReference>> batchFetchTestCases(List<TestSuite> testSuites) {
    if (testSuites == null || testSuites.isEmpty()) {
      return Map.of();
    }
    var testSuiteIds = testSuites.stream().map(ts -> ts.getId().toString()).toList();
    var records =
        daoCollection
            .relationshipDAO()
            .findToBatch(testSuiteIds, Relationship.CONTAINS.ordinal(), TEST_SUITE, TEST_CASE);
    if (records.isEmpty()) {
      return Map.of();
    }
    var testCaseIds =
        records.stream()
            .filter(r -> TEST_CASE.equals(r.getToEntity()))
            .map(r -> UUID.fromString(r.getToId()))
            .distinct()
            .toList();

    var testCaseRefs = Entity.getEntityReferencesByIds(TEST_CASE, testCaseIds, Include.ALL);
    var idToRefMap =
        testCaseRefs.stream().collect(Collectors.toMap(ref -> ref.getId().toString(), ref -> ref));

    return records.stream()
        .filter(r -> TEST_CASE.equals(r.getToEntity()))
        .filter(rel -> idToRefMap.get(rel.getToId()) != null)
        .map(rel -> Map.entry(UUID.fromString(rel.getFromId()), idToRefMap.get(rel.getToId())))
        .collect(
            Collectors.groupingBy(
                Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
  }

  @Override
  public void clearFields(TestSuite entity, EntityUtil.Fields fields) {
    entity.setPipelines(fields.contains("pipelines") ? entity.getPipelines() : null);
    entity.setSummary(fields.contains(SUMMARY_FIELD) ? entity.getSummary() : null);
    entity.setTestCaseResultSummary(
        fields.contains(SUMMARY_FIELD) ? entity.getTestCaseResultSummary() : null);
    entity.withTests(fields.contains(UPDATE_FIELDS) ? entity.getTests() : null);
  }

  @Override
  public void setFullyQualifiedName(TestSuite testSuite) {
    if (testSuite.getBasicEntityReference() != null) {
      testSuite.setFullyQualifiedName(
          FullyQualifiedName.add(
              testSuite.getBasicEntityReference().getFullyQualifiedName(), "testSuite"));
    } else {
      testSuite.setFullyQualifiedName(quoteName(testSuite.getName()));
    }
  }

  @Override
  protected EntityReference getParentReference(TestSuite entity) {
    return entity.getBasic() ? entity.getBasicEntityReference() : null;
  }

  @Override
  protected String getInheritableFields() {
    return "owners,domains";
  }

  @Override
  protected void applyInheritance(
      TestSuite entity, EntityUtil.Fields fields, EntityInterface<?> parent) {
    inheritOwners(entity, fields, parent);
    super.applyInheritance(entity, fields, parent);
  }

  @Override
  public EntityInterface<?> getParentEntity(TestSuite entity, String fields) {
    if (entity.getBasic() && entity.getBasicEntityReference() != null) {
      var filteredFields = EntityUtil.getFilteredFields(TABLE, fields);
      return Entity.getEntity(entity.getBasicEntityReference(), filteredFields, ALL);
    }
    return null;
  }

  private TestSummary getTestCasesExecutionSummary(JsonObject aggregation) {
    // Initialize the test summary with 0 values
    TestSummary testSummary =
        new TestSummary().withAborted(0).withFailed(0).withSuccess(0).withQueued(0).withTotal(0);
    Optional<JsonObject> summary =
        Optional.ofNullable(aggregation.getJsonObject("sterms#status_counts"));
    return summary
        .map(
            s -> {
              JsonArray buckets = s.getJsonArray("buckets");
              for (JsonValue bucket : buckets) {
                updateTestSummaryFromBucket(((JsonObject) bucket), testSummary);
              }
              return testSummary;
            })
        .orElse(testSummary);
  }

  private TestSummary getEntityTestCasesExecutionSummary(JsonObject aggregation) {
    TestSummary testSummary =
        new TestSummary().withAborted(0).withFailed(0).withSuccess(0).withQueued(0).withTotal(0);
    List<ColumnTestSummaryDefinition> columnTestSummaries = new ArrayList<>();
    Optional<JsonObject> entityLinkAgg =
        Optional.ofNullable(getAggregationObject(aggregation, "sterms#entityLinks"));

    return entityLinkAgg
        .map(
            entityLinkAggJson -> {
              JsonArray entityLinkBuckets = getAggregationBuckets(entityLinkAggJson);
              for (JsonValue entityLinkBucket : entityLinkBuckets) {
                JsonObject statusAgg =
                    getAggregationObject((JsonObject) entityLinkBucket, "sterms#status_counts");
                JsonArray statusBuckets = getAggregationBuckets(statusAgg);
                String entityLinkString = getAggregationKeyValue((JsonObject) entityLinkBucket);

                MessageParser.EntityLink entityLink =
                    entityLinkString != null
                        ? MessageParser.EntityLink.parse(entityLinkString)
                        : null;
                ColumnTestSummaryDefinition columnTestSummary =
                    new ColumnTestSummaryDefinition()
                        .withAborted(0)
                        .withFailed(0)
                        .withSuccess(0)
                        .withQueued(0)
                        .withTotal(0)
                        .withEntityLink(entityLinkString);
                for (JsonValue statusBucket : statusBuckets) {
                  updateColumnTestSummaryFromBucket(((JsonObject) statusBucket), columnTestSummary);
                  updateTestSummaryFromBucket(((JsonObject) statusBucket), testSummary);
                  if (entityLink != null
                      && entityLink.getFieldName() != null
                      && entityLink.getFieldName().equals("columns")) {
                    // Set the column summary if we have entity link column aggregation
                    columnTestSummaries.add(columnTestSummary);
                  }
                }
              }
              testSummary.setColumnTestSummary(columnTestSummaries);
              return testSummary;
            })
        .orElse(testSummary);
  }

  public DataQualityReport getDataQualityReport(String q, String aggQuery, String index)
      throws IOException {
    SearchAggregation searchAggregation = SearchIndexUtils.buildAggregationTree(aggQuery);
    return searchRepository.genericAggregation(q, index, searchAggregation);
  }

  public DataQualityReport getDataQualityReport(
      String q, String aggQuery, String index, SubjectContext subjectContext) throws IOException {
    SearchAggregation searchAggregation = SearchIndexUtils.buildAggregationTree(aggQuery);
    return searchRepository.genericAggregation(q, index, searchAggregation, subjectContext);
  }

  public DataQualityReport getDataQualityReport(
      String q, String aggQuery, String index, String domain, SubjectContext subjectContext)
      throws IOException {
    String domainField = domainFieldOf(index);
    String queryWithDomain = addDomainFilter(q, domain, domainField);
    // Search RBAC only runs with "Enable Roles & Policies in Search" on, so the domain-only role's
    // scope is applied here too; otherwise the counts include domains the user cannot list.
    String scope = EntityUtil.domainAccessScopeFilter(subjectContext, domainField);
    String scopedQuery =
        scope == null
            ? queryWithDomain
            : withFilter(innerQuery(queryWithDomain), parse(scope)).toString();
    SearchAggregation searchAggregation = SearchIndexUtils.buildAggregationTree(aggQuery);
    return searchRepository.genericAggregation(
        scopedQuery, index, searchAggregation, subjectContext);
  }

  public DataQualityReportBatchResponse getDataQualityReportBatch(
      DataQualityReportBatchRequest request, SubjectContext subjectContext) {
    List<DataQualityReportResult> results =
        runReportsConcurrently(request.getRequests(), subjectContext);
    return new DataQualityReportBatchResponse().withResults(results);
  }

  private List<DataQualityReportResult> runReportsConcurrently(
      List<DataQualityReportRequest> requests, SubjectContext subjectContext) {
    Queue<DataQualityReportResult> results = new ConcurrentLinkedQueue<>();
    int concurrency = Math.min(requests.size(), MAX_CONCURRENT_REPORT_QUERIES);
    try (ExecutorService executor = Executors.newFixedThreadPool(concurrency)) {
      for (DataQualityReportRequest item : requests) {
        executor.submit(() -> results.add(runSingleReport(item, subjectContext)));
      }
    }
    return new ArrayList<>(results);
  }

  private DataQualityReportResult runSingleReport(
      DataQualityReportRequest item, SubjectContext subjectContext) {
    DataQualityReportResult result = new DataQualityReportResult().withKey(item.getKey());
    try {
      DataQualityReport report =
          getDataQualityReport(
              item.getQ(),
              item.getAggregationQuery(),
              item.getIndex(),
              item.getDomain(),
              subjectContext);
      result.withReport(report);
    } catch (IOException | RuntimeException e) {
      LOG.error("Failed to compute data quality report for key '{}'", item.getKey(), e);
      result.withError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
    }
    return result;
  }

  // The domain param narrows the report (access is enforced by the subject context in
  // genericAggregation); it applies to every q shape, including plain text and unwrapped JSON.
  // Test case results and incidents carry their test case's domains.
  private static String domainFieldOf(String index) {
    return Entity.TEST_CASE_RESOLUTION_STATUS.equals(index) || Entity.TEST_CASE_RESULT.equals(index)
        ? "testCase.domains.fullyQualifiedName"
        : "domains.fullyQualifiedName";
  }

  private static JsonObject parse(String json) {
    try (JsonReader reader = Json.createReader(new java.io.StringReader(json))) {
      return reader.readObject();
    }
  }

  private String addDomainFilter(String query, String domain, String domainField) {
    String result = query;
    if (!nullOrEmpty(domain)) {
      // A domain covers its sub-domains, as the test case list's navbar domain filter does.
      JsonObject domainFilter =
          Json.createObjectBuilder()
              .add(
                  "bool",
                  Json.createObjectBuilder()
                      .add(
                          "should",
                          Json.createArrayBuilder()
                              .add(singleField("term", domainField, domain))
                              .add(singleField("prefix", domainField, domain + Entity.SEPARATOR)))
                      .add("minimum_should_match", 1))
              .build();
      result = withFilter(innerQuery(query), domainFilter).toString();
    }
    return result;
  }

  private static JsonObject singleField(String queryType, String field, String value) {
    return Json.createObjectBuilder()
        .add(queryType, Json.createObjectBuilder().add(field, value))
        .build();
  }

  // Mirrors how the aggregation managers read q: JSON with or without a "query" wrapper, else a
  // query_string.
  private static JsonObject innerQuery(String query) {
    JsonObject inner = null;
    if (!nullOrEmpty(query) && query.trim().startsWith("{")) {
      try (JsonReader reader = Json.createReader(new java.io.StringReader(query))) {
        JsonObject json = reader.readObject();
        inner = json.containsKey("query") ? json.getJsonObject("query") : json;
      } catch (JsonException | ClassCastException e) {
        throw new IllegalArgumentException("Invalid data quality report query: " + e.getMessage());
      }
    } else if (!nullOrEmpty(query)) {
      inner = singleField("query_string", "query", query);
    }
    return inner;
  }

  private static JsonObject withFilter(JsonObject inner, JsonObject filter) {
    JsonObjectBuilder bool = Json.createObjectBuilder();
    JsonArrayBuilder filters = Json.createArrayBuilder().add(filter);
    JsonObject existingBool = inner == null ? null : inner.getJsonObject("bool");
    if (existingBool != null) {
      existingBool.forEach(
          (key, value) -> {
            if (!"filter".equals(key)) {
              bool.add(key, value);
            } else if (value instanceof JsonArray filterArray) {
              filterArray.forEach(filters::add);
            } else {
              // A bool filter may be a single clause rather than an array.
              filters.add(value);
            }
          });
    } else if (inner != null) {
      bool.add("must", Json.createArrayBuilder().add(inner));
    }
    bool.add("filter", filters);
    return Json.createObjectBuilder()
        .add("query", Json.createObjectBuilder().add("bool", bool))
        .build();
  }

  public static TestSummary getTestSummary(List<ResultSummary> testCaseResults) {
    Map<String, String> summaryLinkByTestCase = getSummaryLinksOfExistingTestCases(testCaseResults);
    List<ResultSummary> resultsOfExistingTestCases =
        testCaseResults.stream()
            .filter(result -> summaryLinkByTestCase.containsKey(result.getTestCaseName()))
            .toList();
    return getTestSummary(resultsOfExistingTestCases, summaryLinkByTestCase);
  }

  /**
   * Reads the listed test cases in one batch. A test case deleted after its results were listed is
   * missing from the batch, so its results drop out of the summary instead of failing the whole
   * read with a 404.
   */
  private static Map<String, String> getSummaryLinksOfExistingTestCases(
      List<ResultSummary> testCaseResults) {
    List<String> testCaseFqns =
        testCaseResults.stream().map(ResultSummary::getTestCaseName).distinct().toList();
    TestCaseRepository testCaseRepository =
        (TestCaseRepository) Entity.getEntityRepository(TEST_CASE);
    return testCaseRepository.findByNames(testCaseFqns, Include.NON_DELETED).stream()
        .collect(
            Collectors.toMap(
                TestCase::getFullyQualifiedName,
                TestSuiteRepository::getSummaryLink,
                (first, duplicate) -> first));
  }

  private static String getSummaryLink(TestCase testCase) {
    MessageParser.EntityLink entityLink = MessageParser.EntityLink.parse(testCase.getEntityLink());
    return entityLink.getFieldName() == null ? "table" : entityLink.getLinkString();
  }

  private static TestSummary createTestSummary(Map<String, Integer> summaryMap) {
    TestSummary summary = new TestSummary();
    summary.setSuccess(summaryMap.getOrDefault("Success", 0));
    summary.setFailed(summaryMap.getOrDefault("Failed", 0));
    summary.setAborted(summaryMap.getOrDefault("Aborted", 0));
    summary.setQueued(summaryMap.getOrDefault("Queued", 0));
    return summary;
  }

  private static ColumnTestSummaryDefinition createColumnSummary(Map<String, Integer> summaryMap) {
    ColumnTestSummaryDefinition summary = new ColumnTestSummaryDefinition();
    summary.setSuccess(summaryMap.getOrDefault("Success", 0));
    summary.setFailed(summaryMap.getOrDefault("Failed", 0));
    summary.setAborted(summaryMap.getOrDefault("Aborted", 0));
    summary.setQueued(summaryMap.getOrDefault("Queued", 0));
    summary.setTotal(summaryMap.values().stream().mapToInt(Integer::intValue).sum());
    return summary;
  }

  public TestSummary getTestSummary(UUID testSuiteId) {
    try {
      // TODO: Delete with https://github.com/open-metadata/OpenMetadata/pull/18323
      TestSummary testSummary;
      if (testSuiteId == null) {
        String aggregationStr =
            "bucketName=status_counts:aggType=terms:field=testCaseResult.testCaseStatus";
        SearchAggregation searchAggregation = SearchIndexUtils.buildAggregationTree(aggregationStr);
        JsonObject testCaseResultSummary =
            searchRepository.aggregate(null, TEST_CASE, searchAggregation, new SearchListFilter());
        testSummary = getTestCasesExecutionSummary(testCaseResultSummary);
      } else {
        String aggregationStr =
            "bucketName=entityLinks:aggType=terms:field=entityLink.nonNormalized,"
                + "bucketName=status_counts:aggType=terms:field=testCaseResult.testCaseStatus";
        SearchAggregation searchAggregation = SearchIndexUtils.buildAggregationTree(aggregationStr);
        String query = ENTITY_EXECUTION_SUMMARY_FILTER.formatted(testSuiteId);
        // don't want to get it from the cache as test results summary may be stale
        JsonObject testCaseResultSummary =
            searchRepository.aggregate(query, TEST_CASE, searchAggregation, new SearchListFilter());
        testSummary = getEntityTestCasesExecutionSummary(testCaseResultSummary);
      }
      return testSummary;
    } catch (Exception e) {
      LOG.error("Error reading aggregation query", e);
    }
    return null;
  }

  @Override
  protected void postCreate(TestSuite entity) {
    super.postCreate(entity);
    if (Boolean.TRUE.equals(entity.getBasic()) && entity.getBasicEntityReference() != null) {
      // Update table index with test suite field
      EntityInterface<?> entityInterface =
          getEntity(entity.getBasicEntityReference(), "testSuite", ALL);
      IndexMapping indexMapping =
          searchRepository.getIndexMapping(entity.getBasicEntityReference().getType());
      SearchClient searchClient = searchRepository.getSearchClient();
      SearchIndex index =
          searchRepository
              .getSearchIndexFactory()
              .buildIndex(entity.getBasicEntityReference().getType(), entityInterface);
      Map<String, Object> doc = index.buildSearchIndexDoc();
      try {
        searchClient.updateEntity(
            indexMapping.getIndexName(searchRepository.getClusterAlias()),
            entity.getBasicEntityReference().getId().toString(),
            doc,
            "ctx._source.testSuite = params.testSuite;");
      } catch (Exception e) {
        SearchIndexRetryQueue.enqueue(
            entity.getBasicEntityReference().getId().toString(),
            entityInterface.getFullyQualifiedName(),
            entity.getBasicEntityReference().getType(),
            SearchIndexRetryQueue.failureReason("postCreate.updateTestSuiteIndex", e));
        LOG.error(
            "Failed to update search index for entity [{}] in postCreate: {}",
            entity.getBasicEntityReference().getId(),
            e.getMessage());
      }
    }
  }

  private void fetchAndSetTestCaseResultSummary(
      List<TestSuite> testSuites, EntityUtil.Fields fields) {
    if (!fields.contains(SUMMARY_FIELD) || testSuites == null || testSuites.isEmpty()) {
      return;
    }

    List<UUID> suiteIds = testSuites.stream().map(TestSuite::getId).toList();
    Map<UUID, List<ResultSummary>> testCaseResultSummaryMap = batchGetResultSummary(suiteIds);
    Map<UUID, Integer> testCaseCountMap = batchGetTestCaseCounts(suiteIds);

    Map<UUID, TestSummary> testSummaryMap = new HashMap<>();
    suiteIds.forEach(
        id ->
            testSummaryMap.put(
                id,
                computeSimpleSummary(
                    testCaseResultSummaryMap.getOrDefault(id, List.of()),
                    testCaseCountMap.getOrDefault(id, 0))));

    setFieldFromMap(
        true, testSuites, testCaseResultSummaryMap, TestSuite::setTestCaseResultSummary);
    setFieldFromMap(true, testSuites, testSummaryMap, TestSuite::setSummary);
  }

  static TestSummary computeSimpleSummary(List<ResultSummary> results, int totalTests) {
    Map<String, Integer> statusCounts = new HashMap<>();
    for (ResultSummary r : results) {
      statusCounts.merge(r.getStatus().toString(), 1, Integer::sum);
    }
    TestSummary summary = createTestSummary(statusCounts);
    summary.setTotal(totalTests);
    return summary;
  }

  protected void fetchAndSetIngestionPipelines(List<TestSuite> entities, EntityUtil.Fields fields) {
    if (!fields.contains("pipelines") || entities == null || entities.isEmpty()) {
      return;
    }

    Map<UUID, List<EntityReference>> ingestionPipelineMap =
        entities.stream()
            .collect(Collectors.toMap(EntityInterface<?>::getId, this::getIngestionPipelines));
    setFieldFromMap(true, entities, ingestionPipelineMap, TestSuite::setPipelines);
  }

  private List<ResultSummary> getResultSummary(UUID testSuiteId) {
    TestCaseResultRepository repository =
        (TestCaseResultRepository) getEntityTimeSeriesRepository(TEST_CASE_RESULT);
    return repository.listLastTestCaseResultsForTestSuite(testSuiteId).getData().stream()
        .map(
            result ->
                new ResultSummary()
                    .withTestCaseName(result.getTestCaseFQN())
                    .withStatus(result.getTestCaseStatus())
                    .withTimestamp(result.getTimestamp()))
        .toList();
  }

  private Map<UUID, List<ResultSummary>> batchGetResultSummary(List<UUID> testSuiteIds) {
    TestCaseResultRepository repository =
        (TestCaseResultRepository) getEntityTimeSeriesRepository(TEST_CASE_RESULT);
    return repository.listResultSummariesForTestSuites(testSuiteIds);
  }

  private Map<UUID, Integer> batchGetTestCaseCounts(List<UUID> testSuiteIds) {
    if (testSuiteIds == null || testSuiteIds.isEmpty()) {
      return Map.of();
    }
    List<CollectionDAO.EntityRelationshipCount> counts =
        EntityDAO.queryInChunks(
            testSuiteIds.stream().map(UUID::toString).toList(),
            chunk ->
                daoCollection
                    .relationshipDAO()
                    .countNonDeletedTestCasesBatch(
                        chunk, TEST_SUITE, Relationship.CONTAINS.ordinal(), TEST_CASE));
    return counts.stream()
        .collect(
            Collectors.toMap(
                CollectionDAO.EntityRelationshipCount::getId,
                CollectionDAO.EntityRelationshipCount::getCount));
  }

  private static TestSummary getTestSummary(
      List<ResultSummary> testCaseResults, Map<String, String> entityLinkMap) {
    record ProcessedTestCaseResults(String entityLink, String status) {}

    List<ProcessedTestCaseResults> processedTestCaseResults =
        testCaseResults.stream()
            .map(
                result -> {
                  String linkString = entityLinkMap.getOrDefault(result.getTestCaseName(), "table");
                  return new ProcessedTestCaseResults(linkString, result.getStatus().toString());
                })
            .toList();

    Map<String, Map<String, Integer>> summaries =
        processedTestCaseResults.stream()
            .collect(
                Collectors.groupingBy(
                    ProcessedTestCaseResults::entityLink,
                    Collectors.groupingBy(
                        ProcessedTestCaseResults::status,
                        Collectors.collectingAndThen(Collectors.counting(), Long::intValue))));

    Map<String, Integer> testSummaryMap =
        processedTestCaseResults.stream()
            .collect(
                Collectors.groupingBy(
                    result -> result.status,
                    Collectors.collectingAndThen(Collectors.counting(), Long::intValue)));

    List<ColumnTestSummaryDefinition> columnTestSummaryDefinitions =
        summaries.entrySet().stream()
            .filter(entry -> !entry.getKey().equals("table"))
            .map(
                entry -> {
                  ColumnTestSummaryDefinition columnTestSummaryDefinition =
                      createColumnSummary(entry.getValue());
                  columnTestSummaryDefinition.setEntityLink(entry.getKey());
                  return columnTestSummaryDefinition;
                })
            .toList();

    TestSummary testSummary = createTestSummary(testSummaryMap);
    testSummary.setTotal(testCaseResults.size());
    testSummary.setColumnTestSummary(columnTestSummaryDefinitions);
    return testSummary;
  }

  @Override
  public void prepare(TestSuite entity, boolean update) {
    /* Nothing to do */
  }

  @Override
  protected void validatePatch(TestSuite original, TestSuite updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    updated
        .withBasic(original.getBasic())
        .withBasicEntityReference(original.getBasicEntityReference());
  }

  private List<EntityReference> getTestCases(TestSuite entity) {
    return findTo(entity.getId(), TEST_SUITE, Relationship.CONTAINS, TEST_CASE);
  }

  @Override
  public EntityRepository<TestSuite>.EntityUpdater getUpdater(
      TestSuite original, TestSuite updated, Operation operation, ChangeSource changeSource) {
    return new TestSuiteUpdater(original, updated, operation);
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("tests");
  }

  @Override
  public void storeEntity(TestSuite entity, boolean update) {
    store(entity, update);
  }

  @Override
  public void storeEntities(List<TestSuite> entities) {
    storeMany(entities);
  }

  @Override
  public void storeRelationships(TestSuite entity) {
    if (Boolean.TRUE.equals(entity.getBasic())) {
      storeExecutableRelationship(entity);
    }
  }

  public void storeExecutableRelationship(TestSuite testSuite) {
    Table table =
        Entity.getEntityByName(
            Entity.TABLE, testSuite.getBasicEntityReference().getFullyQualifiedName(), null, null);
    addRelationship(
        table.getId(), testSuite.getId(), Entity.TABLE, TEST_SUITE, Relationship.CONTAINS);
  }

  public RestUtil.DeleteResponse<TestSuite> deleteLogicalTestSuite(
      String updatedBy, TestSuite original, boolean hardDelete) {
    // deleting a logical will delete the test suite and only remove the relationship to
    // test cases if hardDelete is true. Test Cases will not be deleted.
    preDelete(original, updatedBy);
    setFieldsInternal(original, putFields);
    deleteChildIngestionPipelines(original.getId(), hardDelete, updatedBy);

    EventType changeType;
    TestSuite updated = JsonUtils.readValue(JsonUtils.pojoToJson(original), TestSuite.class);
    setFieldsInternal(updated, putFields);

    if (supportsSoftDelete && !hardDelete) {
      EntityUtil.recordWriter(updated, updatedBy);
      updated.setUpdatedAt(System.currentTimeMillis());
      updated.setDeleted(true);
      EntityUpdater updater = getUpdater(original, updated, Operation.SOFT_DELETE, null);
      updater.update();
      changeType = ENTITY_SOFT_DELETED;
    } else {
      Runnable postDeleteCleanup = prepareHardDeleteCleanup(List.of(updated));
      cleanup(updatedBy, updated);
      PostCommitActionQueue.runOrDefer(postDeleteCleanup);
      changeType = ENTITY_DELETED;
    }
    LOG.info("{} deleted {}", hardDelete ? "Hard" : "Soft", updated.getFullyQualifiedName());
    return new RestUtil.DeleteResponse<>(updated, changeType);
  }

  /**
   * Always delete as if it was marked recursive. Deleting a Logical Suite should
   * just go ahead and clean the Ingestion Pipelines
   */
  private void deleteChildIngestionPipelines(UUID id, boolean hardDelete, String updatedBy) {
    List<CollectionDAO.EntityRelationshipRecord> childrenRecords = findChildIngestionPipelines(id);

    if (childrenRecords.isEmpty()) {
      LOG.debug("No children to delete");
      return;
    }
    // Delete all the contained entities
    deleteChildren(childrenRecords, hardDelete, updatedBy);
  }

  @Override
  protected void restoreChildren(UUID id, String updatedBy) {
    if (Boolean.TRUE.equals(find(id, ALL).getBasic())) {
      super.restoreChildren(id, updatedBy);
    } else {
      // Logical suites only group tests; mirror their pipeline-only delete cascade so tests
      // deleted independently stay deleted when the suite is restored.
      final List<UUID> pipelineIds =
          findChildIngestionPipelines(id).stream()
              .map(CollectionDAO.EntityRelationshipRecord::getId)
              .toList();
      Entity.getEntityRepository(Entity.INGESTION_PIPELINE)
          .bulkRestoreSubtree(pipelineIds, updatedBy);
    }
  }

  private List<CollectionDAO.EntityRelationshipRecord> findChildIngestionPipelines(UUID id) {
    return daoCollection
        .relationshipDAO()
        .findTo(id, entityType, Relationship.CONTAINS.ordinal(), Entity.INGESTION_PIPELINE);
  }

  public Response deleteLogicalTestSuiteAsync(
      SecurityContext securityContext, TestSuite testSuite, boolean hardDelete) {
    String jobId = UUID.randomUUID().toString();

    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.ENTITY_DELETE_RESTORE,
            jobId,
            ImpersonationContext.propagate(
                () -> {
                  try {
                    RestUtil.DeleteResponse<TestSuite> deleteResponse =
                        deleteLogicalTestSuite(
                            securityContext.getUserPrincipal().getName(), testSuite, hardDelete);
                    deleteFromSearch(deleteResponse.entity(), hardDelete);

                    WebsocketNotificationHandler.sendDeleteOperationCompleteNotification(
                        jobId, securityContext, deleteResponse.entity());
                  } catch (Exception e) {
                    WebsocketNotificationHandler.sendDeleteOperationFailedNotification(
                        jobId, securityContext, testSuite, e.getMessage());
                  }
                }));
    return Response.accepted()
        .entity(
            new DeleteEntityResponse(
                jobId,
                "Delete operation initiated for " + testSuite.getName(),
                testSuite.getName(),
                hardDelete,
                false))
        .build();
  }

  private void updateTestSummaryFromBucket(JsonObject bucket, TestSummary testSummary) {
    String key = bucket.getString("key");
    Integer count = bucket.getJsonNumber("doc_count").intValue();
    switch (key) {
      case "success" -> testSummary.setSuccess(testSummary.getSuccess() + count);
      case "failed" -> testSummary.setFailed(testSummary.getFailed() + count);
      case "aborted" -> testSummary.setAborted(testSummary.getAborted() + count);
      case "queued" -> testSummary.setQueued(testSummary.getQueued() + count);
    }
    testSummary.setTotal(testSummary.getTotal() + count);
  }

  private void updateColumnTestSummaryFromBucket(
      JsonObject bucket, ColumnTestSummaryDefinition columnTestSummary) {
    String key = bucket.getString("key");
    Integer count = bucket.getJsonNumber("doc_count").intValue();
    switch (key) {
      case "success" -> columnTestSummary.setSuccess(columnTestSummary.getSuccess() + count);
      case "failed" -> columnTestSummary.setFailed(columnTestSummary.getFailed() + count);
      case "aborted" -> columnTestSummary.setAborted(columnTestSummary.getAborted() + count);
      case "queued" -> columnTestSummary.setQueued(columnTestSummary.getQueued() + count);
    }
    columnTestSummary.setTotal(columnTestSummary.getTotal() + count);
  }

  public static TestSuite copyTestSuite(TestSuite testSuite) {
    return new TestSuite()
        .withConnection(testSuite.getConnection())
        .withDescription(testSuite.getDescription())
        .withChangeDescription(testSuite.getChangeDescription())
        .withDeleted(testSuite.getDeleted())
        .withDisplayName(testSuite.getDisplayName())
        .withFullyQualifiedName(testSuite.getFullyQualifiedName())
        .withHref(testSuite.getHref())
        .withId(testSuite.getId())
        .withName(testSuite.getName())
        .withBasic(testSuite.getBasic())
        .withBasicEntityReference(testSuite.getBasicEntityReference())
        .withServiceType(testSuite.getServiceType())
        .withOwners(testSuite.getOwners())
        .withUpdatedBy(testSuite.getUpdatedBy())
        .withUpdatedAt(testSuite.getUpdatedAt())
        .withVersion(testSuite.getVersion());
  }

  public void onTestSuiteExecutionComplete(IngestionPipeline pipeline) {
    try {
      var latestStatus = IngestionPipelineRepository.latestPipelineStatus(pipeline);
      if (latestStatus == null) {
        LOG.warn(
            "Pipeline {} completed but has no pipeline statuses; skipping test suite update",
            pipeline.getFullyQualifiedName());
      } else {
        TestSuite testSuite =
            Entity.getEntity(
                pipeline.getService().getType(),
                pipeline.getService().getId(),
                "*",
                Include.NON_DELETED);
        PipelineStatusType state = latestStatus.getPipelineState();

        Double previousVersion = persistSuiteUpdate(testSuite, pipeline.getUpdatedBy());
        createTestSuiteCompletionChangeEvent(testSuite, previousVersion);

        LOG.info("Pipeline {} completed with status {}", pipeline.getFullyQualifiedName(), state);

        if (testSuite.getDataContract() != null) {
          DataContractRepository dataContractRepository =
              (DataContractRepository) Entity.getEntityRepository(Entity.DATA_CONTRACT);
          dataContractRepository.updateContractDQResults(
              testSuite.getDataContract(), testSuite, state);
        }

        updateRelatedSuites(testSuite, pipeline.getUpdatedBy());
      }
    } catch (Exception e) {
      LOG.error(
          "Failed to process test suite completion for pipeline {}: {}",
          pipeline.getFullyQualifiedName(),
          e.getMessage(),
          e);
    }
  }

  private Double persistSuiteUpdate(TestSuite suite, String updatedBy) {
    Double previousVersion = suite.getVersion();
    suite.setVersion(EntityUtil.nextVersion(previousVersion));
    EntityUtil.recordWriter(suite, updatedBy);
    suite.setUpdatedAt(System.currentTimeMillis());
    storeEntity(suite, true);
    searchRepository.updateEntityIndex(suite);
    return previousVersion;
  }

  private void updateRelatedSuites(TestSuite completedSuite, String updatedBy) {
    List<EntityReference> testCases = getTestCases(completedSuite);
    if (testCases == null || testCases.isEmpty()) return;

    List<String> testCaseIds = testCases.stream().map(ref -> ref.getId().toString()).toList();
    List<CollectionDAO.EntityRelationshipObject> relationships =
        daoCollection
            .relationshipDAO()
            .findFromBatch(testCaseIds, Relationship.CONTAINS.ordinal(), TEST_SUITE, TEST_CASE);
    Set<UUID> relatedSuiteIds =
        relationships.stream()
            .map(rel -> UUID.fromString(rel.getFromId()))
            .filter(id -> !id.equals(completedSuite.getId()))
            .collect(Collectors.toSet());

    if (relatedSuiteIds.isEmpty()) return;

    LOG.info(
        "Updating {} related suites after completion of suite {}",
        relatedSuiteIds.size(),
        completedSuite.getId());

    List<TestSuite> relatedSuites = find(new ArrayList<>(relatedSuiteIds), Include.NON_DELETED);
    setFieldsInBulk(getFields("*"), relatedSuites);

    for (TestSuite relatedSuite : relatedSuites) {
      try {
        Double previousVersion = persistSuiteUpdate(relatedSuite, updatedBy);
        createTestSuiteCompletionChangeEvent(relatedSuite, previousVersion);
      } catch (Exception e) {
        LOG.warn(
            "Failed to update and emit ChangeEvent for related suite {}: {}",
            relatedSuite.getId(),
            e.getMessage(),
            e);
      }
    }
  }

  private void createTestSuiteCompletionChangeEvent(TestSuite testSuite, Double previousVersion) {
    List<ResultSummary> resultSummary = testSuite.getTestCaseResultSummary();
    TestSummary summary = testSuite.getSummary();

    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityId(testSuite.getId())
            .withEntityType(Entity.TEST_SUITE)
            .withEntityFullyQualifiedName(testSuite.getFullyQualifiedName())
            .withUserName(testSuite.getUpdatedBy())
            .withTimestamp(System.currentTimeMillis())
            .withCurrentVersion(testSuite.getVersion())
            .withPreviousVersion(previousVersion)
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsUpdated(
                        List.of(
                            new FieldChange()
                                .withName("testCaseResultSummary")
                                .withNewValue(resultSummary))))
            .withEntity(testSuite);

    if (testSuite.getDomains() != null) {
      changeEvent.withDomains(testSuite.getDomains().stream().map(EntityReference::getId).toList());
    }

    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));

    LOG.info(
        "Created ChangeEvent for TestSuite {} (passed: {}/{})",
        testSuite.getFullyQualifiedName(),
        summary != null ? summary.getSuccess() : 0,
        summary != null ? summary.getTotal() : 0);
  }

  private class TestSuitePipelineStatusHandler implements EntityLifecycleEventHandler {
    @Override
    public void onEntityUpdated(
        EntityInterface<?> entity,
        ChangeDescription changeDescription,
        SubjectContext subjectContext) {
      if (!(entity instanceof IngestionPipeline pipeline)) {
        return;
      }

      Optional.of(pipeline)
          .filter(p -> p.getPipelineType() == PipelineType.TEST_SUITE)
          .filter(p -> !nullOrEmpty(p.getPipelineStatuses()))
          .filter(
              p -> {
                PipelineStatusType state =
                    IngestionPipelineRepository.latestPipelineStatus(p).getPipelineState();
                return state == PipelineStatusType.SUCCESS
                    || state == PipelineStatusType.FAILED
                    || state == PipelineStatusType.PARTIAL_SUCCESS;
              })
          .ifPresent(TestSuiteRepository.this::onTestSuiteExecutionComplete);
    }

    @Override
    public String getHandlerName() {
      return "TestSuitePipelineStatusHandler";
    }

    @Override
    public Set<String> getSupportedEntityTypes() {
      return Set.of(Entity.INGESTION_PIPELINE);
    }
  }

  public class TestSuiteUpdater extends EntityUpdater {
    public TestSuiteUpdater(TestSuite original, TestSuite updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    protected boolean consolidateChanges(
        TestSuite original, TestSuite updated, Operation operation) {
      return false;
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      updated
          .withBasic(original.getBasic())
          .withBasicEntityReference(original.getBasicEntityReference());
      compareAndUpdate(
          UPDATE_FIELDS,
          () -> {
            List<EntityReference> origTests = listOrEmpty(original.getTests());
            List<EntityReference> updatedTests = listOrEmpty(updated.getTests());
            recordChange(UPDATE_FIELDS, origTests, updatedTests);
          });
      compareAndUpdate(
          "testCaseResultSummary",
          () -> {
            List<ResultSummary> origTestCaseResultSummary =
                listOrEmpty(original.getTestCaseResultSummary());
            List<ResultSummary> updatedTestCaseResultSummary =
                listOrEmpty(updated.getTestCaseResultSummary());
            recordChange(
                "testCaseResultSummary", origTestCaseResultSummary, updatedTestCaseResultSummary);
          });
      compareAndUpdate(
          "dataContract",
          () ->
              recordChange("dataContract", original.getDataContract(), updated.getDataContract()));
    }
  }
}

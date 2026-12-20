package org.openmetadata.service.resources.dqtests;

import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE;
import static org.openmetadata.schema.type.Include.ALL;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.tests.BundleSuiteBulkAddRequest;
import org.openmetadata.schema.api.tests.BundleSuiteBulkAddRequestBulkAll;
import org.openmetadata.schema.api.tests.BundleSuiteBulkAddRequestBulkByIds;
import org.openmetadata.schema.api.tests.BundleSuiteBulkRemoveRequest;
import org.openmetadata.schema.api.tests.CreateLogicalTestCases;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.Filter;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestCaseResult;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.BulkCreateConflictPolicy;
import org.openmetadata.schema.type.BulkCreateResult;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.csv.CsvAsyncJob;
import org.openmetadata.service.csv.CsvAsyncJobArgs;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.TestCaseResourceContext;
import org.openmetadata.service.util.CSVExportResponse;
import org.openmetadata.service.util.EntityETag;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.JsonPatchUtils;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.RestUtil.DeleteResponse;
import org.openmetadata.service.util.RestUtil.MaskedEntity;
import org.openmetadata.service.util.RestUtil.PatchResponse;
import org.openmetadata.service.util.RestUtil.PutResponse;

@Slf4j
@Path("/v1/dataQuality/testCases")
@Tag(
    name = "Test Cases",
    description =
        "Test case is a test definition to capture data quality tests against tables,"
            + " columns, and other data assets.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "TestCases")
public class TestCaseResource extends EntityResource<TestCase, TestCaseRepository> {
  public static final String COLLECTION_PATH = "/v1/dataQuality/testCases/";
  private static final List<MetadataOperation> VIEW_TESTS_ONLY =
      List.of(MetadataOperation.VIEW_TESTS);
  // The followed tables go into one terms query, which Elasticsearch refuses past
  // index.max_terms_count (65,536 by default): the read stops well short of it
  // (ADR:2026-12-16-data-quality-followed-filter-reads-at-most-10000-tables).
  static final int MAX_FOLLOWED_TABLES = 10_000;
  private final TestCaseMapper mapper = new TestCaseMapper();
  private final TestCaseResultMapper testCaseResultMapper = new TestCaseResultMapper();
  static final String FIELDS =
      "owners,reviewers,entityStatus,testSuite,testDefinition,testSuites,incidentId,incidentStatus,domains,tags,followers,dataProducts";
  // dataQualityDimension stays excluded for documents indexed before the rename: they hold it as a
  // string, which fails to deserialize into the EntityReference until testCase is reindexed.
  static final String SEARCH_FIELDS_EXCLUDE =
      "testPlatforms,table,database,databaseSchema,service,testSuite,dataQualityDimension,dataQualityDimensionName,testCaseType,originEntityFQN,followers";

  @Override
  public TestCase addHref(UriInfo uriInfo, TestCase test) {
    super.addHref(uriInfo, test);
    Entity.withHref(uriInfo, test.getTestSuite());
    Entity.withHref(uriInfo, test.getTestDefinition());
    return test;
  }

  public TestCaseResource(Authorizer authorizer, Limits limits) {
    super(Entity.TEST_CASE, authorizer, limits);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation("testSuite,testDefinition", MetadataOperation.VIEW_BASIC);
    // EditStatus governs the Incident Manager (test case resolution status, severity and incident
    // assignment). It is advertised separately from EditTests/EditAll so that a role can grant
    // incident management without granting edit rights on the test case itself.
    // The failed-rows sample DELETE authorizes DeleteTestCaseFailedRowsSample by name, and EditAll
    // does not subsume it (ADR:2026-11-22-deleting-a-failed-rows-sample-is-its-own-grant).
    // Advertising it lets policies grant it on testCase and lets the permissions API evaluate it
    // per test case, owners included.
    return listOf(
        MetadataOperation.EDIT_STATUS, MetadataOperation.DELETE_TEST_CASE_FAILED_ROWS_SAMPLE);
  }

  /**
   * A listed test case is authorized as its item endpoint authorizes it: ViewTests on the entity it
   * tests. The test suite a listing names does not stand in for its rows, since a logical suite
   * spans many tables, and each tested entity on a page is decided once.
   */
  @Override
  protected RowAuthorization<TestCase> rowAuthorization(Fields fields) {
    return new RowAuthorization<>(Entity.TABLE, VIEW_TESTS_ONLY, this::withViewableTests);
  }

  private List<TestCase> withViewableTests(SecurityContext securityContext, List<TestCase> rows) {
    Map<EntityLink, Boolean> testsViewable = new HashMap<>();
    return rows.stream()
        .filter(
            row ->
                testsViewable.computeIfAbsent(
                    testedEntity(row), tested -> mayViewTestsOf(securityContext, tested)))
        .toList();
  }

  private boolean mayViewTestsOf(SecurityContext securityContext, EntityLink tested) {
    return viewPermissionFilter.isPermitted(
        securityContext,
        Entity.TABLE,
        VIEW_TESTS_ONLY,
        TestCaseResourceContext.builder().entityLink(tested).build());
  }

  /** The entity a test case tests, without the column a column test names. */
  private static EntityLink testedEntity(TestCase testCase) {
    EntityLink link = EntityLink.parse(testCase.getEntityLink());
    return new EntityLink(link.getEntityType(), link.getEntityFQN());
  }

  public static class TestCaseList extends ResultList<TestCase> {
    /* Required for serde */
  }

  public static class TestCaseResultList extends ResultList<TestCaseResult> {
    /* Required for serde */
  }

  @GET
  @Operation(
      operationId = "listTestCases",
      summary = "List test cases",
      description =
          "Get a list of test. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params."
              + "Use the `testSuite` field to get the Basic Test Suite linked to this test case "
              + "or use the `testSuites` field to list test suites (Basic and Logical) linked.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of test definitions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCaseResource.TestCaseList.class)))
      })
  public ResultList<TestCase> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(description = "Limit the number tests returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limitParam,
      @Parameter(
              description = "Returns list of tests before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of tests after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description = "Return list of tests by entity link",
              schema =
                  @Schema(type = "string", example = "<E#/{entityType}/{entityFQN}/{fieldName}>"))
          @QueryParam("entityLink")
          String entityLink,
      @Parameter(
              description = "Return list of tests by column names",
              schema = @Schema(type = "string", example = "{columnName}"))
          @QueryParam("columnName")
          String columnName,
      @Parameter(
              description = "Return list of tests by entity FQN",
              schema =
                  @Schema(
                      type = "string",
                      example =
                          "{serviceName}.{databaseName}.{schemaName}.{tableName}.{columnName}"))
          @QueryParam("entityFQN")
          String entityFQN,
      @Parameter(
              description = "Returns list of tests filtered by the testSuite id",
              schema = @Schema(type = "uuid"))
          @QueryParam("testSuiteId")
          UUID testSuiteId,
      @Parameter(
              description = "Include all the tests at the entity level",
              schema = @Schema(type = "boolean"))
          @QueryParam("includeAllTests")
          @DefaultValue("false")
          Boolean includeAllTests,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description = "Filter test case by status",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"Success", "Failed", "Aborted", "Queued"}))
          @QueryParam("testCaseStatus")
          String status,
      @Parameter(
              description = "Filter for test case type (e.g. column, table, all",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"column", "table", "all"}))
          @QueryParam("testCaseType")
          @DefaultValue("all")
          String type,
      @Parameter(
              description = "Filter test cases by the user who created them",
              schema = @Schema(type = "string"))
          @QueryParam("createdBy")
          String createdBy) {
    ListFilter filter =
        new ListFilter(include)
            .addQueryParam("testSuiteId", !nullOrEmpty(testSuiteId) ? testSuiteId.toString() : null)
            .addQueryParam("includeAllTests", includeAllTests.toString())
            .addQueryParam("testCaseStatus", status)
            .addQueryParam("testCaseType", type)
            .addQueryParam("entityFQN", entityFQN)
            .addQueryParam("createdBy", createdBy)
            .addQueryParam("columnName", columnName);
    List<AuthRequest> authRequests = new ArrayList<>();
    ResourceContextInterface testCaseRC = TestCaseResourceContext.builder().build();
    OperationContext testCaseOperationContext =
        new OperationContext(Entity.TEST_CASE, MetadataOperation.VIEW_BASIC);
    authRequests.add(new AuthRequest(testCaseOperationContext, testCaseRC));

    if (!nullOrEmpty(entityLink)) {
      ResourceContextInterface tableRC = getResourceContext(entityLink, filter);
      OperationContext tableOperationContext =
          new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
      authRequests.add(new AuthRequest(tableOperationContext, tableRC));
    }
    if (!nullOrEmpty(entityFQN)) {
      // Hardcode to TABLE entity since tests are only defined on tables and columns for now
      // TODO: Make this dynamic when tests can be defined on other entity types
      ResourceContextInterface entityRC =
          TestCaseResourceContext.builder().entityFQN(entityFQN).entityType(Entity.TABLE).build();
      OperationContext operationContext =
          new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
      authRequests.add(new AuthRequest(operationContext, entityRC));
    }
    if (!nullOrEmpty(testSuiteId)) {
      ResourceContextInterface testSuiteRC =
          TestCaseResourceContext.builder().testSuiteId(testSuiteId).build();
      OperationContext operationContext =
          new OperationContext(Entity.TEST_SUITE, MetadataOperation.VIEW_BASIC);
      authRequests.add(new AuthRequest(operationContext, testSuiteRC));
    }
    Fields fields = getFields(fieldsParam);

    ResultList<TestCase> tests =
        super.listInternal(
            uriInfo, securityContext, fields, filter, limitParam, before, after, authRequests);
    return PIIMasker.getTestCases(tests, authorizer, securityContext);
  }

  @GET
  @Path("/search/list")
  @Operation(
      operationId = "listTestCasesFromSearchService",
      summary = "List test cases using search service",
      description =
          "Get a list of test cases using the search service. Use `fields` "
              + "parameter to get only necessary fields. Use offset/limit pagination to limit the number "
              + "entries in the list using `limit` and `offset` query params."
              + "Use the `testSuite` field to get the Basic Test Suite linked to this test case "
              + "or use the `testSuites` field to list test suites (Basic and Logical) linked.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of test cases",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCaseResource.TestCaseList.class)))
      })
  public ResultList<TestCase> listFromSearch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(description = "Limit the number tests returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limit,
      @Parameter(
              description = "Returns list of tests after this offset",
              schema = @Schema(type = "string"))
          @QueryParam("offset")
          @DefaultValue("0")
          @Min(value = 0, message = "must be greater than or equal to 0")
          int offset,
      @Parameter(
              description = "Return list of tests by entity link",
              schema =
                  @Schema(type = "string", example = "<E#/{entityType}/{entityFQN}/{fieldName}>"))
          @QueryParam("entityLink")
          String entityLink,
      @Parameter(
              description = "Returns list of tests filtered by a testSuite id",
              schema = @Schema(type = "string"))
          @QueryParam("testSuiteId")
          UUID testSuiteId,
      @Parameter(
              description = "Include all the tests at the entity level",
              schema = @Schema(type = "boolean"))
          @QueryParam("includeAllTests")
          @DefaultValue("false")
          Boolean includeAllTests,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Filter test case by status. Can be repeated or comma separated to filter on "
                      + "several statuses at once (e.g. `testCaseStatus=Failed&testCaseStatus=Aborted`), "
                      + "in which case test cases matching any of the statuses are returned. "
                      + "Values are matched case insensitively",
              array =
                  @ArraySchema(
                      schema =
                          @Schema(
                              type = "string",
                              allowableValues = {"Success", "Failed", "Aborted", "Queued"})))
          @QueryParam("testCaseStatus")
          List<String> statuses,
      @Parameter(
              description = "Filter for test case type (e.g. column, table, all)",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"column", "table", "all"}))
          @QueryParam("testCaseType")
          @DefaultValue("all")
          String type,
      @Parameter(
              description = "Filter for test case by source (e.g. OpenMetadata, dbt, etc.)",
              schema = @Schema(type = "string"))
          @QueryParam("testPlatforms")
          String testPlatforms,
      @Parameter(
              description =
                  "Filter for test case by data quality dimension (e.g. OpenMetadata, dbt, etc.)",
              schema = @Schema(type = "string"))
          @QueryParam("dataQualityDimension")
          String dataQualityDimension,
      @Parameter(
              description =
                  "Parameter used to filter (inclusive) the test cases by the last execution timestamp (in milliseconds). Must be used in conjunction with `endTimestamp`",
              schema = @Schema(type = "long"))
          @QueryParam("startTimestamp")
          Long startTimestamp,
      @Parameter(
              description =
                  "Parameter used to filter (inclusive) the test cases by the last execution timestamp (in milliseconds). Must be used in conjunction with `startTimestamp`",
              schema = @Schema(type = "long"))
          @QueryParam("endTimestamp")
          Long endTimestamp,
      @Parameter(
              description = "Field used to sort the test cases listing",
              schema = @Schema(type = "string"))
          @QueryParam("sortField")
          String sortField,
      @Parameter(
              description =
                  "Set this field if your mapping is nested and you want to sort on a nested field",
              schema = @Schema(type = "string"))
          @QueryParam("sortNestedPath")
          String sortNestedPath,
      @Parameter(
              description =
                  "Set this field if your mapping is nested and you want to sort on a nested field",
              schema = @Schema(type = "string", example = "min,max,avg,sum,median"))
          @QueryParam("sortNestedMode")
          String sortNestedMode,
      @Parameter(
              description = "Sort type",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"asc", "desc"}))
          @QueryParam("sortType")
          @DefaultValue("desc")
          String sortType,
      @Parameter(
              description = "Return only required fields in the response",
              schema = @Schema(type = "string"))
          @QueryParam("includeFields")
          String includeFields,
      @Parameter(description = "domain filter to use in list", schema = @Schema(type = "string"))
          @QueryParam("domain")
          String domain,
      @Parameter(description = "owner filter to use in list", schema = @Schema(type = "string"))
          @QueryParam("owner")
          String owner,
      @Parameter(description = "tags filter to use in list", schema = @Schema(type = "string"))
          @QueryParam("tags")
          String tags,
      @Parameter(description = "tier filter to use in list", schema = @Schema(type = "string"))
          @QueryParam("tier")
          String tier,
      @Parameter(description = "service filter to use in list", schema = @Schema(type = "string"))
          @QueryParam("serviceName")
          String serviceName,
      @Parameter(
              description = "search query term to use in list",
              schema = @Schema(type = "string"))
          @QueryParam("q")
          String q,
      @Parameter(
              description = "raw elasticsearch query to use in list",
              schema = @Schema(type = "string"))
          @QueryParam("queryString")
          String queryString,
      @Parameter(
              description = "Filter test cases by the user who created them",
              schema = @Schema(type = "string"))
          @QueryParam("createdBy")
          String createdBy,
      @Parameter(
              description =
                  "Filter test cases on the tables a user follows. Only the first "
                      + MAX_FOLLOWED_TABLES
                      + " followed tables are considered.",
              schema = @Schema(type = "string"))
          @QueryParam("followedBy")
          String followedBy,
      @Parameter(
              description = "Return list of tests by column names",
              schema = @Schema(type = "string", example = "{columnName}"))
          @QueryParam("columnName")
          String columnName,
      @Parameter(
              description = "data product filter to use in list",
              schema = @Schema(type = "string"))
          @QueryParam("dataProductFqn")
          String dataProductFqn,
      @Parameter(
              description =
                  "Filter test cases by the fully qualified name of their test definition",
              schema = @Schema(type = "string"))
          @QueryParam("testDefinition")
          String testDefinition)
      throws IOException {
    validateTimestamps(startTimestamp, endTimestamp);

    String searchTerm = q;
    SearchSortFilter searchSortFilter =
        new SearchSortFilter(sortField, sortType, sortNestedPath, sortNestedMode);
    SearchListFilter searchListFilter =
        buildSearchListFilter(
            include,
            !nullOrEmpty(testSuiteId) ? testSuiteId.toString() : null,
            includeAllTests,
            validateTestCaseStatuses(statuses),
            type,
            testPlatforms,
            dataQualityDimension,
            searchTerm,
            includeFields,
            domain,
            tags,
            tier,
            serviceName,
            createdBy,
            owner,
            followedBy,
            startTimestamp,
            endTimestamp,
            columnName,
            dataProductFqn);
    searchListFilter.addQueryParam("testDefinition", testDefinition);

    // Execute search
    return executeTestCaseSearch(
        uriInfo,
        securityContext,
        fieldsParam,
        entityLink,
        testSuiteId,
        searchListFilter,
        searchSortFilter,
        limit,
        offset,
        searchTerm,
        queryString);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllTestCaseVersion",
      summary = "List test case versions",
      description = "Get a list of all the versions of a testCases identified by `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of test versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    ResourceContextInterface resourceContext = TestCaseResourceContext.builder().id(id).build();

    // Override OperationContext to change the entity to table and operation from VIEW_ALL to
    // VIEW_TESTS
    OperationContext operationContext =
        new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
    return super.listVersionsInternal(securityContext, id, operationContext, resourceContext);
  }

  @GET
  @Path("/{id}")
  @Operation(
      summary = "Get a test case by Id",
      description = "Get a TestCase by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The TestCases",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class))),
        @ApiResponse(responseCode = "404", description = "Test for instance {id} is not found")
      })
  public TestCase get(
      @Context UriInfo uriInfo,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Per-relation include control. Format: field:value,field2:value2. "
                      + "Example: owners:non-deleted,followers:all. "
                      + "Valid values: all, deleted, non-deleted. "
                      + "If not specified for a field, uses the entity's include value.",
              schema = @Schema(type = "string", example = "owners:non-deleted,followers:all"))
          @QueryParam("includeRelations")
          String includeRelations) {
    Fields fields = getFields(fieldsParam);
    OperationContext operationContext =
        new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
    ResourceContextInterface resourceContext = TestCaseResourceContext.builder().id(id).build();
    RelationIncludes relationIncludes = new RelationIncludes(include, includeRelations);
    return PIIMasker.getTestCase(
        getInternal(
            uriInfo,
            securityContext,
            id,
            fields,
            relationIncludes,
            operationContext,
            resourceContext),
        authorizer,
        securityContext);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(
      operationId = "getTestCaseByName",
      summary = "Get a test case by fully qualified name",
      description = "Get a test case by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The TestCase",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class))),
        @ApiResponse(responseCode = "404", description = "Test for instance {fqn} is not found")
      })
  public TestCase getByName(
      @Context UriInfo uriInfo,
      @Parameter(
              description = "Fully qualified name of the test case",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Per-relation include control. Format: field:value,field2:value2. "
                      + "Example: owners:non-deleted,followers:all. "
                      + "Valid values: all, deleted, non-deleted. "
                      + "If not specified for a field, uses the entity's include value.",
              schema = @Schema(type = "string", example = "owners:non-deleted,followers:all"))
          @QueryParam("includeRelations")
          String includeRelations) {
    Fields fields = getFields(fieldsParam);
    OperationContext operationContext =
        new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
    ResourceContextInterface resourceContext = TestCaseResourceContext.builder().name(fqn).build();
    RelationIncludes relationIncludes = new RelationIncludes(include, includeRelations);
    return PIIMasker.getTestCase(
        getByNameInternal(
            uriInfo,
            securityContext,
            fqn,
            fields,
            relationIncludes,
            operationContext,
            resourceContext),
        authorizer,
        securityContext);
  }

  @Override
  protected Optional<UnaryOperator<TestCase>> snapshotRedaction(SecurityContext securityContext) {
    return Optional.of(testCase -> PIIMasker.getTestCase(testCase, authorizer, securityContext));
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificTestCaseVersion",
      summary = "Get a version of the test case",
      description = "Get a version of the test case by given `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Test",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Test for instance {id} and version {version} is not found")
      })
  public TestCase getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Test version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    OperationContext operationContext =
        new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
    ResourceContextInterface resourceContext = TestCaseResourceContext.builder().id(id).build();
    return super.getVersionInternal(
        securityContext, id, version, operationContext, resourceContext);
  }

  @POST
  @Operation(
      operationId = "createTestCase",
      summary = "Create a test case",
      description = "Create a test case",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The test",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateTestCase create) {

    EntityLink entityLink = EntityLink.parse(create.getEntityLink());
    TestCase test = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    limits.enforceLimits(
        securityContext,
        new CreateResourceContext<>(entityType, test),
        new OperationContext(Entity.TEST_CASE, MetadataOperation.CREATE_TESTS));

    OperationContext tableOpContext =
        new OperationContext(Entity.TABLE, MetadataOperation.CREATE_TESTS);
    ResourceContextInterface tableResourceContext =
        TestCaseResourceContext.builder().entityLink(entityLink).build();
    OperationContext testCaseOpContext =
        new OperationContext(Entity.TEST_CASE, MetadataOperation.CREATE);
    ResourceContextInterface testCaseResourceContext =
        new CreateResourceContext<>(entityType, test);
    TestCaseResourceContext.builder().name(test.getName()).build();

    List<AuthRequest> requests =
        List.of(
            new AuthRequest(tableOpContext, tableResourceContext),
            new AuthRequest(testCaseOpContext, testCaseResourceContext));
    authorizer.authorizeRequests(securityContext, requests, AuthorizationLogic.ANY);
    test = addHref(uriInfo, repository.create(uriInfo, test));
    return Response.created(test.getHref()).entity(test).build();
  }

  @POST
  @Path("/createMany")
  @Operation(
      operationId = "createManyTestCase",
      summary = "Create multiple test cases at once",
      description =
          "Create up to 100 test cases and return an ordered outcome for every input, with created,"
              + " skipped, and failed counts when onConflict is specified. Without onConflict, the"
              + " legacy created-entity array and validation errors are preserved. onConflict=skip"
              + " skips existing and repeated"
              + " FQNs; onConflict=fail reports them as failed. Both policies create other valid"
              + " inputs and preserve existing and soft-deleted tests. Validation failures include"
              + " a reason and message. Unexpected server failures remain HTTP errors.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description =
                "Per-input outcomes when onConflict is specified; otherwise newly created entities",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(oneOf = {BulkCreateResult.class, TestCase[].class}))),
        @ApiResponse(responseCode = "400", description = "Bad request"),
        @ApiResponse(
            responseCode = "413",
            description = "Request entity too large (more than 100 test cases)")
      })
  public Response createMany(
      @Context SecurityContext securityContext,
      @NotNull @Valid List<@NotNull CreateTestCase> createTestCases,
      @Parameter(
              description =
                  "Opt into per-input outcomes; conflicts skip or fail while other inputs continue.",
              schema = @Schema(implementation = BulkCreateConflictPolicy.class))
          @QueryParam("onConflict")
          String onConflict) {
    final BulkCreateConflictPolicy conflictPolicy =
        onConflict == null ? null : BulkCreateConflictPolicy.fromValue(onConflict);
    Set<String> entityLinks =
        createTestCases.stream().map(CreateTestCase::getEntityLink).collect(Collectors.toSet());

    OperationContext operationContext = new OperationContext(entityType, MetadataOperation.CREATE);
    OperationContext tableOpContext =
        new OperationContext(Entity.TABLE, MetadataOperation.CREATE_TESTS);

    entityLinks.forEach(
        link -> {
          EntityLink entityLink = EntityLink.parse(link);
          ResourceContextInterface tableResourceContext =
              TestCaseResourceContext.builder().entityLink(entityLink).build();
          ResourceContextInterface resourceContext =
              TestCaseResourceContext.builder().entityLink(entityLink).build();
          authorizer.authorizeRequests(
              securityContext,
              List.of(
                  new AuthRequest(tableOpContext, tableResourceContext),
                  new AuthRequest(operationContext, resourceContext)),
              AuthorizationLogic.ANY);
        });

    limits.enforceBulkSizeLimit(entityType, createTestCases.size());

    final Function<CreateTestCase, TestCase> toEntity =
        create -> {
          final TestCase test =
              mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
          limits.enforceLimits(
              securityContext,
              new CreateResourceContext<>(entityType, test),
              new OperationContext(Entity.TEST_CASE, MetadataOperation.EDIT_TESTS));
          return test;
        };
    return Response.ok(
            conflictPolicy == null
                ? repository.createMany(null, createTestCases.stream().map(toEntity).toList())
                : repository.createMany(createTestCases, toEntity, conflictPolicy))
        .build();
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchTest",
      summary = "Update a test case",
      description = "Update an existing test using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    OperationContext tableOpContext =
        new OperationContext(Entity.TABLE, MetadataOperation.EDIT_TESTS);
    ResourceContextInterface tableRC = TestCaseResourceContext.builder().id(id).build();

    ResourceContextInterface testCaseRC =
        getResourceContextById(id, ResourceContextInterface.Operation.PATCH);
    TestCase stored = (TestCase) testCaseRC.getEntity();
    AuthRequest tableRequest = new AuthRequest(tableOpContext, tableRC);
    if (JsonPatchUtils.touchedLocations(patch).stream()
        .anyMatch(
            location ->
                JsonPatchUtils.getMetadataOperation(location, Entity.TEST_CASE)
                    == MetadataOperation.EDIT_TAGS)) {
      // Tag operation discovery applies the patch to stored data and can fail before the write.
      authorizer.authorizeRequests(
          securityContext,
          List.of(
              new AuthRequest(
                  new OperationContext(Entity.TABLE, MetadataOperation.EDIT_TESTS), tableRC),
              new AuthRequest(
                  new OperationContext(Entity.TEST_CASE, MetadataOperation.EDIT_ALL), testCaseRC)),
          AuthorizationLogic.ANY);
    }
    OperationContext testCaseOpContext =
        new OperationContext(
            Entity.TEST_CASE, TestCaseWriteAuthRequests.patchOperations(stored, patch));

    List<AuthRequest> requests =
        List.of(tableRequest, new AuthRequest(testCaseOpContext, testCaseRC));
    authorizer.authorizeRequests(securityContext, requests, AuthorizationLogic.ANY);
    PatchResponse<TestCase> response =
        repository.patch(
            uriInfo,
            id,
            securityContext.getUserPrincipal().getName(),
            patch,
            null,
            EntityETag.generateWeakETag(stored),
            ImpersonationContext.getImpersonatedBy());
    boolean emptyPatch = patch.toJsonArray().isEmpty();
    if (!emptyPatch
        && response.entity().getTestCaseResult() != null
        && response.entity().getTestCaseResult().getTestCaseStatus() == TestCaseStatus.Success) {
      repository.deleteTestCaseFailedRowsSample(id);
    }
    addHref(uriInfo, response.entity());
    Response result = response.toResponse();
    if (PIIMasker.shouldMaskTestCase(response.entity(), authorizer, securityContext)) {
      TestCase masked =
          PIIMasker.maskTestCase(JsonUtils.deepCopy(response.entity(), TestCase.class));
      result =
          Response.fromResponse(result)
              .entity(new MaskedEntity<>(response.entity(), masked))
              .build();
    }
    return result;
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateTest",
      summary = "Update test case",
      description = "Create a TestCase, it it does not exist or update an existing TestCase.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated testCase.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class)))
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateTestCase create) {
    String user = securityContext.getUserPrincipal().getName();
    TestCase test = mapper.createToEntity(create, user);
    // Only the FQN before authorizing: prepare creates the table's test suite if it is missing.
    repository.setFullyQualifiedName(test);
    TestCase stored =
        TestCaseWriteAuthRequests.loadStoredForUpdate(repository, test.getFullyQualifiedName());
    authorizer.authorizeRequests(
        securityContext, createOrUpdateRequests(stored, test), AuthorizationLogic.ANY);
    PutResponse<TestCase> response;
    if (stored != null) {
      repository.prepareInternal(test, stored);
      response = repository.updateIfCurrent(uriInfo, stored, test, user);
    } else {
      TestCase created =
          repository.create(uriInfo, test, user, ImpersonationContext.getImpersonatedBy());
      response = new PutResponse<>(Response.Status.CREATED, created, ENTITY_CREATED);
    }
    addHref(uriInfo, response.getEntity());
    return response.toResponse();
  }

  /**
   * A new test case is checked as a create, an existing one as an update against the snapshot that
   * will be saved. AuthorizationLogic.ANY evaluates every request, so a new test case must not get
   * the update requests.
   */
  private List<AuthRequest> createOrUpdateRequests(TestCase stored, TestCase test) {
    return stored != null
        ? TestCaseWriteAuthRequests.forUpdate(stored, test)
        : TestCaseWriteAuthRequests.forCreate(test);
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteTestCase",
      summary = "Delete a test case by Id",
      description = "Delete a test case by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Test case for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @DefaultValue("false")
          @QueryParam("recursive")
          boolean recursive,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteTestCaseAsync",
      summary = "Asynchronously delete a test case by Id",
      description = "Asynchronously delete a test case by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Test case for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @DefaultValue("false")
          @QueryParam("recursive")
          boolean recursive,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteTestCaseByName",
      summary = "Delete a test case by fully qualified name",
      description = "Delete a testCase by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "TestCase for instance {fqn} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @DefaultValue("false")
          @QueryParam("recursive")
          boolean recursive,
      @Parameter(
              description = "Fully qualified name of the test case",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    ResourceContextInterface resourceContext = TestCaseResourceContext.builder().name(fqn).build();
    OperationContext operationContext =
        new OperationContext(Entity.TEST_CASE, MetadataOperation.DELETE);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    return deleteByName(uriInfo, securityContext, fqn, recursive, hardDelete);
  }

  @DELETE
  @Path("/logicalTestCases/{testSuiteId}/{id}")
  @Operation(
      operationId = "deleteLogicalTestCase",
      summary = "Delete a logical test case by Id from a test suite",
      description = "Delete a logical test case by `Id` a test suite.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "Logical test case for instance {id} is not found")
      })
  public Response deleteLogicalTestCase(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("testSuiteId") UUID testSuiteId,
      @PathParam("id") UUID id) {

    TestSuite testSuite =
        Entity.getEntity(Entity.TEST_SUITE, testSuiteId, "domains,owners", null, false);

    authorizeLogicalTestCaseDeletion(securityContext, testSuite, List.of(id));

    DeleteResponse<TestCase> response =
        repository.deleteTestCaseFromLogicalTestSuite(testSuiteId, id);
    return response.toResponse();
  }

  @POST
  @Path("/logicalTestCases/bulk/remove")
  @Operation(
      operationId = "removeManyTestCasesFromBundleTestSuite",
      summary = "Remove test cases from a logical test suite",
      description =
          "Remove a list of test cases from a logical test suite. Ids the suite does not contain "
              + "are ignored.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully removed the test cases from the logical test suite.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestSuite.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Test suite for instance {testSuiteId} is not found")
      })
  public Response removeManyTestCasesFromBundleTestSuite(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid BundleSuiteBulkRemoveRequest bundleSuiteBulkRemoveRequest) {

    TestSuite testSuite =
        Entity.getEntity(
            Entity.TEST_SUITE,
            bundleSuiteBulkRemoveRequest.getTestSuiteId(),
            "domains,owners",
            null,
            false);

    // Ids the suite does not contain are ignored rather than rejected, so authorization is scoped
    // to the memberships that are really going to be removed. Authorizing every requested id would
    // let one id that is absent, already removed, or simply not readable by the caller fail the
    // whole request for callers who rely on per test case delete permission.
    List<UUID> testCaseIds =
        repository.getLogicalTestSuiteMemberIds(
            testSuite.getId(), listOrEmpty(bundleSuiteBulkRemoveRequest.getTestCaseIds()));
    authorizeLogicalTestCaseDeletion(securityContext, testSuite, testCaseIds);

    if (testCaseIds.isEmpty()) {
      return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, ENTITY_NO_CHANGE)
          .toResponse();
    }
    return repository.deleteTestCasesFromLogicalTestSuite(testSuite, testCaseIds).toResponse();
  }

  private void authorizeLogicalTestCaseDeletion(
      SecurityContext securityContext, TestSuite testSuite, List<UUID> testCaseIds) {
    OperationContext testCaseDeleteOpContext =
        new OperationContext(Entity.TEST_CASE, MetadataOperation.DELETE);

    ResourceContextInterface testSuiteRC =
        TestCaseResourceContext.builder().entity(testSuite).build();
    OperationContext testSuiteEditAllOpContext =
        new OperationContext(Entity.TEST_SUITE, MetadataOperation.EDIT_ALL);
    AuthRequest testSuiteEditAllRequest = new AuthRequest(testSuiteEditAllOpContext, testSuiteRC);

    if (testCaseIds.isEmpty()) {
      authorizer.authorizeRequests(
          securityContext, List.of(testSuiteEditAllRequest), AuthorizationLogic.ANY);
      return;
    }

    // Each test case is checked on its own: the caller either can delete that test case or can
    // edit the suite it is being removed from
    for (UUID testCaseId : testCaseIds) {
      List<AuthRequest> requests =
          List.of(
              testSuiteEditAllRequest,
              new AuthRequest(
                  testCaseDeleteOpContext,
                  TestCaseResourceContext.builder().id(testCaseId).build()));
      authorizer.authorizeRequests(securityContext, requests, AuthorizationLogic.ANY);
    }
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted test case",
      description = "Restore a soft deleted test case.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the Chart ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class)))
      })
  public Response restoreTestCase(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  @PUT
  @Path("/{id}/failedRowsSample")
  @Operation(
      operationId = "addFailedRowsSample",
      summary = "Add failed rows sample data",
      description = "Add a sample of failed rows for this test case.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the test case with failed rows sample data.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class))),
        @ApiResponse(
            responseCode = "400",
            description =
                "Failed rows can only be added to a test case whose latest result has failed rows.")
      })
  public TestCase addFailedRowsData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Valid TableData tableData,
      @DefaultValue("true") @QueryParam("validate") boolean validate) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_TESTS);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    TestCase testCase = repository.find(id, Include.NON_DELETED);
    repository.setFields(
        testCase, new Fields(Set.of("testCaseResult")), RelationIncludes.fromInclude(ALL));
    if (!hasFailedRows(testCase.getTestCaseResult())) {
      throw new IllegalArgumentException(
          "Failed rows can only be added to a test case whose latest result has failed rows.");
    }
    return addHref(uriInfo, repository.addFailedRowsSample(testCase, tableData, validate));
  }

  @PUT
  @Path("/{id}/inspectionQuery")
  @Operation(
      operationId = "addInspectionQuery",
      summary = "Add inspection query data",
      description = "Add an inspection query for this test case.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the test case with an inspection query.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestCase.class)))
      })
  public TestCase addInspectionQuery(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the test case", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Valid String query) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_TESTS);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    return addHref(uriInfo, repository.addInspectionQuery(uriInfo, id, query));
  }

  @GET
  @Path("/{id}/failedRowsSample")
  @Operation(
      operationId = "getFailedRowsSample",
      summary = "Get failed rows sample data",
      description = "Get a sample of failed rows for this test case.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully retrieved the test case with failed rows sample data.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableData.class)))
      })
  public TableData getFailedRowsData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_TEST_CASE_FAILED_ROWS_SAMPLE);
    ResourceContext<?> resourceContext = getResourceContextById(id);
    TestCase testCase = repository.find(id, Include.NON_DELETED);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    boolean authorizePII = authorizer.authorizePII(securityContext, resourceContext.getOwners());
    return repository.getSampleData(testCase, authorizePII);
  }

  @DELETE
  @Path("/{id}/failedRowsSample")
  @Operation(
      operationId = "deleteFailedRowsSample",
      summary = "Delete failed rows sample data",
      description = "Delete a sample of failed rows for this test case.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "Failed rows sample data for test case {id} is not found.")
      })
  public Response deleteFailedRowsData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.DELETE_TEST_CASE_FAILED_ROWS_SAMPLE);
    ResourceContext<?> resourceContext = getResourceContextById(id);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    RestUtil.DeleteResponse<TableData> response = repository.deleteTestCaseFailedRowsSample(id);
    return response.toResponse();
  }

  @PUT
  @Path("/logicalTestCases")
  @Operation(
      operationId = "addTestCasesToBundleTestSuite",
      summary = "Add test cases to a logical test suite",
      description = "Add test cases to a logical test suite.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully added test cases to the logical test suite.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestSuite.class)))
      })
  public Response addTestCasesToLogicalTestSuite(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateLogicalTestCases createLogicalTestCases) {

    // don't get entity from cache as test result summary may be stale
    // Fetch with domains and owners fields to ensure proper authorization
    TestSuite testSuite =
        Entity.getEntity(
            Entity.TEST_SUITE,
            createLogicalTestCases.getTestSuiteId(),
            "domains,owners",
            null,
            false);

    validateTestSuiteOps(testSuite, securityContext);
    List<UUID> testCaseIds = createLogicalTestCases.getTestCaseIds();

    if (testCaseIds == null || testCaseIds.isEmpty()) {
      return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, ENTITY_NO_CHANGE)
          .toResponse();
    }

    int existingTestCaseCount = repository.getTestCaseCount(testCaseIds);
    if (existingTestCaseCount != testCaseIds.size()) {
      throw new IllegalArgumentException(
          "You are trying to add one or more test cases that do not exist.");
    }
    return Response.fromResponse(
            repository.addTestCasesToLogicalTestSuite(testSuite, testCaseIds).toResponse())
        .header("Deprecation", "true")
        .header(
            "Sunset",
            "This endpoint will be removed in version 2.0. "
                + "Use PUT /api/v1/dataQuality/testCases/logicalTestCases/bulk instead.")
        .build();
  }

  @PUT
  @Path("/logicalTestCases/bulk")
  @Operation(
      operationId = "addManyTestCasesToBundleTestSuite",
      summary = "Add test cases to a logical test suite",
      description = "Add test cases to a logical test suite.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully added test cases to the logical test suite.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestSuite.class)))
      })
  public Response addManyTestCasesToBundleTestSuite(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid BundleSuiteBulkAddRequest bundleSuiteBulkAddRequest) {

    TestSuite testSuite =
        Entity.getEntity(
            Entity.TEST_SUITE,
            bundleSuiteBulkAddRequest.getTestSuiteId(),
            "domains,owners",
            null,
            false);

    validateTestSuiteOps(testSuite, securityContext);
    BundleSuiteBulkAddRequest.Mode mode = bundleSuiteBulkAddRequest.getMode();
    if (mode.equals(BundleSuiteBulkAddRequest.Mode.IDS)) {
      BundleSuiteBulkAddRequestBulkByIds bulkByIds =
          JsonUtils.convertValue(
              bundleSuiteBulkAddRequest.getSelection(), BundleSuiteBulkAddRequestBulkByIds.class);
      List<UUID> testCaseIds = bulkByIds.getIds();
      if (testCaseIds == null || testCaseIds.isEmpty()) {
        return new RestUtil.PutResponse<>(Response.Status.OK, testSuite, ENTITY_NO_CHANGE)
            .toResponse();
      }
      int existingTestCaseCount = repository.getTestCaseCount(testCaseIds);
      if (existingTestCaseCount != testCaseIds.size()) {
        throw new IllegalArgumentException(
            "You are trying to add one or more test cases that do not exist.");
      }
      return repository.addTestCasesToLogicalTestSuite(testSuite, testCaseIds).toResponse();
    }

    BundleSuiteBulkAddRequestBulkAll bulkAll =
        JsonUtils.convertValue(
            bundleSuiteBulkAddRequest.getSelection(), BundleSuiteBulkAddRequestBulkAll.class);
    Filter filter = bulkAll.getFilter();
    if (hasSearchCriteria(filter)) {
      return addFilteredTestCasesToBundleSuite(testSuite, filter).toResponse();
    }
    return repository
        .addAllTestCasesToLogicalTestSuite(testSuite, getExcludedIdsFromSelection(bulkAll))
        .toResponse();
  }

  @GET
  @Path("/name/{name}/export")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportTestCases",
      summary = "Export test cases in CSV format",
      description =
          "Export test cases in CSV format. You can export test cases at different levels:\n"
              + "- Table level: Provide table FQN to export test cases for that table\n"
              + "- Test suite level: Provide test suite FQN to export test cases in that test suite\n"
              + "- Platform-wide: Use '*' to export all test cases across the platform",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported CSV with test cases",
            content =
                @Content(mediaType = "text/plain", schema = @Schema(implementation = String.class)))
      })
  public String exportCsv(
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Name can be table FQN, test suite FQN, or '*' for platform-wide export",
              schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @BeanParam TestCaseExportQuery query)
      throws IOException {
    CsvAsyncJobArgs.TestCaseExportArgs exportArgs = authorizeExport(securityContext, name, query);
    return repository.exportToCsv(
        name, securityContext.getUserPrincipal().getName(), exportArgs, null);
  }

  @GET
  @Path("/name/{name}/exportAsync")
  @Produces(MediaType.APPLICATION_JSON)
  @Valid
  @Operation(
      operationId = "exportTestCasesAsync",
      summary = "Export test cases in CSV format asynchronously",
      description =
          "Export test cases in CSV format asynchronously. You can export test cases at different levels:\n"
              + "- Table level: Provide table FQN to export test cases for that table\n"
              + "- Test suite level: Provide test suite FQN to export test cases in that test suite\n"
              + "- Platform-wide: Use '*' to export all test cases across the platform",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Export initiated successfully",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Response.class)))
      })
  public Response exportCsvAsync(
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Name can be table FQN, test suite FQN, or '*' for platform-wide export",
              schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @BeanParam TestCaseExportQuery query) {
    CsvAsyncJobArgs.TestCaseExportArgs exportArgs = authorizeExport(securityContext, name, query);
    CsvAsyncJob job =
        CsvAsyncJobManager.getInstance()
            .createTestCaseExportJob(
                name, securityContext.getUserPrincipal().getName(), exportArgs);
    CSVExportResponse response =
        new CSVExportResponse(job.getJobId(), "Export initiated successfully.");
    return Response.accepted().entity(response).type(MediaType.APPLICATION_JSON).build();
  }

  private CsvAsyncJobArgs.TestCaseExportArgs authorizeExport(
      SecurityContext securityContext, String name, TestCaseExportQuery query) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextByName(name));
    CsvAsyncJobArgs.TestCaseExportArgs exportArgs = query.toExportArgs();
    repository.validateExportScope(name, exportArgs.getEntityFQN());
    return exportArgs;
  }

  /**
   * Filters and page shared by the sync and async export endpoints, so the two cannot drift. The
   * filters mean what they mean on the test case search listing the Bulk Edit grid is opened from.
   *
   * <p>The getters are for OpenAPI, not callers: swagger only documents a {@code @BeanParam}'s
   * fields as query parameters when Jackson can see them as properties. Without getters the bean
   * is documented as a JSON request body and the filters are missing from the API docs.
   */
  @Getter
  public static final class TestCaseExportQuery {
    @Parameter(
        description =
            "Filter by test case status. Repeat the parameter or pass comma separated values",
        schema =
            @Schema(
                type = "string",
                allowableValues = {"Success", "Failed", "Aborted", "Queued"}))
    @QueryParam("testCaseStatus")
    private List<String> testCaseStatus;

    @Parameter(
        description = "Filter by test case type",
        schema =
            @Schema(
                type = "string",
                allowableValues = {"column", "table", "all"}))
    @QueryParam("testCaseType")
    private String testCaseType;

    @Parameter(
        description =
            "Filter by the FQN of the table or column under test. A table FQN includes its column tests",
        schema = @Schema(type = "string"))
    @QueryParam("entityFQN")
    private String entityFQN;

    @Parameter(
        description = "Filter by entity link. Mutually exclusive with entityFQN",
        schema = @Schema(type = "string", example = "<E#/{entityType}/{entityFQN}/{fieldName}>"))
    @QueryParam("entityLink")
    private String entityLink;

    @Parameter(
        description = "Filter by tag FQNs, comma separated",
        schema = @Schema(type = "string"))
    @QueryParam("tags")
    private String tags;

    @Parameter(description = "Filter by tier tag FQN", schema = @Schema(type = "string"))
    @QueryParam("tier")
    private String tier;

    @Parameter(
        description = "Filter by owner (user or team name). A user also matches their teams",
        schema = @Schema(type = "string"))
    @QueryParam("owner")
    private String owner;

    @Parameter(
        description = "Search text, as on the test case list",
        schema = @Schema(type = "string"))
    @QueryParam("q")
    private String q;

    @Parameter(
        description = "Filter by test platform (e.g. OpenMetadata, dbt), comma separated",
        schema = @Schema(type = "string"))
    @QueryParam("testPlatforms")
    private String testPlatforms;

    @Parameter(
        description = "Filter by data quality dimension name",
        schema = @Schema(type = "string"))
    @QueryParam("dataQualityDimension")
    private String dataQualityDimension;

    @Parameter(description = "Filter by service name", schema = @Schema(type = "string"))
    @QueryParam("serviceName")
    private String serviceName;

    @Parameter(description = "Filter by data product FQN", schema = @Schema(type = "string"))
    @QueryParam("dataProductFqn")
    private String dataProductFqn;

    @Parameter(
        description =
            "Filter (inclusive) by last execution timestamp in milliseconds. Must be used with endTimestamp",
        schema = @Schema(type = "long"))
    @QueryParam("startTimestamp")
    private Long startTimestamp;

    @Parameter(
        description =
            "Filter (inclusive) by last execution timestamp in milliseconds. Must be used with startTimestamp",
        schema = @Schema(type = "long"))
    @QueryParam("endTimestamp")
    private Long endTimestamp;

    // Range-checked in toExportArgs rather than with @Min: the sync endpoint produces text/plain,
    // which the bean-validation error body cannot be written as, turning a 400 into a 500.
    @Parameter(description = "Maximum number of test cases to export (>= 1). Omit to export all")
    @QueryParam("limit")
    private Integer limit;

    @Parameter(description = "Number of matching test cases to skip (>= 0)")
    @DefaultValue("0")
    @QueryParam("offset")
    private int offset;

    private CsvAsyncJobArgs.TestCaseExportArgs toExportArgs() {
      if (limit != null && limit < 1) {
        throw new IllegalArgumentException("limit must be greater than or equal to 1");
      }
      if (offset < 0) {
        throw new IllegalArgumentException("offset must be greater than or equal to 0");
      }
      validateTimestamps(startTimestamp, endTimestamp);
      if (!nullOrEmpty(entityFQN) && !nullOrEmpty(entityLink)) {
        throw new IllegalArgumentException("Use either entityFQN or entityLink, not both");
      }
      String resolvedEntityFQN =
          nullOrEmpty(entityLink)
              ? emptyToNull(entityFQN)
              : EntityLink.parse(entityLink).getFullyQualifiedFieldValue();
      return new CsvAsyncJobArgs.TestCaseExportArgs()
          .setTestCaseStatus(validateTestCaseStatuses(testCaseStatus))
          .setTestCaseType(validateTestCaseType(testCaseType))
          .setEntityFQN(resolvedEntityFQN)
          .setTags(emptyToNull(tags))
          .setTier(emptyToNull(tier))
          .setOwnerIds(resolveUserOrTeamIds(owner, true))
          .setQ(emptyToNull(q))
          .setTestPlatforms(emptyToNull(testPlatforms))
          .setDataQualityDimension(emptyToNull(dataQualityDimension))
          .setServiceName(emptyToNull(serviceName))
          .setDataProductFqn(emptyToNull(dataProductFqn))
          .setStartTimestamp(startTimestamp)
          .setEndTimestamp(endTimestamp)
          .setLimit(limit)
          .setOffset(offset);
    }

    private static String validateTestCaseType(String type) {
      if (nullOrEmpty(type) || TEST_CASE_TYPE_ALL.equals(type)) {
        return null;
      }
      if (!Entity.TABLE.equals(type) && !"column".equals(type)) {
        throw new IllegalArgumentException(
            String.format(
                "Invalid testCaseType '%s'. Allowed values are [column, table, all]", type));
      }
      return type;
    }

    private static String emptyToNull(String value) {
      return nullOrEmpty(value) ? null : value;
    }
  }

  @PUT
  @Path("/name/{name}/import")
  @Consumes(MediaType.TEXT_PLAIN)
  @Produces(MediaType.APPLICATION_JSON)
  @Valid
  @Operation(
      operationId = "importTestCases",
      summary = "Import test cases from CSV",
      description =
          "Import test cases from CSV to create or update test cases. The CSV should follow the test case CSV format.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CsvImportResult.class)))
      })
  public CsvImportResult importCsv(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Name parameter (currently not used, reserved for future use)",
              schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      @Parameter(
              description =
                  "The entity type for which the TestCase are being added (e.g., 'testSuite' or 'table')",
              schema = @Schema(type = "string"))
          @QueryParam("targetEntityType")
          String targetEntityType,
      String csv)
      throws IOException {
    return importCsvInternal(uriInfo, securityContext, name, csv, dryRun, false, targetEntityType);
  }

  @PUT
  @Path("/name/{name}/importAsync")
  @Consumes(MediaType.TEXT_PLAIN)
  @Produces(MediaType.APPLICATION_JSON)
  @Valid
  @Operation(
      operationId = "importTestCasesAsync",
      summary = "Import test cases from CSV asynchronously",
      description =
          "Import test cases from CSV asynchronously to create or update test cases. The CSV should follow the test case CSV format.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import initiated successfully",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Response.class)))
      })
  public Response importCsvAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Name parameter (currently not used, reserved for future use)",
              schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      @Parameter(
              description =
                  "The entity type for which the TestCase are being added (e.g., 'testSuite' or 'table')",
              schema = @Schema(type = "string"))
          @QueryParam("targetEntityType")
          String targetEntityType,
      String csv) {
    return importCsvInternalAsync(
        uriInfo, securityContext, name, csv, dryRun, false, targetEntityType);
  }

  protected static ResourceContextInterface getResourceContext(
      String entityLink, org.openmetadata.service.jdbi3.Filter<?> filter) {
    ResourceContextInterface resourceContext;
    if (entityLink != null) {
      EntityLink entityLinkParsed = EntityLink.parse(entityLink);
      filter.addQueryParam("entityFQN", entityLinkParsed.getFullyQualifiedFieldValue());
      resourceContext = TestCaseResourceContext.builder().entityLink(entityLinkParsed).build();
    } else {
      resourceContext = TestCaseResourceContext.builder().build();
    }
    return resourceContext;
  }

  private static String resolveUserOrTeamIds(String userOrTeamName, boolean includeTeamMembers) {
    if (nullOrEmpty(userOrTeamName)) {
      return null;
    }

    StringBuilder ids = new StringBuilder();
    try {
      // Try to resolve as a user first
      User user =
          Entity.getEntityByName(
              Entity.USER, userOrTeamName, includeTeamMembers ? "teams" : "", ALL);
      ids.append(user.getId().toString());

      // If includeTeamMembers is true and user has teams, add team IDs
      if (includeTeamMembers && !nullOrEmpty(user.getTeams())) {
        ids.append(",")
            .append(
                user.getTeams().stream()
                    .map(t -> t.getId().toString())
                    .collect(Collectors.joining(",")));
      }
    } catch (Exception e) {
      // If not a user, try to resolve as a team
      EntityInterface<?> entity = Entity.getEntityByName(Entity.TEAM, userOrTeamName, "", ALL);
      ids.append(entity.getId().toString());
    }

    return ids.toString();
  }

  // A test case's followers are its table's (TestCaseRepository.inheritFollowers), and a follow is
  // recorded on the table alone: the followers copied into a test case's search document are never
  // updated by a later follow. So the tables are read from the follow relationship itself.
  private static String followedTableIds(String followedBy) {
    UUID followerId = UUID.fromString(resolveUserOrTeamIds(followedBy, false));
    return String.join(
        ",",
        Entity.getCollectionDAO()
            .relationshipDAO()
            .findToIdsWithLimit(
                followerId,
                Entity.USER,
                Relationship.FOLLOWS.ordinal(),
                Entity.TABLE,
                MAX_FOLLOWED_TABLES));
  }

  private static void validateTimestamps(Long startTimestamp, Long endTimestamp) {
    if ((startTimestamp == null && endTimestamp != null)
        || (startTimestamp != null && endTimestamp == null)) {
      throw new IllegalArgumentException("startTimestamp and endTimestamp must be used together");
    }
    if (startTimestamp != null && startTimestamp > endTimestamp) {
      throw new IllegalArgumentException("startTimestamp must be less than endTimestamp");
    }
  }

  /**
   * Statuses can be passed as repeated query params and/or as comma separated values. They are
   * normalized to a single comma separated string of valid {@link TestCaseStatus} values, which the
   * filter turns into an OR (`terms`) condition.
   */
  private static String validateTestCaseStatuses(List<String> statuses) {
    String joinedStatuses = null;
    if (!nullOrEmpty(statuses)) {
      List<String> validStatuses =
          statuses.stream()
              .flatMap(status -> Arrays.stream(status.split(",")))
              .map(String::trim)
              .filter(status -> !status.isEmpty())
              .map(TestCaseResource::toTestCaseStatus)
              .map(TestCaseStatus::value)
              .distinct()
              .toList();
      joinedStatuses = validStatuses.isEmpty() ? null : String.join(",", validStatuses);
    }
    return joinedStatuses;
  }

  /**
   * A test case that passed within its failure threshold still has failed rows the user needs to
   * inspect, so a Success result with failed rows can hold a sample too. See ADR:2026-10-09-failed-rows-sample-follows-failed-rows-not-status.
   */
  private static boolean hasFailedRows(TestCaseResult testCaseResult) {
    if (testCaseResult == null) {
      return false;
    }
    TestCaseStatus status = testCaseResult.getTestCaseStatus();
    Long failedRows = testCaseResult.getFailedRows();
    return status == TestCaseStatus.Failed
        || (status == TestCaseStatus.Success && failedRows != null && failedRows > 0);
  }

  /** Matching is case insensitive, the status is normalized to its canonical enum value. */
  private static TestCaseStatus toTestCaseStatus(String status) {
    return Arrays.stream(TestCaseStatus.values())
        .filter(candidate -> candidate.value().equalsIgnoreCase(status))
        .findFirst()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    String.format(
                        "Invalid testCaseStatus '%s'. Allowed values are %s",
                        status, Arrays.toString(TestCaseStatus.values()))));
  }

  private static SearchListFilter buildSearchListFilter(
      Include include,
      String testSuiteId,
      Boolean includeAllTests,
      String status,
      String type,
      String testPlatforms,
      String dataQualityDimension,
      String q,
      String includeFields,
      String domain,
      String tags,
      String tier,
      String serviceName,
      String createdBy,
      String owner,
      String followedBy,
      Long startTimestamp,
      Long endTimestamp,
      String columnName,
      String dataProductFqn) {

    SearchListFilter searchListFilter = new SearchListFilter(include);

    // Add basic parameters
    searchListFilter.addQueryParam("testSuiteId", testSuiteId);
    searchListFilter.addQueryParam("includeAllTests", includeAllTests.toString());
    searchListFilter.addQueryParam("testCaseStatus", status);
    searchListFilter.addQueryParam("testCaseType", type);
    searchListFilter.addQueryParam("testPlatforms", testPlatforms);
    searchListFilter.addQueryParam("dataQualityDimension", dataQualityDimension);
    searchListFilter.addQueryParam("q", q);
    searchListFilter.addQueryParam("excludeFields", SEARCH_FIELDS_EXCLUDE);
    searchListFilter.addQueryParam("includeFields", includeFields);
    searchListFilter.addQueryParam("domains", domain);
    searchListFilter.addQueryParam("tags", tags);
    searchListFilter.addQueryParam("tier", tier);
    searchListFilter.addQueryParam("serviceName", serviceName);
    searchListFilter.addQueryParam("createdBy", createdBy);
    searchListFilter.addQueryParam("columnName", columnName);
    searchListFilter.addQueryParam("dataProductFqn", dataProductFqn);

    // Handle owner and followedBy parameters
    if (!nullOrEmpty(owner)) {
      String ownerIds = resolveUserOrTeamIds(owner, true); // include team members
      searchListFilter.addQueryParam("owners", ownerIds);
    }
    if (!nullOrEmpty(followedBy)) {
      searchListFilter.addQueryParam("followedTableIds", followedTableIds(followedBy));
    }

    // Add timestamp parameters
    if (startTimestamp != null) {
      searchListFilter.addQueryParam("startTimestamp", startTimestamp.toString());
      searchListFilter.addQueryParam("endTimestamp", endTimestamp.toString());
    }

    return searchListFilter;
  }

  private ResultList<TestCase> executeTestCaseSearch(
      UriInfo uriInfo,
      SecurityContext securityContext,
      String fieldsParam,
      String entityLink,
      UUID testSuiteId,
      SearchListFilter searchListFilter,
      SearchSortFilter searchSortFilter,
      int limit,
      int offset,
      String q,
      String queryString)
      throws IOException {
    List<AuthRequest> authRequests = new ArrayList<>();
    ResourceContextInterface testCaseRC = TestCaseResourceContext.builder().build();
    OperationContext testCaseOpContext =
        new OperationContext(Entity.TEST_CASE, MetadataOperation.VIEW_BASIC);
    authRequests.add(new AuthRequest(testCaseOpContext, testCaseRC));
    if (testSuiteId != null) {
      ResourceContextInterface testSuiteRC =
          TestCaseResourceContext.builder().testSuiteId(testSuiteId).build();
      OperationContext testSuiteOpContext =
          new OperationContext(Entity.TEST_SUITE, MetadataOperation.VIEW_BASIC);
      authRequests.add(new AuthRequest(testSuiteOpContext, testSuiteRC));
    }

    if (!nullOrEmpty(entityLink)) {
      ResourceContextInterface tableRC = getResourceContext(entityLink, searchListFilter);
      OperationContext tableOperationContext =
          new OperationContext(Entity.TABLE, MetadataOperation.VIEW_TESTS);
      authRequests.add(new AuthRequest(tableOperationContext, tableRC));
    }
    Fields fields = getFields(fieldsParam);

    ResultList<TestCase> tests =
        super.listInternalFromSearch(
            uriInfo,
            securityContext,
            fields,
            searchListFilter,
            limit,
            offset,
            searchSortFilter,
            q,
            queryString,
            authRequests);

    return PIIMasker.getTestCases(tests, authorizer, securityContext);
  }

  private void validateTestSuiteOps(TestSuite testSuite, SecurityContext securityContext) {
    OperationContext editTestsOpContext =
        new OperationContext(Entity.TEST_SUITE, MetadataOperation.EDIT_TESTS);
    ResourceContextInterface testSuiteRC =
        TestCaseResourceContext.builder().entity(testSuite).build();

    OperationContext editAllOpContext =
        new OperationContext(Entity.TEST_SUITE, MetadataOperation.EDIT_ALL);

    List<AuthRequest> requests =
        List.of(
            new AuthRequest(editTestsOpContext, testSuiteRC),
            new AuthRequest(editAllOpContext, testSuiteRC));
    authorizer.authorizeRequests(securityContext, requests, AuthorizationLogic.ANY);
    if (Boolean.TRUE.equals(testSuite.getBasic())) {
      throw new IllegalArgumentException("You are trying to add test cases to a basic test suite.");
    }
  }

  private List<UUID> getExcludedIdsFromSelection(BundleSuiteBulkAddRequestBulkAll bulkAll) {
    if (bulkAll == null || bulkAll.getFilter() == null) {
      return List.of();
    }

    Filter filter = bulkAll.getFilter();
    return filter.getExcludeIds();
  }

  private static final String TEST_CASE_TYPE_ALL = "all";

  private boolean hasSearchCriteria(Filter filter) {
    if (filter == null) {
      return false;
    }
    String type = filter.getTestCaseType();
    return !nullOrEmpty(filter.getQ())
        || filter.getTestCaseStatus() != null
        || (!nullOrEmpty(type) && !TEST_CASE_TYPE_ALL.equals(type))
        || !nullOrEmpty(filter.getEntityLink())
        || !nullOrEmpty(filter.getColumnName());
  }

  private PutResponse<TestSuite> addFilteredTestCasesToBundleSuite(
      TestSuite testSuite, Filter filter) {
    List<UUID> excludeIds =
        nullOrEmpty(filter.getExcludeIds()) ? List.of() : filter.getExcludeIds();
    // Search is eventually consistent: only free text needs it. Every other criterion is answered
    // from the database, so a test case created moments ago is not missed.
    if (nullOrEmpty(filter.getQ())) {
      return repository.addMatchingTestCasesToLogicalTestSuite(
          testSuite, buildBulkListFilter(filter), excludeIds);
    }
    SearchListFilter searchListFilter = buildBulkSearchListFilter(filter);
    // Deep-pagination search expects a full query body ({"query": {...}}); getFilterQuery()
    // returns only the inner bool clause, which listWithDeepPagination silently drops (adds all).
    String searchFilter = searchListFilter.getCondition(Entity.TEST_CASE);
    return repository.addMatchingTestCasesToLogicalTestSuite(
        testSuite, searchFilter, filter.getQ(), excludeIds);
  }

  /** The bulk selection's criteria, other than free text, as a database filter. */
  private ListFilter buildBulkListFilter(Filter filter) {
    ListFilter listFilter = new ListFilter(Include.NON_DELETED);
    if (filter.getTestCaseStatus() != null) {
      listFilter.addQueryParam("testCaseStatus", filter.getTestCaseStatus().value());
    }
    String type = filter.getTestCaseType();
    if (!nullOrEmpty(type) && !TEST_CASE_TYPE_ALL.equals(type)) {
      listFilter.addQueryParam("testCaseType", type);
    }
    if (!nullOrEmpty(filter.getColumnName())) {
      listFilter.addQueryParam("columnName", filter.getColumnName());
    }
    if (!nullOrEmpty(filter.getEntityLink())) {
      listFilter.addQueryParam(
          "entityFQN", EntityLink.parse(filter.getEntityLink()).getFullyQualifiedFieldValue());
      listFilter.addQueryParam(
          "includeAllTests", String.valueOf(Boolean.TRUE.equals(filter.getIncludeAllTests())));
    }
    return listFilter;
  }

  private SearchListFilter buildBulkSearchListFilter(Filter filter) {
    String status = filter.getTestCaseStatus() == null ? null : filter.getTestCaseStatus().value();
    String type =
        nullOrEmpty(filter.getTestCaseType()) ? TEST_CASE_TYPE_ALL : filter.getTestCaseType();
    boolean includeAllTests = Boolean.TRUE.equals(filter.getIncludeAllTests());
    SearchListFilter searchListFilter =
        buildSearchListFilter(
            Include.NON_DELETED,
            null,
            includeAllTests,
            status,
            type,
            null,
            null,
            filter.getQ(),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            filter.getColumnName(),
            null);
    if (!nullOrEmpty(filter.getEntityLink())) {
      searchListFilter.addQueryParam(
          "entityFQN", EntityLink.parse(filter.getEntityLink()).getFullyQualifiedFieldValue());
    }
    return searchListFilter;
  }

  @Override
  protected void processChangeEventForBulkImport(
      EntityRepository<EntityInterface<?>> versioningRepo,
      UriInfo uriInfo,
      SecurityContext securityContext,
      String name,
      CsvImportResult result) {
    // No-op: change events for affected test suites are emitted
    // directly from TestCaseCsv.createEntity() where we have
    // the context of which test suites were touched
    // this allows us to process changes events when performing
    // bulk upload at the obs tab level where we have no parent test suites
  }
}

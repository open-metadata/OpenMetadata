package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.DataQualityDimensionRepository;
import org.openmetadata.service.jdbi3.Filter;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.search.capability.EntityIndexCapability;
import org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;

public class SearchListFilter extends Filter<SearchListFilter> {
  private List<ContextMemoryStatus> memoryStatuses =
      ContextMemorySearchVisibility.SEARCHABLE_STATUSES;

  public SearchListFilter() {
    this(Include.NON_DELETED);
  }

  public SearchListFilter(Include include) {
    this.include = include;
  }

  /**
   * Context memory stages the listing admits. Applied with memory visibility rather than as a
   * condition, since ordinary search already admits Approved memories only.
   */
  public SearchListFilter withMemoryStatuses(List<ContextMemoryStatus> statuses) {
    memoryStatuses = List.copyOf(statuses);
    return this;
  }

  public List<ContextMemoryStatus> getMemoryStatuses() {
    return memoryStatuses;
  }

  static final String SEARCH_LIST_FILTER_EXCLUDE = "fqnParts,entityType,suggest";

  // Elasticsearch field name constants
  private static final String FIELD_DELETED = "deleted";
  private static final String FIELD_OWNERS_ID = "owners.id";
  private static final String FIELD_CREATED_BY = "createdBy";
  private static final String FIELD_DOMAINS_FQN = "domains.fullyQualifiedName";
  public static final String NAV_DOMAIN_PARAM = "navDomain";
  public static final String NAV_DOMAIN_KEEPS_UNASSIGNED_PARAM = "navDomainKeepsUnassigned";
  private static final String FIELD_DATA_PRODUCTS_FQN = "dataProducts.fullyQualifiedName";
  private static final String FIELD_SERVICE_NAME = "service.name";
  private static final String FIELD_TEST_CASE_STATUS = "testCaseResult.testCaseStatus";
  private static final String FIELD_TEST_PLATFORMS = "testPlatforms";
  private static final String FIELD_TABLE_ID = "table.id";
  private static final String FIELD_TEST_STATUS = "testCaseStatus";
  private static final String FIELD_BASIC = "basic";
  private static final String FIELD_PINNED = "pinned";
  private static final String FIELD_PRIMARY_ENTITY_ID =
      ContextMemoryAnchorPins.FIELD_PRIMARY_ENTITY_ID;
  private static final String FIELD_PRIMARY_ENTITY_DELETED = "primaryEntity.deleted";
  private static final String FIELD_RELATED_ENTITIES_ID = "relatedEntities.id";

  @Override
  public String getCondition(String entityType) {
    String conditionFilter = buildConditionFilter(entityType);
    String sourceFilter = getExcludeIncludeFields();
    return buildQueryFilter(conditionFilter, sourceFilter);
  }

  /**
   * Get only the query part (without _source) for use in filter aggregations.
   * Filter aggregations expect just the query structure, not the full query document.
   */
  public String getFilterQuery(String entityType) {
    String conditionFilter = buildConditionFilter(entityType);
    return buildQueryOnly(conditionFilter);
  }

  /**
   * Shared method to build condition filter - implements DRY principle.
   * This method contains the core logic for building query conditions.
   */
  private String buildConditionFilter(String entityType) {
    ArrayList<String> conditions = new ArrayList<>();
    conditions.add(getIncludeCondition(entityType));
    conditions.add(getDomainCondition());
    conditions.add(getOwnerCondition());
    conditions.add(getCreatedByCondition());

    if (entityType != null) {
      conditions.add(entityType.equals(Entity.CONTEXT_MEMORY) ? getContextMemoryCondition() : null);
      conditions.add(entityType.equals(Entity.PAGE) ? getPageTypeCondition() : null);
      conditions.add(entityType.equals(Entity.TEST_CASE) ? getTestCaseCondition() : null);
      conditions.add(entityType.equals(Entity.TEST_SUITE) ? getTestSuiteCondition() : null);
      conditions.add(
          entityType.equals(Entity.TEST_CASE_RESULT) ? getTestCaseResultCondition() : null);
      conditions.add(
          entityType.equals(Entity.TEST_CASE_RESOLUTION_STATUS)
              ? getTestCaseResolutionStatusCondition()
              : null);
    }
    return addCondition(conditions);
  }

  @Override
  protected String addCondition(List<String> conditions) {
    StringBuffer condition = new StringBuffer();
    for (String c : conditions) {
      if (!nullOrEmpty(c)) {
        if (!nullOrEmpty(condition)) {
          // Add `,` between conditions
          condition.append(",\n");
        }
        condition.append(c);
      }
    }
    return condition.toString();
  }

  private String getTimestampFilter(String conditionAlias, Long value) {
    return getTimestampFilter("timestamp", conditionAlias, value);
  }

  private String getTimestampFilter(String timestampField, String conditionAlias, Long value) {
    return String.format(
        "{\"range\": {\"%s\": {\"%s\": %d}}}", timestampField, conditionAlias, value);
  }

  private String getExcludeIncludeFields() {
    ArrayList<String> conditions = new ArrayList<>();
    StringBuffer excludeCondition = new StringBuffer();
    excludeCondition.append(SEARCH_LIST_FILTER_EXCLUDE);

    String excludeFields = queryParams.get("excludeFields");
    String includeFields = queryParams.get("includeFields");

    if (!nullOrEmpty(excludeCondition)) {
      if (!nullOrEmpty(excludeFields)) {
        excludeCondition.append(",").append(excludeFields);
      }
      String[] excludes = excludeCondition.toString().split(",");
      String excludesStr = Arrays.stream(excludes).collect(Collectors.joining("\",\"", "\"", "\""));

      conditions.add(String.format("\"exclude\": [%s]", excludesStr));
    }
    if (!nullOrEmpty(includeFields)) {
      String[] includes = includeFields.split(",");
      String includesStr = Arrays.stream(includes).collect(Collectors.joining("\",\"", "\"", "\""));
      conditions.add(String.format("\"include\": [%s]", includesStr));
    }

    return String.format("\"_source\": {%s}", addCondition(conditions));
  }

  // A domain filter matches the domain and its sub-domains, as the navbar pick does.
  private String getDomainCondition() {
    String domain = getQueryParam("domains");
    if (!nullOrEmpty(domain)) {
      return domainSubtreeCondition(domain, false);
    }
    return getNavbarDomainCondition();
  }

  // The navbar pick optionally keeps items with no domain too.
  private String getNavbarDomainCondition() {
    String navDomain = getQueryParam(NAV_DOMAIN_PARAM);
    if (nullOrEmpty(navDomain)) {
      return "";
    }
    return domainSubtreeCondition(
        navDomain, Boolean.parseBoolean(getQueryParam(NAV_DOMAIN_KEEPS_UNASSIGNED_PARAM)));
  }

  private String domainSubtreeCondition(String domainFqn, boolean keepUnassigned) {
    String fqn = escapeJsonString(domainFqn);
    String unassigned =
        keepUnassigned
            ? String.format(
                ",{\"bool\":{\"must_not\":{\"exists\":{\"field\":\"%s\"}}}}", FIELD_DOMAINS_FQN)
            : "";
    return String.format(
        "{\"bool\":{\"should\":[{\"term\":{\"%s\":\"%s\"}},{\"prefix\":{\"%s\":\"%s.\"}}%s],\"minimum_should_match\":1}}",
        FIELD_DOMAINS_FQN, fqn, FIELD_DOMAINS_FQN, fqn, unassigned);
  }

  // A document indexed before its deleted field existed counts as not deleted.
  private String getIncludeCondition(String entityType) {
    String deletedField = deletedFieldOf(entityType);
    String condition = "";
    if (include == Include.DELETED && deletedField != null) {
      condition = String.format("{\"term\": {\"%s\": \"true\"}}", deletedField);
    } else if (include != Include.ALL && deletedField != null) {
      condition =
          String.format(
              "{\"bool\": {\"must_not\": [{\"term\": {\"%s\": \"true\"}}]}}", deletedField);
    }
    return condition;
  }

  // The field each entity's capability names: an incident takes its deletion from its test case.
  private static String deletedFieldOf(String entityType) {
    if (entityType == null) {
      return FIELD_DELETED;
    }
    EntityIndexCapability capability = EntityIndexCapabilityRegistry.get(entityType);
    return capability == null ? null : capability.deletedField();
  }

  private String getOwnerCondition() {
    String owners = getQueryParam("owners");
    if (!nullOrEmpty(owners)) {
      String ownersList =
          Arrays.stream(owners.split(",")).collect(Collectors.joining("\", \"", "\"", "\""));
      return String.format(
          "{\"nested\":{\"path\":\"owners\",\"query\":{\"terms\":{\"owners.id\":[%s]}},\"ignore_unmapped\":true}}",
          ownersList);
    }
    return "";
  }

  private String getCreatedByCondition() {
    String createdBy = getQueryParam("createdBy");
    if (!nullOrEmpty(createdBy)) {
      return String.format(
          "{\"term\": {\"%s\": \"%s\"}}", FIELD_CREATED_BY, escapeJsonString(createdBy));
    }
    return "";
  }

  private String getPageTypeCondition() {
    String pageType = getQueryParam(PAGE_TYPE);
    String excludedPageType = getQueryParam(EXCLUDED_PAGE_TYPE);
    String condition = "";
    if (!nullOrEmpty(pageType)) {
      condition = pageTypeTerm(pageType);
    } else if (!nullOrEmpty(excludedPageType)) {
      condition = String.format("{\"bool\": {\"must_not\": [%s]}}", pageTypeTerm(excludedPageType));
    }
    return condition;
  }

  private String pageTypeTerm(String pageType) {
    return String.format("{\"term\": {\"%s\": \"%s\"}}", PAGE_TYPE, escapeJsonString(pageType));
  }

  private String getContextMemoryCondition() {
    ArrayList<String> conditions = new ArrayList<>();
    String pinned = getQueryParam("pinned");
    if (!nullOrEmpty(pinned)) {
      conditions.add(String.format("{\"term\": {\"%s\": %s}}", FIELD_PINNED, pinned));
    }

    String assets = getQueryParam("assets");
    if (!nullOrEmpty(assets)) {
      String assetIds =
          Arrays.stream(assets.split(","))
              .map(String::trim)
              .filter(id -> !id.isEmpty())
              .map(this::escapeJsonString)
              .collect(Collectors.joining("\", \"", "\"", "\""));
      if (!assetIds.isEmpty()) {
        conditions.add(
            String.format(
                "{\"bool\":{\"should\":["
                    + "{\"bool\":{\"filter\":{\"terms\":{\"%s\":[%s]}},\"must_not\":{\"term\":{\"%s\":true}}}},"
                    + "{\"nested\":{\"path\":\"relatedEntities\",\"query\":{\"terms\":{\"%s\":[%s]}},\"ignore_unmapped\":true}}]}}",
                FIELD_PRIMARY_ENTITY_ID,
                assetIds,
                FIELD_PRIMARY_ENTITY_DELETED,
                FIELD_RELATED_ENTITIES_ID,
                assetIds));
      }
    }

    return addCondition(conditions);
  }

  private String buildQueryFilter(String conditionFilter, String sourceFilter) {
    String queryPart = buildQueryPart(conditionFilter);
    String q = queryParams.get("q");
    boolean isQEmpty = nullOrEmpty(q);

    if (!conditionFilter.isEmpty()) {
      return String.format("{%s,\"query\": %s}", sourceFilter, queryPart);
    } else if (!isQEmpty) {
      return String.format("{%s}", sourceFilter);
    } else {
      return String.format("{%s,\"query\": %s}", sourceFilter, queryPart);
    }
  }

  /**
   * Helper method to build query-only format (without _source) for filter aggregations.
   */
  private String buildQueryOnly(String conditionFilter) {
    return buildQueryPart(conditionFilter);
  }

  /**
   * Core method to build the query part - implements DRY principle for query construction.
   * This method contains the shared logic for building the actual query structure.
   */
  private String buildQueryPart(String conditionFilter) {
    if (!conditionFilter.isEmpty()) {
      return String.format("{\"bool\": {\"filter\": [%s]}}", conditionFilter);
    } else {
      return "{\"match_all\": {}}";
    }
  }

  private String getTestCaseCondition() {
    ArrayList<String> conditions = new ArrayList<>();

    String entityFQN = getQueryParam("entityFQN");
    boolean includeAllTests = Boolean.parseBoolean(getQueryParam("includeAllTests"));
    String status = getQueryParam("testCaseStatus");
    String testSuiteId = getQueryParam("testSuiteId");
    String type = getQueryParam("testCaseType");
    String testPlatform = getQueryParam("testPlatforms");
    String startTimestamp = getQueryParam("startTimestamp");
    String endTimestamp = getQueryParam("endTimestamp");
    String tags = getQueryParam("tags");
    String tier = getQueryParam("tier");
    String serviceName = getQueryParam("serviceName");
    String dataQualityDimension = getQueryParam("dataQualityDimension");
    String dataProductFqn = getQueryParam("dataProductFqn");
    String followedTableIds = getQueryParam("followedTableIds");
    String columnName = getQueryParam("columnName");
    String testDefinition = getQueryParam("testDefinition");

    if (tags != null) {
      String tagsList =
          Arrays.stream(tags.split(","))
              .map(this::escapeJsonString)
              .collect(Collectors.joining("\", \"", "\"", "\""));
      conditions.add(
          String.format(
              "{\"nested\":{\"path\":\"tags\",\"query\":{\"terms\":{\"tags.tagFQN\":[%s]}}}}",
              tagsList));
    }

    if (tier != null) {
      conditions.add(
          String.format(
              "{\"term\":{\"tier.tagFQN\":\"%s\"}}",
              escapeJsonString(tier.toLowerCase(Locale.ROOT))));
    }

    if (serviceName != null) {
      conditions.add(
          String.format(
              "{\"term\": {\"%s\": \"%s\"}}", FIELD_SERVICE_NAME, escapeJsonString(serviceName)));
    }

    if (entityFQN != null) {
      conditions.add(
          includeAllTests
              ? getTestCaseForEntityCondition(entityFQN, "entityFQN")
              : String.format("{\"term\": {\"entityFQN\": \"%s\"}}", escapeJsonString(entityFQN)));
    }

    if (testSuiteId != null) conditions.add(getTestSuiteIdCondition(testSuiteId));

    if (status != null) {
      conditions.add(getTestCaseStatusCondition(status));
    }

    if (type != null) conditions.add(getTestCaseTypeCondition(type, "entityLink"));

    if (testPlatform != null) {
      String platforms =
          Arrays.stream(testPlatform.split(",")).collect(Collectors.joining("\", \"", "\"", "\""));
      conditions.add(String.format("{\"terms\": {\"%s\": [%s]}}", FIELD_TEST_PLATFORMS, platforms));
    }

    if (startTimestamp != null && endTimestamp != null) {
      conditions.add(
          getTimestampFilter("testCaseResult.timestamp", "gte", Long.parseLong(startTimestamp)));
      conditions.add(
          getTimestampFilter("testCaseResult.timestamp", "lte", Long.parseLong(endTimestamp)));
    }

    if (dataQualityDimension != null)
      conditions.add(
          getDataQualityDimensionCondition(
              dataQualityDimension, TestCaseRepository.DATA_QUALITY_DIMENSION_NAME_FIELD));

    if (dataProductFqn != null) {
      conditions.add(
          String.format(
              "{\"term\": {\"%s\": \"%s\"}}",
              FIELD_DATA_PRODUCTS_FQN, escapeJsonString(dataProductFqn)));
    }

    // ADR:2026-11-12-test-cases-filter-by-test-definition-through-search-list
    if (testDefinition != null && !testDefinition.isBlank()) {
      conditions.add(
          String.format(
              "{\"term\": {\"testDefinition.fullyQualifiedName\": \"%s\"}}",
              escapeJsonString(testDefinition.toLowerCase(Locale.ROOT))));
    }

    // An empty list is kept, not dropped: it matches no test, where no condition would match all.
    if (followedTableIds != null) {
      String tableIds =
          Arrays.stream(followedTableIds.split(","))
              .filter(tableId -> !tableId.isEmpty())
              .map(tableId -> "\"" + tableId + "\"")
              .collect(Collectors.joining(","));
      conditions.add(String.format("{\"terms\": {\"%s\": [%s]}}", FIELD_TABLE_ID, tableIds));
    }

    if (columnName != null) {
      conditions.add(
          String.format(
              "{\"wildcard\": {\"entityLink\": \"*::columns::%s>\"}}",
              escapeJsonString(columnName)));
    }

    return addCondition(conditions);
  }

  private String getTestCaseResultCondition() {
    ArrayList<String> conditions = new ArrayList<>();

    String entityFQN = getQueryParam("entityFQN");
    String dataQualityDimension = getQueryParam("dataQualityDimension");
    String type = getQueryParam("testCaseType");
    String startTimestamp = getQueryParam("startTimestamp");
    String endTimestamp = getQueryParam("endTimestamp");
    String testCaseFQN = getQueryParam("testCaseFQN");
    String testCaseStatus = getQueryParam("testCaseStatus");
    String testSuiteId = getQueryParam("testSuiteId");

    if (entityFQN != null)
      conditions.add(getTestCaseForEntityCondition(entityFQN, "testCase.entityFQN"));

    if (startTimestamp != null && endTimestamp != null) {
      conditions.add(getTimestampFilter("timestamp", "gte", Long.parseLong(startTimestamp)));
      conditions.add(getTimestampFilter("timestamp", "lte", Long.parseLong(endTimestamp)));
    }
    if (testCaseFQN != null) {
      conditions.add(
          String.format(
              "{\"bool\":{\"should\": ["
                  + "{\"term\": {\"testCaseFQN\": \"%1$s\"}},"
                  + "{\"term\": {\"testCase.fullyQualifiedName\": \"%1$s\"}}]}}",
              escapeJsonString(testCaseFQN)));
    }
    if (testCaseStatus != null)
      conditions.add(
          String.format("{\"term\": {\"%s\": \"%s\"}}", FIELD_TEST_STATUS, testCaseStatus));
    if (type != null) conditions.add(getTestCaseTypeCondition(type, "testCase.entityLink"));
    if (testSuiteId != null) conditions.add(getTestSuiteIdCondition(testSuiteId));
    if (dataQualityDimension != null)
      conditions.add(
          getDataQualityDimensionCondition(
              dataQualityDimension,
              TestCaseRepository.TEST_DEFINITION_FIELD
                  + "."
                  + TestCaseRepository.DATA_QUALITY_DIMENSION_NAME_FIELD));
    return addCondition(conditions);
  }

  private String getTestSuiteCondition() {
    ArrayList<String> conditions = new ArrayList<>();

    String testSuiteType = getQueryParam("testSuiteType");
    String fullyQualifiedName = getQueryParam("fullyQualifiedName");
    boolean includeEmptyTestSuites = Boolean.parseBoolean(getQueryParam("includeEmptyTestSuites"));

    if (testSuiteType != null) {
      boolean basic = !testSuiteType.equals("logical");
      conditions.add(String.format("{\"term\": {\"%s\": \"%s\"}}", FIELD_BASIC, basic));
    }

    if (!includeEmptyTestSuites) {
      conditions.add("{\"exists\": {\"field\": \"tests\"}}");
    }

    if (fullyQualifiedName != null) {
      conditions.add(
          String.format(
              "{\"term\": {\"fullyQualifiedName\": \"%s\"}}",
              escapeJsonString(fullyQualifiedName)));
    }

    return addCondition(conditions);
  }

  /**
   * Escapes a value for safe interpolation into a JSON string literal: double quotes, backslashes
   * and control characters alike. None of the values interpolated by this class is enum-bounded —
   * they are FQNs, names, owners and dimensions, all free-form user input — so every one of them
   * goes through this rather than through a quotes-only escape that leaves malformed filter JSON
   * one backslash away.
   */
  private String escapeJsonString(String str) {
    return new String(JsonStringEncoder.getInstance().quoteAsString(str));
  }

  /** Comma separated statuses are matched as an OR, a single status still matches exactly. */
  private String getTestCaseStatusCondition(String status) {
    List<String> statuses =
        Arrays.stream(status.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(this::escapeJsonString)
            .toList();
    String condition = "";
    if (!statuses.isEmpty()) {
      String statusList = String.join("\", \"", statuses);
      condition =
          String.format("{\"terms\": {\"%s\": [\"%s\"]}}", FIELD_TEST_CASE_STATUS, statusList);
    }
    return condition;
  }

  private String getTestSuiteIdCondition(String testSuiteId) {
    return String.format(
        "{\"nested\":{\"path\":\"testSuites\",\"query\":{\"term\":{\"testSuites.id\":\"%s\"}}}}",
        testSuiteId);
  }

  private String getTestCaseTypeCondition(String type, String field) {
    return switch (type) {
      case Entity.TABLE -> String.format(
          "{\"bool\": {\"must_not\": [{\"regexp\": {\"%s\": \".*::columns::.*\"}}]}}", field);
      case "column" -> String.format("{\"regexp\": {\"%s\": \".*::columns::.*\"}}", field);
      default -> "";
    };
  }

  private String getTestCaseForEntityCondition(String entityFQN, String field) {
    return String.format(
        "{\"bool\":{\"should\": ["
            + "{\"prefix\": {\"%s\": \"%s%s\"}},"
            + "{\"term\": {\"%s\": \"%s\"}}]}}",
        field, escapeJsonString(entityFQN), Entity.SEPARATOR, field, escapeJsonString(entityFQN));
  }

  private String getDataQualityDimensionCondition(String dataQualityDimension, String field) {
    if (DataQualityDimensionRepository.NO_DIMENSION.equals(dataQualityDimension)) {
      return String.format("{\"bool\":{\"must_not\":[{\"exists\":{\"field\":\"%s\"}}]}}", field);
    }
    // Dimensions are free-form on a test case (custom dimensions), so the value needs full JSON
    // escaping - a backslash or control character would otherwise break the filter JSON.
    return String.format(
        "{\"term\": {\"%s\": \"%s\"}}", field, escapeJsonString(dataQualityDimension));
  }

  private String getTestCaseResolutionStatusCondition() {
    ArrayList<String> conditions = new ArrayList<>();

    String testCaseResolutionStatusType = getQueryParam("testCaseResolutionStatusType");
    String assignee = getQueryParam("assignee");
    String testCaseFqn = getQueryParam("testCaseFqn");
    String originEntityFQN = getQueryParam("originEntityFQN");
    String startTimestamp = getQueryParam("startTimestamp");
    String endTimestamp = getQueryParam("endTimestamp");
    String dateField = getQueryParam("dateField");

    if (startTimestamp != null && endTimestamp != null) {
      String esDateField = "updatedAt".equals(dateField) ? "updatedAt" : "@timestamp";
      conditions.add(getTimestampFilter(esDateField, "gte", Long.parseLong(startTimestamp)));
      conditions.add(getTimestampFilter(esDateField, "lte", Long.parseLong(endTimestamp)));
    }

    if (testCaseResolutionStatusType != null) {
      conditions.add(
          String.format(
              "{\"term\": {\"testCaseResolutionStatusType\": \"%s\"}}",
              escapeJsonString(testCaseResolutionStatusType)));
    }

    if (assignee != null) {
      conditions.add(
          String.format(
              "{\"term\": {\"testCaseResolutionStatusDetails.assignee.name\": \"%s\"}}",
              escapeJsonString(assignee)));
    }

    if (testCaseFqn != null) {
      conditions.add(
          String.format(
              "{\"term\": {\"testCase.fullyQualifiedName.keyword\": \"%s\"}}",
              escapeJsonString(testCaseFqn)));
    }

    if (originEntityFQN != null) {
      conditions.add(getTestCaseForEntityCondition(originEntityFQN, "testCase.entityFQN.keyword"));
    }

    return addCondition(conditions);
  }
}

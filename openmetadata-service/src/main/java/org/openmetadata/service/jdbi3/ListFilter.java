package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.CreateEntityProfile;
import org.openmetadata.schema.entity.automations.WorkflowType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.AnnouncementStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.RegexMode;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.EntityInterfaceUtil;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.TestCaseResolutionStatusRepository.IncidentDateField;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;

public class ListFilter extends Filter<ListFilter> {
  public static final String PARENT_FOLDER_ID = "parentFolderId";
  public static final String ROOT_FOLDERS_ONLY = "rootFoldersOnly";
  private static final String IS_SUBFOLDER =
      "fromEntity = 'folder' AND toEntity = 'folder' AND relation = "
          + Relationship.CONTAINS.ordinal();

  /** The severity filter value for incidents with no severity. */
  public static final String NO_INCIDENT_SEVERITY = "none";

  private static final Pattern ENTITY_TYPE_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9]*");

  public static final String NULL_PARAM = "null";
  public static final String QUERY_RUNNER_REQUESTER_ID = "queryRunnerRequesterId";
  public static final String KEEPS_SYSTEM_PROVIDED = "domainKeepsSystemProvided";
  public static final String SORT_BY_DISPLAY_NAME = "displayName";
  public static final String SORT_ORDER_ASC = "asc";
  public static final String SORT_ORDER_DESC = "desc";

  // Sort metadata is kept off the queryParams map on purpose: ListCountCache hashes queryParams, so
  // holding these as fields keeps the sorted and unsorted listings on a single count-cache entry.
  private String sortField;
  private String sortOrder;
  private String entityTableName;
  private CallerScope accessScope = CallerScope.allRows();

  private static final String TASK_STATUS_GROUP_OPEN = "open";
  private static final String TASK_STATUS_GROUP_ACTIVE = "active";
  private static final String TASK_STATUS_GROUP_CLOSED = "closed";
  private static final String ONTOLOGY_AXIOM_TABLE = "ontology_axiom_entity";
  private static final String ONTOLOGY_SHAPE_TABLE = "ontology_shape_entity";
  private static final String ONTOLOGY_CHANGE_SET_TABLE = "ontology_change_set_entity";
  private static final String ONTOLOGY_CONCEPT_TABLE = "ontology_concept_entity";
  private static final String ONTOLOGY_PROPERTY_TABLE = "ontology_property_entity";
  private static final String ONTOLOGY_RELEASE_TABLE = "ontology_release_entity";
  // An fqnHash joins one MD5 hex digest per FQN segment.
  private static final int FQN_HASH_SEGMENT_LENGTH = 32;
  private static final String FQN_HASH_COLUMN = "fqnHash";
  private static final String DOMAIN_RELATION_ALIAS = "dr";
  // Where a test case's table inherits its domain from, the table itself first.
  private static final List<TestCaseAncestor> TEST_CASE_DOMAIN_ANCESTORS =
      List.of(
          new TestCaseAncestor(Entity.TABLE, "table_entity", FQN_HASH_COLUMN, 4),
          new TestCaseAncestor(
              Entity.DATABASE_SCHEMA, "database_schema_entity", FQN_HASH_COLUMN, 3),
          new TestCaseAncestor(Entity.DATABASE, "database_entity", FQN_HASH_COLUMN, 2),
          new TestCaseAncestor(Entity.DATABASE_SERVICE, "dbservice_entity", "nameHash", 1));

  public ListFilter() {
    this(Include.NON_DELETED);
  }

  public ListFilter(Include include) {
    this.include = include == null ? Include.ALL : include;
  }

  public String getConditionForEntity(String tableName) {
    entityTableName = tableName;
    return getCondition();
  }

  public String getSortField() {
    return sortField;
  }

  public String getSortOrder() {
    return sortOrder;
  }

  public ListFilter withSort(String sortField, String sortOrder) {
    this.sortField = sortField;
    this.sortOrder = sortOrder;
    return this;
  }

  /** Whether the listing pages on the label shown: the display name, or the name when blank. */
  public boolean isDisplayNameSort() {
    return SORT_BY_DISPLAY_NAME.equals(sortField);
  }

  public boolean isDescending() {
    return SORT_ORDER_DESC.equalsIgnoreCase(sortOrder);
  }

  /**
   * Limits the rows to those the caller may read
   * (ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies).
   */
  public ListFilter withAccessScope(CallerScope accessScope) {
    this.accessScope = accessScope;
    return this;
  }

  /** Whether the rows depend on who lists them, beyond the query parameters. */
  public boolean isScopedToCaller() {
    return accessScope.filtersRows();
  }

  /**
   * A copy without the query parameter {@code name}, for a query that applies it itself. The copy
   * keeps the access scope, which a filter rebuilt from the parameters alone would drop.
   */
  public ListFilter copyWithoutQueryParam(String name) {
    ListFilter copy = new ListFilter(include).withAccessScope(accessScope);
    queryParams.forEach(copy::addQueryParam);
    copy.removeQueryParam(name);
    return copy;
  }

  public String getCondition(String tableName) {
    ArrayList<String> conditions = new ArrayList<>();
    conditions.add(getIncludeCondition(tableName));
    conditions.add(getDatabaseCondition(tableName));
    conditions.add(getDatabaseSchemaCondition(tableName));
    conditions.add(getTableNameRegexCondition(tableName));
    conditions.add(getServiceCondition(tableName));
    conditions.add(getServiceTypeCondition(tableName));
    conditions.add(getPipelineTypeCondition(tableName));
    conditions.add(getApplicationTypeCondition());
    conditions.add(getParentCondition(tableName));
    conditions.add(getDisabledCondition());
    conditions.add(getCategoryCondition(tableName));
    conditions.add(getWebhookCondition(tableName));
    conditions.add(getWebhookTypeCondition(tableName));
    conditions.add(getTestCaseCondition());
    conditions.add(getEntityProfileCondition());
    conditions.add(getTestCaseIncidentCondition());
    conditions.add(getTestSuiteTypeCondition(tableName));
    conditions.add(getTestSuiteFQNCondition());
    conditions.add(getDomainCondition(tableName));
    conditions.add(getDomainSelfCondition(tableName));
    conditions.add(getOwnerCondition(tableName));
    conditions.add(getVisibleToCondition());
    conditions.add(getOwnedByCondition());
    conditions.add(getTierCondition(tableName));
    conditions.add(getDomainTypeCondition(tableName));
    conditions.add(getClassificationTagsCondition(tableName));
    conditions.add(getGlossaryTermsCondition(tableName));
    conditions.add(getEntityFQNHashCondition());
    conditions.add(getWorkflowInstanceIdCondition());
    conditions.add(getTestCaseResolutionStatusType());
    conditions.add(getTestDefinitionCondition());
    conditions.add(getTestCaseOwnerCondition());
    conditions.add(getTestCaseUnownedCondition());
    conditions.add(getIncidentListDateRangeCondition());
    conditions.add(getIncidentAssigneeCondition());
    conditions.add(getIncidentSeverityCondition());
    conditions.add(getIncidentListSeverityCondition());
    conditions.add(getIncidentDomainCondition());
    conditions.add(getIncidentDomainAccessCondition());
    conditions.add(getIncidentListDomainCondition());
    conditions.add(getIncidentDateRangeCondition());
    conditions.add(getDirectoryCondition(tableName));
    conditions.add(getSpreadsheetCondition(tableName));
    conditions.add(getFileTypeCondition(tableName));
    conditions.add(getAssignee());
    conditions.add(getTaskReviewerOrAssigneeCondition());
    conditions.add(getTaskOntologyReviewCondition(tableName));
    conditions.add(getTaskSuggestionTypeCondition(tableName));
    conditions.add(getCreatedByCondition());
    conditions.add(getUpdatedByCondition(tableName));
    conditions.add(getAboutEntityCondition());
    conditions.add(getAboutEntityIdsCondition(tableName));
    conditions.add(getAboutEntityTypeCondition(tableName));
    conditions.add(getMentionedUserCondition());
    conditions.add(getEventSubscriptionAlertType());
    conditions.add(getNotificationTemplateCondition());
    conditions.add(getApiCollectionCondition(tableName));
    conditions.add(getWorkflowDefinitionIdCondition());
    conditions.add(getQueryRunnerRequesterCondition());
    conditions.add(getEntityLinkCondition());
    conditions.add(getEntityLinkHashCondition());
    conditions.add(getActiveCondition());
    conditions.add(getAnnouncementTypeCondition());
    conditions.add(getAnnouncementStatusCondition());
    conditions.add(getSystemAnnouncementCondition());
    conditions.add(getAgentTypeCondition());
    conditions.add(getProviderCondition(tableName));
    conditions.add(getExcludeProviderCondition(tableName));
    conditions.add(getConnectorTypeCondition(tableName));
    conditions.add(getTaskStatusCondition(tableName));
    conditions.add(getTaskFormTypeCondition(tableName));
    conditions.add(getTaskFormCategoryCondition(tableName));
    conditions.add(getTaskTypeCondition(tableName));
    conditions.add(getTaskWorkflowDefinitionCondition(tableName));
    conditions.add(getTaskPriorityCondition(tableName));
    conditions.add(getTaskApproverCondition());
    conditions.add(getTaskAboutServiceCondition());
    conditions.add(getTaskAccessTypeCondition());
    conditions.add(getTaskCreatedAtRangeCondition(tableName));
    conditions.add(getTaskUpdatedSinceCondition(tableName));
    conditions.add(getTaskSearchCondition());
    conditions.add(getEntityStatusCondition(tableName));
    conditions.add(getServerIdCondition());
    conditions.add(getAgentIdCondition());
    conditions.add(getNameFilterCondition());
    conditions.add(getSourceFileCondition());
    conditions.add(getSourceEntityCondition());
    conditions.add(getPrimaryEntityCondition());
    conditions.add(getFolderCondition());
    conditions.add(getFolderLevelCondition(tableName));
    conditions.add(getAssetCondition());
    conditions.add(getOntologyIdCondition(tableName));
    conditions.add(getOntologyChangeSetStateCondition(tableName));
    conditions.add(getMemorySourcedChangeSetCondition(tableName));
    conditions.add(getChangeSetOntologyCondition(tableName));
    conditions.add(getAccessScopeCondition(tableName));
    String condition = addCondition(conditions);
    return condition.isEmpty() ? "WHERE TRUE" : "WHERE " + condition;
  }

  private String getOntologyIdCondition(final String tableName) {
    final String ontologyId = queryParams.get("ontologyId");
    if (!nullOrEmpty(ontologyId)
        && (tableMatches(tableName, ONTOLOGY_CONCEPT_TABLE)
            || tableMatches(tableName, ONTOLOGY_AXIOM_TABLE)
            || tableMatches(tableName, ONTOLOGY_SHAPE_TABLE)
            || tableMatches(tableName, ONTOLOGY_PROPERTY_TABLE)
            || tableMatches(tableName, ONTOLOGY_RELEASE_TABLE))) {
      queryParams.put("ontologyIdParam", ontologyId);
      return qualifyColumn(tableName, "ontologyId") + " = :ontologyIdParam";
    }
    return "";
  }

  /** Matches any of the comma-separated states, each bound as its own parameter. */
  private String getOntologyChangeSetStateCondition(String tableName) {
    String state = queryParams.get("state");
    String condition = "";
    if (!nullOrEmpty(state) && tableMatches(tableName, ONTOLOGY_CHANGE_SET_TABLE)) {
      String[] states = state.split(",");
      List<String> placeholders = new ArrayList<>(states.length);
      for (int index = 0; index < states.length; index++) {
        String param = "ontologyChangeSetStateParam" + index;
        queryParams.put(param, states[index]);
        placeholders.add(":" + param);
      }
      condition =
          qualifyColumn(tableName, "state") + " IN (" + String.join(", ", placeholders) + ")";
    }
    return condition;
  }

  /** Keeps only Studio drafts proposed from context memories (changeSet --DERIVED_FROM--> memory). */
  private String getMemorySourcedChangeSetCondition(String tableName) {
    String condition = "";
    if (Boolean.parseBoolean(queryParams.get("memorySourced"))
        && tableMatches(tableName, ONTOLOGY_CHANGE_SET_TABLE)) {
      condition =
          String.format(
              "%s IN (SELECT entity_relationship.fromId FROM entity_relationship "
                  + "WHERE entity_relationship.fromEntity = 'ontologyChangeSet' "
                  + "AND entity_relationship.toEntity = 'contextMemory' "
                  + "AND entity_relationship.relation = %d "
                  + "AND entity_relationship.deleted = FALSE)",
              qualifyColumn(tableName, "id"), Relationship.DERIVED_FROM.ordinal());
    }
    return condition;
  }

  /** Keeps only the native change sets scoped to one ontology (ontology --CONTAINS--> changeSet). */
  private String getChangeSetOntologyCondition(String tableName) {
    final String ontologyId = queryParams.get("changeSetOntologyId");
    if (nullOrEmpty(ontologyId) || !tableMatches(tableName, ONTOLOGY_CHANGE_SET_TABLE)) {
      return "";
    }
    queryParams.put("changeSetOntologyIdParam", ontologyId);
    return String.format(
        "%s IN (SELECT entity_relationship.toId FROM entity_relationship "
            + "WHERE entity_relationship.fromEntity = 'ontology' "
            + "AND entity_relationship.fromId = :changeSetOntologyIdParam "
            + "AND entity_relationship.toEntity = 'ontologyChangeSet' "
            + "AND entity_relationship.relation = %d "
            + "AND entity_relationship.deleted = FALSE)",
        qualifyColumn(tableName, "id"), Relationship.CONTAINS.ordinal());
  }

  private static String qualifyColumn(String tableName, String column) {
    return nullOrEmpty(tableName) ? column : tableName + '.' + column;
  }

  private static boolean tableMatches(String tableName, String expectedTable) {
    // EntityDAO's default list and count paths omit the table name when building conditions.
    return nullOrEmpty(tableName) || tableName.contains(expectedTable);
  }

  public ResourceContext getResourceContext(String entityType) {
    if (queryParams.containsKey("service") && queryParams.get("service") != null) {
      return new ResourceContext<>(
          Entity.getServiceType(entityType), null, queryParams.get("service"));
    } else if (queryParams.containsKey(Entity.DATABASE)
        && queryParams.get(Entity.DATABASE) != null) {
      return new ResourceContext<>(Entity.DATABASE, null, queryParams.get(Entity.DATABASE));
    } else if (queryParams.containsKey(Entity.DATABASE_SCHEMA)
        && queryParams.get(Entity.DATABASE_SCHEMA) != null) {
      return new ResourceContext<>(
          Entity.DATABASE_SCHEMA, null, queryParams.get(Entity.DATABASE_SCHEMA));
    } else if (queryParams.containsKey(Entity.API_COLLECTION)
        && queryParams.get(Entity.API_COLLECTION) != null) {
      return new ResourceContext<>(
          Entity.API_COLLECTION, null, queryParams.get(Entity.API_COLLECTION));
    }
    return new ResourceContext<>(entityType);
  }

  /**
   * Get the parent entity ResourceContext when filtering by entityId and entityType.
   * This is used for authorization checks on the parent entity (e.g., checking VIEW_QUERIES
   * permission on a table when listing queries for that table).
   *
   * <p>Resolve the parent before authorization so a mismatched type cannot produce an empty context
   * that skips entity-based policy conditions.
   *
   * @return ResourceContext for the parent entity, or null if entityId/entityType not specified
   * @throws EntityNotFoundException if the id does not identify an entity of the requested type
   */
  public ResourceContext<?> getParentResourceContext() {
    String entityId = queryParams.get("entityId");
    String parentEntityType = queryParams.get("entityType");
    if (!nullOrEmpty(entityId) && !nullOrEmpty(parentEntityType)) {
      ResourceContext<?> parentResourceContext =
          new ResourceContext<>(parentEntityType, UUID.fromString(entityId), null);
      if (parentResourceContext.getEntity() == null) {
        throw EntityNotFoundException.byMessage(
            CatalogExceptionMessage.entityNotFound(parentEntityType, entityId));
      }
      return parentResourceContext;
    }
    return null;
  }

  /** Filters context memories down to the knowledge pills extracted from a given context file. */
  private String getSourceFileCondition() {
    String sourceFileId = queryParams.get("sourceFileId");
    String result = "";
    if (!nullOrEmpty(sourceFileId)) {
      queryParams.put("sourceFileIdParam", sourceFileId);
      result =
          String.format(
              "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
                  + "WHERE entity_relationship.fromEntity = 'contextFile' "
                  + "AND entity_relationship.fromId = :sourceFileIdParam "
                  + "AND entity_relationship.relation = %d))",
              Relationship.MENTIONED_IN.ordinal());
    }
    return result;
  }

  /** Filters context memories down to the knowledge pills extracted from any source entity. */
  private String getSourceEntityCondition() {
    String sourceEntityId = queryParams.get("sourceEntityId");
    String result = "";
    if (!nullOrEmpty(sourceEntityId)) {
      queryParams.put("sourceEntityIdParam", sourceEntityId);
      result =
          String.format(
              "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
                  + "WHERE entity_relationship.fromId = :sourceEntityIdParam "
                  + "AND entity_relationship.relation = %d))",
              Relationship.MENTIONED_IN.ordinal());
    }
    return result;
  }

  /**
   * Filters context memories down to the knowledge pills whose primaryEntity is the given asset.
   * Edge direction: primaryEntity --APPLIED_TO--> contextMemory, so the memory is the {@code toId}.
   */
  private String getPrimaryEntityCondition() {
    String primaryEntityId = queryParams.get("primaryEntityId");
    String result = "";
    if (!nullOrEmpty(primaryEntityId)) {
      queryParams.put("primaryEntityIdParam", primaryEntityId);
      result =
          String.format(
              "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
                  + "WHERE entity_relationship.fromId = :primaryEntityIdParam "
                  + "AND entity_relationship.toEntity = 'contextMemory' "
                  + "AND entity_relationship.relation = %d))",
              Relationship.APPLIED_TO.ordinal());
    }
    return result;
  }

  /**
   * Documents by the stored asset they are a view of. A chat attachment is one such asset, and this
   * is how a link to it finds the document to open.
   */
  public String getAssetCondition() {
    String assetId = queryParams.get("assetId");
    if (nullOrEmpty(assetId)) {
      return "";
    }
    queryParams.put("assetIdParam", assetId);
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return "JSON_UNQUOTE(JSON_EXTRACT(json, '$.assetId')) = :assetIdParam";
    }
    return "json->>'assetId' = :assetIdParam";
  }

  public String getFolderCondition() {
    String folderId = queryParams.get("folderId");
    if (nullOrEmpty(folderId)) {
      return "";
    }
    queryParams.put("folderIdParam", folderId);
    return String.format(
        "(id IN (SELECT entity_relationship.toId FROM entity_relationship "
            + "WHERE entity_relationship.fromId = :folderIdParam "
            + "AND entity_relationship.fromEntity = 'folder' "
            + "AND entity_relationship.toEntity = 'contextFile' "
            + "AND entity_relationship.relation = %d))",
        Relationship.CONTAINS.ordinal());
  }

  /** One level of the folder tree: the folders inside a folder, or the ones inside none. */
  private String getFolderLevelCondition(String tableName) {
    String parentFolderId = queryParams.get(PARENT_FOLDER_ID);
    String condition = "";
    if (!nullOrEmpty(parentFolderId)) {
      condition =
          "(id IN (SELECT toId FROM entity_relationship WHERE fromId = :parentFolderId AND "
              + IS_SUBFOLDER
              + "))";
    } else if (Boolean.parseBoolean(queryParams.get(ROOT_FOLDERS_ONLY))) {
      String folderId = tableName == null ? "id" : tableName + ".id";
      condition =
          String.format(
              "(NOT EXISTS (SELECT 1 FROM entity_relationship WHERE toId = %s AND %s))",
              folderId, IS_SUBFOLDER);
    }
    return condition;
  }

  private String getAssignee() {
    String assigneeIds = queryParams.get("assigneeIds");
    if (assigneeIds != null) {
      return String.format(
          "(id IN (SELECT %s FROM entity_relationship "
              + "WHERE entity_relationship.fromEntity IN ('user', 'team') "
              + "AND entity_relationship.fromId IN (%s) "
              + "AND entity_relationship.relation = %d))",
          taskIdOperand("entity_relationship.toId"),
          assigneeIds,
          Relationship.ASSIGNED_TO.ordinal());
    }

    String assigneeId = queryParams.get("assigneeId");
    if (assigneeId != null) {
      queryParams.put("assigneeIdParam", assigneeId);
      return String.format(
          "(id IN (SELECT %s FROM entity_relationship "
              + "WHERE entity_relationship.fromEntity IN ('user', 'team') "
              + "AND entity_relationship.fromId = :assigneeIdParam "
              + "AND entity_relationship.relation = %d))",
          taskIdOperand("entity_relationship.toId"), Relationship.ASSIGNED_TO.ordinal());
    }

    String assigneeFqn = queryParams.get("assignee");
    if (nullOrEmpty(assigneeFqn)) {
      return "";
    }
    String hashCsv =
        Arrays.stream(assigneeFqn.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(ListFilter::hashUserName)
            .collect(Collectors.joining(","));
    String inCondition = buildIndexedBindParams("assigneeFqnHash", hashCsv);
    return String.format(
        "(id IN (SELECT %s FROM entity_relationship er "
            + "INNER JOIN user_entity u ON er.fromId = u.id "
            + "WHERE er.fromEntity = 'user' "
            + "AND u.nameHash IN (%s) "
            + "AND er.relation = %d) "
            + "OR id IN (SELECT %s FROM entity_relationship er "
            + "INNER JOIN team_entity t ON er.fromId = t.id "
            + "WHERE er.fromEntity = 'team' "
            + "AND t.nameHash IN (%s) "
            + "AND er.relation = %d))",
        taskIdOperand("er.toId"),
        inCondition,
        Relationship.ASSIGNED_TO.ordinal(),
        taskIdOperand("er.toId"),
        inCondition,
        Relationship.ASSIGNED_TO.ordinal());
  }

  /**
   * Tasks that any of the given users or teams review or are assigned, by comma-separated id. A
   * vote removes the voter from a task's assignees, so a reviewer's own listing keeps the task
   * through the reviewer relationship.
   */
  private String getTaskReviewerOrAssigneeCondition() {
    String ids = queryParams.get("reviewerOrAssigneeIds");
    if (nullOrEmpty(ids)) {
      return "";
    }
    return String.format(
        "(id IN (SELECT %s FROM entity_relationship "
            + "WHERE entity_relationship.fromEntity IN ('user', 'team') "
            + "AND entity_relationship.fromId IN (%s) "
            + "AND entity_relationship.toEntity = 'task' "
            + "AND entity_relationship.relation IN (%d, %d)))",
        taskIdOperand("entity_relationship.toId"),
        buildIndexedBindParams("reviewerOrAssigneeId", ids),
        Relationship.ASSIGNED_TO.ordinal(),
        Relationship.REVIEWS.ordinal());
  }

  private String getTaskSuggestionTypeCondition(String tableName) {
    String suggestionTypes = queryParams.get("suggestionType");
    return nullOrEmpty(suggestionTypes)
        ? ""
        : suggestionTypeInCondition(tableName, suggestionTypes);
  }

  private String suggestionTypeInCondition(String tableName, String suggestionTypes) {
    String json = qualifyColumn(tableName, "json");
    String inCondition = buildIndexedBindParams("suggestionType", suggestionTypes);
    return Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
        ? String.format(
            "JSON_UNQUOTE(JSON_EXTRACT(%s, '$.payload.suggestionType')) IN (%s)", json, inCondition)
        : String.format("%s->'payload'->>'suggestionType' IN (%s)", json, inCondition);
  }

  private String getTaskOntologyReviewCondition(String tableName) {
    String ontologyId = queryParams.get("ontologyReviewOntologyId");
    if (nullOrEmpty(ontologyId)) {
      return "";
    }
    String json = qualifyColumn(tableName, "json");
    return Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
        ? String.format(
            "JSON_UNQUOTE(JSON_EXTRACT(%s, '$.ontologyReview.ontologyId')) = :ontologyReviewOntologyId",
            json)
        : String.format("%s->'ontologyReview'->>'ontologyId' = :ontologyReviewOntologyId", json);
  }

  /**
   * Hash a user/team name (assignee, creator, approver) the same way its stored {@code nameHash} was
   * computed. A user or team {@code nameHash} is {@code buildHash(fullyQualifiedName)} where the FQN
   * is the quoted name (e.g. {@code "john.doe"} for a name containing a dot). Calling {@code
   * buildHash} on the raw name would split it on the dot into two FQN parts and produce a compound
   * hash that never matches, so any name containing a dot would resolve to zero tasks. Quoting first
   * treats the whole name as a single FQN component; {@code quoteName} is a no-op for names that need
   * no quoting, so non-dotted names are unaffected.
   */
  private static String hashUserName(String name) {
    return FullyQualifiedName.buildHash(FullyQualifiedName.quoteName(name));
  }

  /**
   * Filter tasks by the entity they are about.
   * Uses prefix matching to include tasks about sub-entities (e.g., columns when viewing a table).
   * The FQN is converted to a hash to avoid key length limitations.
   */
  private String getAboutEntityCondition() {
    String aboutEntityFqn = queryParams.get("aboutEntity");
    if (nullOrEmpty(aboutEntityFqn)) {
      return "";
    }
    return buildFqnPrefixOrCondition("about", aboutEntityFqn);
  }

  private String getAboutEntityIdsCondition(String tableName) {
    String ids = queryParams.get("aboutEntityIds");
    return nullOrEmpty(ids)
        ? ""
        : String.format(
            "%s IN (SELECT %s FROM entity_relationship WHERE toEntity = '%s' "
                + "AND relation = %d AND deleted = FALSE AND fromId IN (%s))",
            qualifyColumn(tableName, "id"),
            taskIdOperand("toId"),
            Entity.TASK,
            Relationship.MENTIONED_IN.ordinal(),
            buildIndexedBindParams("aboutEntityId", ids));
  }

  private String getAboutEntityTypeCondition(String tableName) {
    return nullOrEmpty(queryParams.get("aboutEntityType"))
        ? ""
        : String.format(
            "%s IN (SELECT %s FROM entity_relationship WHERE fromEntity = :aboutEntityType "
                + "AND toEntity = '%s' AND relation = %d AND deleted = FALSE)",
            qualifyColumn(tableName, "id"),
            taskIdOperand("toId"),
            Entity.TASK,
            Relationship.MENTIONED_IN.ordinal());
  }

  /**
   * Filter tasks/entities by mentioned user.
   * Uses field_relationship table to find entities where the user was mentioned
   * via MENTIONED_IN relationship.
   */
  private String getMentionedUserCondition() {
    String mentionedUser = queryParams.get("mentionedUser");
    if (mentionedUser == null) {
      return "";
    }
    // TaskRepository.storeMentions writes the task id into toFQN and the mentioned
    // user into fromFQNHash (via @BindFQN). field_relationship has no toId column, so
    // selecting one made every mentionedUser query fail with an SQLSyntaxErrorException.
    // hashUserName quotes first, so a dotted name matches whether the caller sends the
    // quoted FQN ("john.doe") or the bare name (john.doe) — bare would otherwise hash
    // as three FQN segments and match nothing.
    queryParams.put("mentionedUserHash", hashUserName(mentionedUser));
    return String.format(
        "(id IN (SELECT %s FROM field_relationship fr "
            + "WHERE fr.fromFQNHash = :mentionedUserHash "
            + "AND fr.toType = '%s' "
            + "AND fr.relation = %d))",
        taskIdOperand("fr.toFQN"), Entity.TASK, Relationship.MENTIONED_IN.ordinal());
  }

  /**
   * Filter tasks by creator. Supports two modes:
   * - createdById: Uses the indexed createdById column for exact UUID match
   * - createdBy: Uses CREATED relationship with FQN lookup
   */
  private String getCreatedByCondition() {
    String createdById = queryParams.get("createdById");
    if (!nullOrEmpty(createdById)) {
      String inCondition = buildIndexedBindParams("createdById", createdById);
      return String.format("createdById IN (%s)", inCondition);
    }

    String createdBy = queryParams.get("createdBy");
    if (nullOrEmpty(createdBy)) {
      return "";
    }
    String hashCsv =
        Arrays.stream(createdBy.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(ListFilter::hashUserName)
            .collect(Collectors.joining(","));
    String inCondition = buildIndexedBindParams("createdByFqnHash", hashCsv);
    return String.format(
        "(id IN (SELECT %s FROM entity_relationship er "
            + "INNER JOIN user_entity u ON er.fromId = u.id "
            + "WHERE er.fromEntity = 'user' "
            + "AND u.nameHash IN (%s) "
            + "AND er.relation = %d))",
        taskIdOperand("er.toId"), inCondition, Relationship.CREATED.ordinal());
  }

  /**
   * Filter by the user recorded in the entity's {@code updatedBy} column (the last writer). For a
   * soft-deleted entity this is the user who archived it, since an archived entity cannot be edited.
   * Matches the generated {@code updatedBy} column directly (plain username, comma-separated list
   * supported). Qualifies the column with the table name when available so it stays unambiguous if a
   * joined table ever exposes its own {@code updatedBy}.
   */
  private String getUpdatedByCondition(String tableName) {
    String updatedBy = queryParams.get("updatedBy");
    if (nullOrEmpty(updatedBy)) {
      return "";
    }
    String columnName = tableName == null ? "updatedBy" : tableName + ".updatedBy";
    String inCondition = buildIndexedBindParams("updatedBy", updatedBy);
    return String.format("%s IN (%s)", columnName, inCondition);
  }

  private String getWorkflowDefinitionIdCondition() {
    String workflowDefinitionId = queryParams.get("workflowDefinitionId");
    return workflowDefinitionId == null ? "" : "workflowDefinitionId = :workflowDefinitionId";
  }

  /**
   * Keeps only the query runner workflows the given user ran. A query runner workflow carries its
   * requester's SQL, so it is read by that requester alone; a run without a recorded requester is
   * left out. Workflows of other types are untouched.
   */
  private String getQueryRunnerRequesterCondition() {
    final String requesterId = queryParams.get(QUERY_RUNNER_REQUESTER_ID);
    if (requesterId == null) {
      return "";
    }
    final String storedRequester =
        Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.request.userId'))"
            : "json->'request'->>'userId'";
    return String.format(
        "(workflowType <> '%s' OR %s = :%s)",
        WorkflowType.QUERY_RUNNER.value(), storedRequester, QUERY_RUNNER_REQUESTER_ID);
  }

  private String getEntityLinkCondition() {
    String entityLinkStr = queryParams.get("entityLink");
    return entityLinkStr == null ? "" : "entityLink = :entityLink";
  }

  /**
   * Matches workflow runs by the md5 of their entityLink, in the exact form the
   * idx_wf_instance_entity_link key takes (2.0.7 migration), so the run list for an entity is an
   * index lookup; entityLink is unbounded TEXT and has no index of its own. See
   * ADR:2026-10-22-governance-workflow-runs-keep-each-entitys-latest-run.
   */
  private String getEntityLinkHashCondition() {
    final String entityLinkHash = queryParams.get("entityLinkHash");
    String condition = "";
    if (entityLinkHash != null) {
      condition =
          Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
              ? "entityLinkHash = :entityLinkHash"
              : "md5(COALESCE(entityLink, '')) = :entityLinkHash";
    }
    return condition;
  }

  /**
   * Both announcement conditions key off their query parameter alone rather than the table name:
   * the generic list and count paths call {@link Filter#getCondition()}, which passes a null table
   * name, so a name-based guard silently drops the predicate. Only {@code AnnouncementResource}
   * sets these parameters, and {@code startTime}/{@code endTime} exist only on that table.
   */
  /**
   * Whether any condition in this filter is derived from the wall clock rather than from stored
   * state. {@code announcementStatus} and {@code active} both compare an announcement's window
   * against {@code System.currentTimeMillis()}, so the same query returns different rows as
   * announcements cross their start and end times — with no write to invalidate a cached count.
   *
   * <p>{@link org.openmetadata.service.cache.ListCountCache} hashes only {@code queryParams}, so
   * a time window can change while a cached count is still live. These filters therefore bypass
   * the count cache.
   */
  public boolean isTimeDependent() {
    return queryParams.containsKey("announcementStatus") || queryParams.containsKey("active");
  }

  private String getActiveCondition() {
    String active = queryParams.get("active");
    if (active == null) {
      return "";
    }

    long now = System.currentTimeMillis();

    if (Boolean.parseBoolean(active)) {
      return String.format("(startTime <= %d AND endTime >= %d)", now, now);
    }

    return String.format("(startTime > %d OR endTime < %d)", now, now);
  }

  private String getAnnouncementTypeCondition() {
    String announcementType = queryParams.get("announcementType");
    return announcementType == null ? "" : "type = :announcementType";
  }

  /** A system announcement is one with no entityLink; only AnnouncementResource sets this. */
  private String getSystemAnnouncementCondition() {
    String systemAnnouncement = queryParams.get("systemAnnouncement");
    String condition = "";
    if (systemAnnouncement != null) {
      condition =
          Boolean.parseBoolean(systemAnnouncement)
              ? "entityLink IS NULL"
              : "entityLink IS NOT NULL";
    }
    return condition;
  }

  /**
   * An announcement's stored {@code status} is only a snapshot of its last write, so the generated
   * {@code status} column still reads {@code Active} once the window has closed. Deriving the
   * status from the window instead keeps the filter honest, and both {@code startTime} and {@code
   * endTime} are indexed.
   *
   * <p>Read from {@code announcementStatus} rather than {@code status} so the generic status
   * condition, which other resources share, keeps matching the column it means.
   */
  private String getAnnouncementStatusCondition() {
    String status = queryParams.get("announcementStatus");
    if (status == null) {
      return "";
    }

    long now = System.currentTimeMillis();

    return switch (AnnouncementStatus.fromValue(status)) {
      case Active -> String.format("(startTime <= %d AND endTime >= %d)", now, now);
      case Expired -> String.format("endTime < %d", now);
      case Scheduled -> String.format("startTime > %d", now);
    };
  }

  private String getEntityStatusCondition(String tableName) {
    String entityStatus = queryParams.get("entityStatus");
    if (entityStatus == null || entityStatus.trim().isEmpty()) {
      return "";
    }

    Set<String> validStatuses =
        Entity.getEntityTypesWithLifecycleStage().stream()
            .map(Entity::getEntityRepository)
            .filter(
                repository ->
                    repository
                        .getDao()
                        .getTableName()
                        .equals(entityTableName == null ? tableName : entityTableName))
            .flatMap(repository -> repository.getEntityLifecycle().stageCodes().stream())
            .collect(Collectors.toSet());
    List<String> statusValues =
        Arrays.stream(entityStatus.split(","))
            .map(String::trim)
            .filter(Predicate.not(String::isEmpty))
            .filter(validStatuses::contains)
            .toList();

    if (statusValues.isEmpty()) {
      return "1 = 0";
    }

    List<String> bindParams = new ArrayList<>();
    for (int i = 0; i < statusValues.size(); i++) {
      String key = "entityStatus_" + i;
      queryParams.put(key, statusValues.get(i));
      bindParams.add(":" + key);
    }
    String inCondition = String.join(",", bindParams);

    // glossary_term_entity has indexed entityStatus column, use it directly
    if (Entity.getCollectionDAO().glossaryTermDAO().getTableName().equals(tableName)) {
      return String.format("entityStatus IN (%s)", inCondition);
    }

    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return String.format(
          "JSON_UNQUOTE(JSON_EXTRACT(json, '$.entityStatus')) IN (%s)", inCondition);
    } else {
      return String.format("json->>'entityStatus' IN (%s)", inCondition);
    }
  }

  private String getAgentTypeCondition() {
    String agentTypes = queryParams.get("agentType");
    if (agentTypes == null || agentTypes.trim().isEmpty()) {
      return "";
    } else {
      String inCondition = buildIndexedBindParams("agentType", agentTypes);
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        return String.format("JSON_EXTRACT(json, '$.agentType') IN (%s)", inCondition);
      } else {
        return String.format("json->>'agentType' IN (%s)", inCondition);
      }
    }
  }

  public String getProviderCondition(String tableName) {
    String provider = queryParams.get("provider");
    if (provider == null) {
      return "";
    } else {
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        return tableName == null
            ? "JSON_EXTRACT(json, '$.provider') = :provider"
            : String.format("JSON_EXTRACT(%s.json, '$.provider') = :provider", tableName);
      } else {
        return tableName == null
            ? "json->>'provider' = :provider"
            : String.format("%s.json->>'provider' = :provider", tableName);
      }
    }
  }

  // Negated mirror of getProviderCondition, used to hide platform-managed services (provider
  // 'system') from user-facing listings. COALESCE is required: user-created entities have no
  // provider key at all, and in SQL `NULL <> 'system'` is NULL, which would drop every such row.
  public String getExcludeProviderCondition(String tableName) {
    String provider = queryParams.get("excludeProvider");
    String result = "";
    if (!nullOrEmpty(provider)) {
      String column = tableName == null ? "json" : tableName + ".json";
      result =
          Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
              ? String.format(
                  "COALESCE(JSON_UNQUOTE(JSON_EXTRACT(%s, '$.provider')), '') <> :excludeProvider",
                  column)
              : String.format("COALESCE(%s->>'provider', '') <> :excludeProvider", column);
    }
    return result;
  }

  // Filters service entities by connector type (e.g. 'Snowflake'). Deliberately separate from
  // getServiceTypeCondition, whose `serviceType` param means "the service a pipeline belongs to"
  // and which is a no-op for every table except pipeline_entity. Every service table exposes
  // serviceType as a generated column, so this reads the column rather than the JSON blob.
  public String getConnectorTypeCondition(String tableName) {
    String connectorTypes = queryParams.get("connectorType");
    String result = "";
    if (!nullOrEmpty(connectorTypes)) {
      String inCondition = buildIndexedBindParams("connectorType", connectorTypes);
      String column = tableName == null ? "serviceType" : tableName + ".serviceType";
      result = String.format("%s IN (%s)", column, inCondition);
    }
    return result;
  }

  private String getEventSubscriptionAlertType() {
    String alertType = queryParams.get("alertType");
    if (alertType == null) {
      return "";
    } else {
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        return "JSON_UNQUOTE(JSON_EXTRACT(json, '$.alertType')) = :alertType";
      } else {
        return "json->>'alertType' = :alertType";
      }
    }
  }

  private String getNotificationTemplateCondition() {
    String notificationTemplate = queryParams.get("notificationTemplate");
    if (notificationTemplate == null) {
      return "";
    } else {
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        return "JSON_UNQUOTE(JSON_EXTRACT(json, '$.notificationTemplate.id')) = :notificationTemplate";
      } else {
        return "json->'notificationTemplate'->>'id' = :notificationTemplate";
      }
    }
  }

  private String getTestCaseResolutionStatusType() {
    String testFailureStatus = queryParams.get("testCaseResolutionStatusType");
    String result = "";
    if (!nullOrEmpty(testFailureStatus)) {
      String inCondition =
          buildIndexedBindParams("testCaseResolutionStatusType", testFailureStatus);
      result = String.format("testCaseResolutionStatusType IN (%s)", inCondition);
    }
    return result;
  }

  // Scopes the test_case_resolution_status_time_series listing to the test cases contained in
  // a test definition; testDefinitionId is only set by TestCaseResolutionStatusResource#list.
  private String getTestDefinitionCondition() {
    String testDefinitionId = queryParams.get("testDefinitionId");
    String result = "";
    if (!nullOrEmpty(testDefinitionId)) {
      result =
          String.format(
              "entityFQNHash IN (SELECT tdtc.fqnHash FROM test_case tdtc "
                  + "INNER JOIN entity_relationship tder ON tder.toId = tdtc.id "
                  + "WHERE tder.fromId = :testDefinitionId AND tder.fromEntity = '%s' "
                  + "AND tder.toEntity = '%s' AND tder.relation = %d)",
              Entity.TEST_DEFINITION, Entity.TEST_CASE, Relationship.CONTAINS.ordinal());
    }
    return result;
  }

  // Scopes the test_case_resolution_status_time_series listing to the test cases directly owned
  // by a user or team (owners inherited from the table are resolved at read time and are not
  // visible to SQL); testCaseOwnerId is only set by TestCaseResolutionStatusResource#list.
  private String getTestCaseOwnerCondition() {
    String testCaseOwnerId = queryParams.get("testCaseOwnerId");
    String result = "";
    if (!nullOrEmpty(testCaseOwnerId)) {
      result =
          String.format(
              "entityFQNHash IN (SELECT tcotc.fqnHash FROM test_case tcotc "
                  + "INNER JOIN entity_relationship tcoer ON tcoer.toId = tcotc.id "
                  + "WHERE tcoer.fromId = :testCaseOwnerId AND tcoer.fromEntity IN ('%s', '%s') "
                  + "AND tcoer.toEntity = '%s' AND tcoer.relation = %d)",
              Entity.USER, Entity.TEAM, Entity.TEST_CASE, Relationship.OWNS.ordinal());
    }
    return result;
  }

  // Scopes the test_case_resolution_status_time_series listing to the test cases with no direct
  // user or team owner, which is what the owner dimension's "No Owner" incident group holds;
  // testCaseUnowned is only set by TestCaseResolutionStatusResource#list.
  private String getTestCaseUnownedCondition() {
    String result = "";
    if (Boolean.parseBoolean(queryParams.get("testCaseUnowned"))) {
      result =
          String.format(
              "entityFQNHash IN (SELECT uotc.fqnHash FROM test_case uotc WHERE NOT EXISTS ("
                  + "SELECT 1 FROM entity_relationship uoer WHERE uoer.toId = uotc.id "
                  + "AND uoer.fromEntity IN ('%s', '%s') AND uoer.toEntity = '%s' "
                  + "AND uoer.relation = %d))",
              Entity.USER, Entity.TEAM, Entity.TEST_CASE, Relationship.OWNS.ordinal());
    }
    return result;
  }

  // The flat listing's take on getIncidentDateRangeCondition: the range applies to the incident a
  // record belongs to, so a drill-down from a group lists the incidents that group counted.
  private String getIncidentListDateRangeCondition() {
    String column = "tli." + getIncidentDateColumn(queryParams.get("incidentListDateField"));
    String clauses =
        getIncidentDateClauses(
            column, queryParams.get("incidentListStartTs"), queryParams.get("incidentListEndTs"));
    return clauses.isEmpty()
        ? ""
        : String.format(
            "stateId IN (SELECT tli.stateId FROM test_case_incident tli WHERE %s)", clauses);
  }

  // The incident grouping query (TestCaseResolutionStatusRepository#listIncidentGroups) reduces
  // test_case_resolution_status_time_series records to one latest row per stateId in a CTE
  // aliased {@code i} (createdAt/updatedAt are the chain's first/last record timestamps) and
  // joins test_case as {@code tc}. The incident* query params below are only set by
  // TestCaseResolutionStatusResource (incidentAssignee also by the flat list, where it compares
  // the record's assignee column — the generic "assignee" param belongs to the task listing).
  private String getIncidentAssigneeCondition() {
    String assignee = queryParams.get("incidentAssignee");
    return nullOrEmpty(assignee) ? "" : "assignee = :incidentAssignee";
  }

  // An incident's severity as it stands, from the groups' incident summary column; the flat
  // listing reads the same value off the status record itself. Both take comma-separated
  // severities, with NO_INCIDENT_SEVERITY standing for an incident that has none.
  private String getIncidentSeverityCondition() {
    return incidentSeverityCondition("incidentSeverity", "severity");
  }

  private String getIncidentListSeverityCondition() {
    String severity =
        Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
            ? "JSON_UNQUOTE(JSON_EXTRACT(json, '$.severity'))"
            : "json->>'severity'";
    return incidentSeverityCondition("incidentListSeverity", severity);
  }

  private String incidentSeverityCondition(String param, String severity) {
    String value = queryParams.get(param);
    return nullOrEmpty(value)
        ? ""
        : "(" + String.join(" OR ", severityAlternatives(param, severity, value)) + ")";
  }

  private List<String> severityAlternatives(String param, String severity, String value) {
    List<String> values = Arrays.stream(value.split(",")).map(String::trim).toList();
    String graded =
        values.stream()
            .filter(severityValue -> !NO_INCIDENT_SEVERITY.equals(severityValue))
            .collect(Collectors.joining(","));
    List<String> alternatives = new ArrayList<>();
    if (!graded.isEmpty()) {
      alternatives.add(
          String.format("%s IN (%s)", severity, buildIndexedBindParams(param, graded)));
    }
    if (values.contains(NO_INCIDENT_SEVERITY)) {
      alternatives.add(severity + " IS NULL");
    }
    return alternatives;
  }

  private String getIncidentDomainCondition() {
    return nullOrEmpty(queryParams.get("incidentDomainId"))
        ? ""
        : testCaseInDomainCondition("tc", "incidentDomainId");
  }

  // The incidents a DomainOnlyAccessRole caller may read (EntityUtil#domainOnlyAccessDomainIds).
  // An incident is authorized against its test case's table, which TestCaseResourceContext
  // resolves from the entity link, so the table's own or inherited domain decides, and a table in
  // no domain passes hasDomain(). Groups are counted in SQL, so the rows they count are scoped
  // here (ADR:2026-12-21-incident-groups-count-only-incidents-a-domain-only-caller-may-read).
  private String getIncidentDomainAccessCondition() {
    String domainIds = queryParams.get("incidentAccessDomainId");
    String condition = "";
    if (NULL_PARAM.equals(domainIds)) {
      condition = inNoDomainCondition(testedTableDomainLevels("tc"));
    } else if (!nullOrEmpty(domainIds)) {
      List<UnaryOperator<String>> tableLevels = testedTableDomainLevels("tc");
      condition =
          String.format(
              "(%s OR %s)",
              inNoDomainCondition(tableLevels),
              inNearestDomainCondition(tableLevels, "incidentAccessDomainId"));
    }
    return condition;
  }

  // The flat listing's take on getIncidentDomainCondition, so a drill-down from a group in a
  // domain lists the incidents that group counted.
  private String getIncidentListDomainCondition() {
    return nullOrEmpty(queryParams.get("incidentListDomainId"))
        ? ""
        : "entityFQNHash IN (SELECT dtc.fqnHash FROM test_case dtc WHERE "
            + testCaseInDomainCondition("dtc", "incidentListDomainId")
            + ")";
  }

  // A test case is in the domain it has itself or, as is usual, the one its table has — which the
  // table may in turn inherit from its schema, database or service. Inherited domains are resolved
  // at read time and leave no relationship on the entity that inherits them, and a level inherits
  // only when it has no domain of its own: the nearest level with one decides. The param holds the
  // domain and its sub-domains.
  private String testCaseInDomainCondition(String testCaseAlias, String domainParam) {
    return inNearestDomainCondition(testCaseDomainLevels(testCaseAlias), domainParam);
  }

  private String inNearestDomainCondition(List<UnaryOperator<String>> levels, String domainParam) {
    String inDomain =
        " AND "
            + DOMAIN_RELATION_ALIAS
            + ".fromId IN ("
            + buildIndexedBindParams(domainParam, queryParams.get(domainParam))
            + ")";
    return IntStream.range(0, levels.size())
        .mapToObj(i -> nearestDomainLevel(levels.subList(0, i), levels.get(i), inDomain))
        .collect(Collectors.joining(" OR ", "(", ")"));
  }

  private static String nearestDomainLevel(
      List<UnaryOperator<String>> nearer, UnaryOperator<String> level, String inDomain) {
    return Stream.concat(
            nearer.stream().map(nearerLevel -> "NOT " + nearerLevel.apply("")),
            Stream.of(level.apply(inDomain)))
        .collect(Collectors.joining(" AND ", "(", ")"));
  }

  private static String inNoDomainCondition(List<UnaryOperator<String>> levels) {
    return levels.stream()
        .map(level -> "NOT " + level.apply(""))
        .collect(Collectors.joining(" AND ", "(", ")"));
  }

  // Each level, nearest first, as a domain-relationship EXISTS narrowed by the filter it is given.
  private static List<UnaryOperator<String>> testCaseDomainLevels(String testCaseAlias) {
    return Stream.concat(
            Stream.<UnaryOperator<String>>of(filter -> ownDomainExists(testCaseAlias, filter)),
            testedTableDomainLevels(testCaseAlias).stream())
        .toList();
  }

  private static List<UnaryOperator<String>> testedTableDomainLevels(String testCaseAlias) {
    return TEST_CASE_DOMAIN_ANCESTORS.stream()
        .<UnaryOperator<String>>map(
            ancestor -> filter -> ancestor.domainExists(testCaseAlias, filter))
        .toList();
  }

  private static String ownDomainExists(String testCaseAlias, String filter) {
    return String.format(
        "EXISTS (SELECT 1 FROM entity_relationship %s WHERE %s.toId = %s.id "
            + "AND %s.toEntity = '%s' AND %s.fromEntity = '%s' AND %s.relation = %d%s)",
        DOMAIN_RELATION_ALIAS,
        DOMAIN_RELATION_ALIAS,
        testCaseAlias,
        DOMAIN_RELATION_ALIAS,
        Entity.TEST_CASE,
        DOMAIN_RELATION_ALIAS,
        Entity.DOMAIN,
        DOMAIN_RELATION_ALIAS,
        Relationship.HAS.ordinal(),
        filter);
  }

  // An ancestor of a test case found by its hash column, which holds the leading fqnDepth hashed
  // segments of the test case's fqnHash.
  private record TestCaseAncestor(
      String entityType, String tableName, String hashColumn, int fqnDepth) {

    String domainExists(String testCaseAlias, String filter) {
      return String.format(
          "EXISTS (SELECT 1 FROM %s da INNER JOIN entity_relationship %s "
              + "ON %s.toId = da.id AND %s.toEntity = '%s' "
              + "WHERE da.%s = LEFT(%s.fqnHash, %d) "
              + "AND %s.fromEntity = '%s' AND %s.relation = %d%s)",
          tableName,
          DOMAIN_RELATION_ALIAS,
          DOMAIN_RELATION_ALIAS,
          DOMAIN_RELATION_ALIAS,
          entityType,
          hashColumn,
          testCaseAlias,
          fqnHashPrefixLength(),
          DOMAIN_RELATION_ALIAS,
          Entity.DOMAIN,
          DOMAIN_RELATION_ALIAS,
          Relationship.HAS.ordinal(),
          filter);
    }

    private int fqnHashPrefixLength() {
      return fqnDepth * FQN_HASH_SEGMENT_LENGTH + (fqnDepth - 1) * Entity.SEPARATOR.length();
    }
  }

  private String getIncidentDateRangeCondition() {
    return getIncidentDateClauses(
        "i." + getIncidentDateColumn(queryParams.get("incidentDateField")),
        queryParams.get("incidentStartTs"),
        queryParams.get("incidentEndTs"));
  }

  private static String getIncidentDateClauses(String column, String start, String end) {
    List<String> clauses = new ArrayList<>();
    if (!nullOrEmpty(start)) {
      clauses.add(String.format("%s >= %s", column, Long.parseLong(start)));
    }
    if (!nullOrEmpty(end)) {
      clauses.add(String.format("%s <= %s", column, Long.parseLong(end)));
    }
    return String.join(" AND ", clauses);
  }

  private static String getIncidentDateColumn(String dateField) {
    return dateField == null
        ? IncidentDateField.CREATED_AT.value()
        : IncidentDateField.fromValue(dateField).value();
  }

  /** Every override of {@link #getCondition(String)} must add this, or it lists unreadable rows. */
  protected final String getAccessScopeCondition(String tableName) {
    return accessScope.sqlCondition(tableName != null ? tableName : entityTableName);
  }

  public String getIncludeCondition(String tableName) {
    String columnName = tableName == null ? "deleted" : tableName + ".deleted";
    // Exhaustive on purpose: ALL must stay a named "" and not a siloed fall-through that a
    // refactor could turn back into a deleted clause (invalid on time-series tables).
    return switch (include) {
      case NON_DELETED -> columnName + " = FALSE";
      case DELETED -> columnName + " = TRUE";
      case ALL -> "";
    };
  }

  public String getDatabaseCondition(String tableName) {
    String database = queryParams.get("database");
    String databaseRegex = queryParams.get("databaseRegex");
    if (nullOrEmpty(database) && nullOrEmpty(databaseRegex)) {
      return "";
    }
    String hashCondition = "TRUE";
    String regexCondition = "TRUE";
    if (!nullOrEmpty(database)) {
      hashCondition = getFqnPrefixCondition(tableName, database, "database");
    }
    if (!nullOrEmpty(databaseRegex)) {
      regexCondition = getFqnRegexCondition(tableName, databaseRegex, "database");
    }
    return String.format("(%s AND %s)", hashCondition, regexCondition);
  }

  public String getDatabaseSchemaCondition(String tableName) {
    String databaseSchema = queryParams.get("databaseSchema");
    String databaseSchemaRegex = queryParams.get("databaseSchemaRegex");
    if (nullOrEmpty(databaseSchema) && nullOrEmpty(databaseSchemaRegex)) {
      return "";
    }
    String hashCondition = "TRUE";
    String regexCondition = "TRUE";
    if (!nullOrEmpty(databaseSchema)) {
      if (!nullOrEmpty(tableName)
          && (tableName.equals("table_entity") || tableName.equals("stored_procedure_entity"))) {
        String databaseSchemaHash = FullyQualifiedName.buildHash(databaseSchema);
        queryParams.put("databaseSchemaHashExact", databaseSchemaHash);
        // Exact hash match — regex is not applied for these entity tables
        return String.format("%s.databaseSchemaHash = :databaseSchemaHashExact", tableName);
      }
      hashCondition = getFqnPrefixCondition(tableName, databaseSchema, "databaseSchema");
    }

    if (!nullOrEmpty(databaseSchemaRegex)) {
      regexCondition = getFqnRegexCondition(tableName, databaseSchemaRegex, "databaseSchema");
    }

    return String.format("(%s AND %s)", hashCondition, regexCondition);
  }

  public String getTableNameRegexCondition(String tableName) {
    String tableParamRegex = queryParams.get("tableRegex");
    if (nullOrEmpty(tableParamRegex)) {
      return "";
    }
    return getFqnRegexCondition(tableName, tableParamRegex, "table");
  }

  public String getServiceCondition(String tableName) {
    String service = queryParams.get("service");
    if (service == null || service.isEmpty()) {
      return "";
    }
    // Special handling for pipeline_entity - use entity_relationship join
    if (tableName != null && tableName.equals("pipeline_entity")) {
      queryParams.put("serviceNameParam", service);
      String entityIdColumn = tableName + ".id";
      return String.format(
          "(EXISTS (SELECT 1 FROM entity_relationship er JOIN pipeline_service_entity pse ON er.fromId = pse.id WHERE er.toId = %s AND er.fromEntity = 'pipelineService' AND er.toEntity = 'pipeline' AND er.relation = 0 AND pse.name = :serviceNameParam))",
          entityIdColumn);
    }
    return getFqnPrefixCondition(tableName, EntityInterfaceUtil.quoteName(service), "service");
  }

  public String getServiceTypeCondition(String tableName) {
    String serviceType = queryParams.get("serviceType");
    if (serviceType == null || serviceType.isEmpty()) {
      return "";
    }
    if (tableName != null && tableName.equals("pipeline_entity")) {
      queryParams.put("serviceTypeParam", serviceType);
      return String.format(
          "JSON_UNQUOTE(JSON_EXTRACT(%s.json, '$.serviceType')) = :serviceTypeParam", tableName);
    }
    return "";
  }

  public String getTestSuiteFQNCondition() {
    String testSuiteName = queryParams.get("testSuite");
    return testSuiteName == null ? "" : getFqnPrefixCondition(null, testSuiteName, "testSuite");
  }

  String getDomainCondition(String tableName) {
    String domainId = getQueryParam("domainId");
    String entityIdColumn = nullOrEmpty(tableName) ? "id" : (tableName + ".id");
    String domainAccessControl = getQueryParam("domainAccessControl");
    if (domainId == null) {
      return "";
    }

    if (NULL_PARAM.equals(domainId)) {
      String entityType = getQueryParam("entityType");
      String entityTypeCondition = "";
      if (!nullOrEmpty(entityType)) {
        queryParams.put("domainEntityType", entityType);
        entityTypeCondition = "AND entity_relationship.toEntity = :domainEntityType";
      }
      return String.format(
          "(%s NOT IN (SELECT entity_relationship.toId FROM entity_relationship WHERE entity_relationship.fromEntity='domain' %s AND relation=10))",
          entityIdColumn, entityTypeCondition);
    }

    String domainInClause = domainIdList(domainId.replace("'", ""));

    if (Boolean.TRUE.toString().equals(domainAccessControl)) {
      return orSystemProvided(domainAccessCondition(entityIdColumn, domainInClause), tableName);
    }

    return String.format(
        "(%s in (SELECT entity_relationship.toId FROM entity_relationship WHERE entity_relationship.fromEntity='domain'%s AND entity_relationship.fromId IN (%s) AND "
            + "relation=10))",
        entityIdColumn, domainEntityTypeCondition("entity_relationship"), domainInClause);
  }

  // Keeps system-provided rows too when the list asks (e.g. Tier and PII under any pick).
  private String orSystemProvided(String condition, String tableName) {
    if (!Boolean.parseBoolean(getQueryParam(KEEPS_SYSTEM_PROVIDED))) {
      return condition;
    }
    String column = nullOrEmpty(tableName) ? "json" : tableName + ".json";
    String provider =
        Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
            ? String.format("JSON_UNQUOTE(JSON_EXTRACT(%s, '$.provider'))", column)
            : String.format("%s->>'provider'", column);
    return String.format("(%s OR %s = '%s')", condition, provider, ProviderType.SYSTEM.value());
  }

  // Keeps entities with no domain or with a listed one. Postgres hashes every domain link in the
  // database for the OR form before returning a row, so it gets one anti-join; MySQL checks the
  // OR per row and is faster with it (e.g. one index lookup less per table that has a domain).
  private String domainAccessCondition(String entityIdColumn, String domainIds) {
    String hasDomain =
        "SELECT 1 FROM entity_relationship er WHERE er.relation=10 AND er.fromEntity='domain'"
            + domainEntityTypeCondition("er")
            + " AND er.toId = "
            + entityIdColumn;
    String listedDomain =
        "SELECT er2.toId FROM entity_relationship er2 WHERE er2.relation=10 AND er2.fromEntity='domain'"
            + domainEntityTypeCondition("er2")
            + " AND er2.fromId IN ("
            + domainIds
            + ")";
    return Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
        ? String.format("(NOT EXISTS (%s) OR %s IN (%s))", hasDomain, entityIdColumn, listedDomain)
        : String.format(
            "(NOT EXISTS (%s AND NOT EXISTS (%s AND er2.toId = er.toId)))",
            hasDomain, listedDomain);
  }

  // Domain ids are inlined as canonical UUIDs rather than bound, so Postgres plans each statement
  // with the selected domains' real asset counts; a generic plan guesses an average domain (e.g. it
  // scans a whole schema for an empty domain, or probes every asset of a large one).
  private String domainIdList(String domainIds) {
    List<String> ids =
        Arrays.stream(domainIds.split(",")).map(String::trim).filter(id -> !id.isEmpty()).toList();
    List<String> uuids = ids.stream().map(ListFilter::canonicalUuid).toList();
    return ids.isEmpty() || uuids.contains(null)
        ? buildIndexedBindParams("domainId", domainIds)
        : uuids.stream().map(id -> "'" + id + "'").collect(Collectors.joining(","));
  }

  private static String canonicalUuid(String value) {
    try {
      return UUID.fromString(value).toString();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  // Keeps a domain's membership rows to the listed type, so a table list doesn't collect the
  // domain's other assets (e.g. its dashboards) before matching ids. Inlined for the same planning
  // reason as the ids; it is an entity type name (e.g. "table"), never user input.
  private String domainEntityTypeCondition(String alias) {
    String entityType = getQueryParam("domainEntityType");
    return entityType == null || !ENTITY_TYPE_NAME.matcher(entityType).matches()
        ? ""
        : String.format(" AND %s.toEntity = '%s'", alias, entityType);
  }

  private String getDomainSelfCondition(String tableName) {
    String domainIds = getQueryParam("restrictToDomainIds");
    String result = "";
    if (domainIds != null) {
      String idColumn = nullOrEmpty(tableName) ? "id" : (tableName + ".id");
      String idInClause = buildIndexedBindParams("restrictDomainId", domainIds.replace("'", ""));
      List<String> clauses = new ArrayList<>();
      clauses.add(String.format("%s IN (%s)", idColumn, idInClause));
      clauses.addAll(buildDomainFqnPrefixClauses(tableName));
      result = "(" + String.join(" OR ", clauses) + ")";
    }
    return result;
  }

  private List<String> buildDomainFqnPrefixClauses(String tableName) {
    List<String> clauses = new ArrayList<>();
    String fqnHashes = getQueryParam("restrictToDomainFqnHashes");
    if (!nullOrEmpty(fqnHashes)) {
      String fqnHashColumn = nullOrEmpty(tableName) ? "fqnHash" : (tableName + ".fqnHash");
      int index = 0;
      for (String fqnHash : fqnHashes.split(",")) {
        String key = "restrictDomainFqn_" + index++;
        queryParams.put(key, fqnHash.trim() + Entity.SEPARATOR + "%");
        clauses.add(String.format("%s LIKE :%s", fqnHashColumn, key));
      }
    }
    return clauses;
  }

  private String getOwnerCondition(String tableName) {
    // Generic owner filter for any entity: matches the indexed entity_relationship.fromId.
    // Accepts one or more owner (user/team) ids as a comma-separated value. Callers may pass an
    // optional "ownerToEntity" to constrain the subquery to a single owned entity type.
    String ownerIds = getQueryParam("ownerId");
    if (nullOrEmpty(ownerIds)) {
      return "";
    }
    String entityIdColumn = nullOrEmpty(tableName) ? "id" : (tableName + ".id");
    String inCondition = buildIndexedBindParams("ownerId", ownerIds);
    String toEntityCondition = "";
    String ownerToEntity = getQueryParam("ownerToEntity");
    if (!nullOrEmpty(ownerToEntity)) {
      queryParams.put("ownerToEntityParam", ownerToEntity);
      toEntityCondition = " AND entity_relationship.toEntity = :ownerToEntityParam";
    }
    return String.format(
        "(%s IN (SELECT entity_relationship.toId FROM entity_relationship WHERE entity_relationship.fromEntity IN ('%s', '%s') AND entity_relationship.fromId IN (%s)%s AND relation=%d))",
        entityIdColumn,
        Entity.USER,
        Entity.TEAM,
        inCondition,
        toEntityCondition,
        Relationship.OWNS.ordinal());
  }

  /**
   * Filter tasks by ownership of their target entity (about).
   * This returns tasks where the entity linked through MENTIONED_IN is owned by any of the
   * provided user/team IDs.
   */
  private String getOwnedByCondition() {
    String ownedByIds = getQueryParam("ownedByIds");
    if (ownedByIds == null) {
      return "";
    }

    return String.format(
        "(id IN (SELECT %s FROM entity_relationship taskRel "
            + "INNER JOIN entity_relationship ownerRel ON ownerRel.toId = taskRel.fromId "
            + "WHERE taskRel.toEntity = 'task' "
            + "AND taskRel.relation = %d "
            + "AND ownerRel.fromEntity IN ('user','team') "
            + "AND ownerRel.relation = %d "
            + "AND ownerRel.fromId IN (%s)))",
        taskIdOperand("taskRel.toId"),
        Relationship.MENTIONED_IN.ordinal(),
        Relationship.OWNS.ordinal(),
        ownedByIds);
  }

  /**
   * Filter tasks visible to the current user.
   *
   * <p>This is a union of:
   * - tasks directly assigned to the user or their teams
   * - tasks whose target entity is owned by the user or their teams
   */
  private String getVisibleToCondition() {
    String visibleAssigneeIds = getQueryParam("visibleAssigneeIds");
    String visibleOwnedByIds = getQueryParam("visibleOwnedByIds");
    if (visibleAssigneeIds == null && visibleOwnedByIds == null) {
      return "";
    }

    List<String> conditions = new ArrayList<>();

    if (visibleAssigneeIds != null) {
      conditions.add(
          String.format(
              "id IN (SELECT %s FROM entity_relationship "
                  + "WHERE entity_relationship.fromEntity IN ('user', 'team') "
                  + "AND entity_relationship.fromId IN (%s) "
                  + "AND entity_relationship.relation = %d)",
              taskIdOperand("entity_relationship.toId"),
              visibleAssigneeIds,
              Relationship.ASSIGNED_TO.ordinal()));
    }

    if (visibleOwnedByIds != null) {
      conditions.add(
          String.format(
              "id IN (SELECT %s FROM entity_relationship taskRel "
                  + "INNER JOIN entity_relationship ownerRel ON ownerRel.toId = taskRel.fromId "
                  + "WHERE taskRel.toEntity = 'task' "
                  + "AND taskRel.relation = %d "
                  + "AND ownerRel.fromEntity IN ('user','team') "
                  + "AND ownerRel.relation = %d "
                  + "AND ownerRel.fromId IN (%s))",
              taskIdOperand("taskRel.toId"),
              Relationship.MENTIONED_IN.ordinal(),
              Relationship.OWNS.ordinal(),
              visibleOwnedByIds));
    }

    return "(" + String.join(" OR ", conditions) + ")";
  }

  private String getTierCondition(String tableName) {
    String tier = getQueryParam("tier");
    if (tier == null || tier.isEmpty()) {
      return "";
    }
    queryParams.put("tierParam", tier);
    String fqnHashColumn = nullOrEmpty(tableName) ? "fqnHash" : (tableName + ".fqnHash");
    return String.format(
        "(EXISTS (SELECT 1 FROM tag_usage tu WHERE tu.targetFQNHash = %s AND tu.tagFQN = :tierParam))",
        fqnHashColumn);
  }

  private String getDomainTypeCondition(String tableName) {
    String domainType = getQueryParam("domainType");
    if (nullOrEmpty(domainType)) {
      return "";
    }
    String inCondition = buildIndexedBindParams("domainType", domainType);
    String jsonColumn = nullOrEmpty(tableName) ? "json" : (tableName + ".json");
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return String.format(
          "JSON_UNQUOTE(JSON_EXTRACT(%s, '$.domainType')) IN (%s)", jsonColumn, inCondition);
    }
    return String.format("%s->>'domainType' IN (%s)", jsonColumn, inCondition);
  }

  private String getClassificationTagsCondition(String tableName) {
    return getTagUsageCondition(
        tableName, "tags", TagLabel.TagSource.CLASSIFICATION, "classificationTag");
  }

  private String getGlossaryTermsCondition(String tableName) {
    return getTagUsageCondition(
        tableName, "glossaryTerms", TagLabel.TagSource.GLOSSARY, "glossaryTerm");
  }

  private String getTagUsageCondition(
      String tableName, String param, TagLabel.TagSource source, String bindPrefix) {
    String value = getQueryParam(param);
    if (nullOrEmpty(value)) {
      return "";
    }
    // Match on the ascii_bin tagFQNHash column (hashing inputs the same way tag_usage is written)
    // so the comparison is exact and identical on MySQL and Postgres, not collation-dependent.
    String hashCsv =
        Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(fqn -> !fqn.isEmpty())
            .map(FullyQualifiedName::buildHash)
            .collect(Collectors.joining(","));
    if (hashCsv.isEmpty()) {
      return "";
    }
    String inCondition = buildIndexedBindParams(bindPrefix, hashCsv);
    String fqnHashColumn = nullOrEmpty(tableName) ? "fqnHash" : (tableName + ".fqnHash");
    return String.format(
        "(EXISTS (SELECT 1 FROM tag_usage tu WHERE tu.targetFQNHash = %s AND tu.source = %d AND tu.tagFQNHash IN (%s) AND tu.%s))",
        fqnHashColumn, source.ordinal(), inCondition, CollectionDAO.TagUsageDAO.NOT_PENDING);
  }

  public String getApiCollectionCondition(String apiEndpoint) {
    String apiCollection = queryParams.get("apiCollection");
    return apiCollection == null
        ? ""
        : getFqnPrefixCondition(apiEndpoint, apiCollection, "apiCollection");
  }

  private String getServerIdCondition() {
    String serverId = queryParams.get("serverId");
    return serverId == null ? "" : "serverId = :serverId";
  }

  private String getAgentIdCondition() {
    String agentId = queryParams.get("agentId");
    return agentId == null ? "" : "agentId = :agentId";
  }

  private String getEntityFQNHashCondition() {
    String entityFQN = getQueryParam("entityFQNHash");
    return entityFQN == null ? "" : "entityFQNHash = :entityFQNHash";
  }

  private String getWorkflowInstanceIdCondition() {
    String workflowInstanceId = queryParams.get("workflowInstanceId");
    return workflowInstanceId == null ? "" : "workflowInstanceId = :workflowInstanceId";
  }

  public String getParentCondition(String tableName) {
    String parentFqn = queryParams.get("parent");
    return parentFqn == null ? "" : getFqnPrefixCondition(tableName, parentFqn, "parent");
  }

  public String getDirectoryCondition(String tableName) {
    String directoryFqn = queryParams.get("directory");
    if (directoryFqn == null) {
      return "";
    }
    queryParams.put("directoryFqnParam", directoryFqn);
    return "directoryFqn = :directoryFqnParam";
  }

  public String getSpreadsheetCondition(String tableName) {
    String spreadsheetFqn = queryParams.get("spreadsheet");
    return spreadsheetFqn == null
        ? ""
        : getFqnPrefixCondition(tableName, spreadsheetFqn, "spreadsheet");
  }

  public String getFileTypeCondition(String tableName) {
    String fileType = queryParams.get("fileType");
    if (fileType == null) {
      return "";
    }
    queryParams.put("fileTypeParam", fileType);
    return "fileType = :fileTypeParam";
  }

  public String getDisabledCondition() {
    String disabledStr = queryParams.get("disabled");
    if (disabledStr == null) {
      return "";
    }
    boolean disabled = Boolean.parseBoolean(disabledStr);
    String disabledCondition;
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      if (disabled) {
        disabledCondition = "JSON_EXTRACT(json, '$.disabled') = TRUE";
      } else {
        disabledCondition =
            "(JSON_EXTRACT(json, '$.disabled') IS NULL OR JSON_EXTRACT(json, '$.disabled') = FALSE)";
      }
    } else {
      if (disabled) {
        disabledCondition = "(json->>'disabled')::boolean = TRUE";
      } else {
        disabledCondition = "(json->>'disabled' IS NULL OR (json->>'disabled')::boolean = FALSE)";
      }
    }
    return disabledCondition;
  }

  public String getCategoryCondition(String tableName) {
    String category = queryParams.get("category");
    return category == null ? "" : getCategoryPrefixCondition(tableName, category);
  }

  public String getWebhookCondition(String tableName) {
    String webhookStatus = queryParams.get("status");
    return webhookStatus == null ? "" : getStatusPrefixCondition(tableName, webhookStatus);
  }

  public String getWebhookTypeCondition(String tableName) {
    String webhookType = queryParams.get("webhookType");
    return webhookType == null ? "" : getWebhookTypePrefixCondition(tableName, webhookType);
  }

  public String getPipelineTypeCondition(String tableName) {
    String pipelineType = queryParams.get("pipelineType");
    return pipelineType == null ? "" : getPipelineTypePrefixCondition(tableName, pipelineType);
  }

  public String getApplicationTypeCondition() {
    String applicationType = queryParams.get("applicationType");
    if (applicationType == null) {
      return "";
    }
    return "(appType = :applicationType)";
  }

  private String getEntityProfileCondition() {
    ArrayList<String> conditions = new ArrayList<>();

    String profileType = getQueryParam("entityProfileType");
    String columnName = getQueryParam("entityProfileColumnName");
    String fqn = getQueryParam("entityProfileFQN");
    String entityType = getQueryParam("entityProfileEntityType");

    if (columnName != null && !columnName.isEmpty()) {
      Table table = Entity.getEntityByName(Entity.TABLE, fqn, "columns", Include.ALL);
      Column column = EntityUtil.getColumn(table, columnName);
      fqn = column.getFullyQualifiedName();
      queryParams.put("entityProfileFQNHash", FullyQualifiedName.buildHash(fqn, Entity.SEPARATOR));
      conditions.add("entityFQNHash = :entityProfileFQNHash");
    }

    if (fqn != null && !fqn.isEmpty() && (columnName == null || columnName.isEmpty())) {
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        conditions.add("json -> '$.entityReference.fullyQualifiedName' = :entityProfileFQN");
      } else {
        conditions.add("json -> 'entityReference' ->> 'fullyQualifiedName' = :entityProfileFQN");
      }
      queryParams.put("entityProfileFQN", fqn);
    }

    if (profileType != null) {
      String extension =
          EntityProfileRepository.getExtension(
              CreateEntityProfile.ProfileTypeEnum.fromValue(profileType));
      conditions.add("extension = :entityProfileExtension");
      queryParams.put("entityProfileExtension", extension);
    }

    if (entityType != null) {
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        conditions.add("json -> '$.entityReference.type' = :entityProfileType");
      } else {
        conditions.add("json -> 'entityReference' ->> 'type' = :entityProfileType");
      }
      queryParams.put("entityProfileType", entityType);
    }

    return addCondition(conditions);
  }

  private String getTestCaseCondition() {
    ArrayList<String> conditions = new ArrayList<>();

    String entityFQN = getQueryParam("entityFQN");
    boolean includeAllTests = Boolean.parseBoolean(getQueryParam("includeAllTests"));
    String status = getQueryParam("testCaseStatus");
    String testSuiteId = getQueryParam("testSuiteId");
    String type = getQueryParam("testCaseType");
    String columnName = getQueryParam("columnName");

    if (entityFQN != null) {
      if (includeAllTests) {
        queryParams.put("entityFQNLikePrefix", entityFQN + Entity.SEPARATOR + "%");
        queryParams.put("entityFQNExact", entityFQN);
        conditions.add("(entityFQN LIKE :entityFQNLikePrefix OR entityFQN = :entityFQNExact)");
      } else {
        queryParams.put("entityFQNExact", entityFQN);
        conditions.add("entityFQN = :entityFQNExact");
      }
    }

    if (testSuiteId != null) {
      queryParams.put("testSuiteId", testSuiteId);
      conditions.add(
          String.format(
              "id IN (SELECT toId FROM entity_relationship WHERE fromId=:testSuiteId AND toEntity='%s' AND relation=%d AND fromEntity='%s')",
              Entity.TEST_CASE, Relationship.CONTAINS.ordinal(), Entity.TEST_SUITE));
    }

    if (status != null) {
      conditions.add("status = :testCaseStatus");
    }

    if (type != null) {
      conditions.add(
          switch (type) {
            case "table" -> "entityLink NOT LIKE '%::columns::%'";
            case "column" -> "entityLink LIKE '%::columns::%'";
            default -> "";
          });
    }

    if (columnName != null) {
      queryParams.put("columnName", columnName);
      String columnNameQuery = null;
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        columnNameQuery = "entityLink LIKE CONCAT('%::columns::', :columnName, '>')";
      } else {
        columnNameQuery = "entityLink LIKE '%::columns::' || :columnName || '>'";
      }
      conditions.add(columnNameQuery);
    }

    return addCondition(conditions);
  }

  private String getTestCaseIncidentCondition() {
    String originEntityFQN = getQueryParam("originEntityFQN");
    if (originEntityFQN != null) {
      queryParams.put(
          "originEntityFQNLike",
          originEntityFQN + ".%"); // Add wildcard to get all column test cases under the entity
      return "(testCaseEntityFQN = :originEntityFQN\n"
          + " OR testCaseEntityFQN LIKE :originEntityFQNLike)";
    }
    return "";
  }

  private String getTestSuiteTypeCondition(String tableName) {
    String testSuiteType = getQueryParam("testSuiteType");

    if (testSuiteType == null) {
      return "";
    }

    return switch (testSuiteType) {
        // We'll clean up the executable when we deprecate the /executable endpoints
      case "basic", "executable" -> {
        if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
          yield String.format(
              "(JSON_UNQUOTE(JSON_EXTRACT(%s.json, '$.basic')) = 'true')", tableName);
        }
        yield String.format("(%s.json->>'basic' = 'true')", tableName);
      }
      case "logical" -> {
        if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
          yield String.format(
              "(JSON_UNQUOTE(JSON_EXTRACT(%s.json, '$.basic')) = 'false' OR JSON_UNQUOTE(JSON_EXTRACT(%s.json, '$.basic')) IS NULL)",
              tableName, tableName);
        }
        yield String.format(
            "(%s.json->>'basic' = 'false' or %s.json -> 'basic' is null)", tableName, tableName);
      }
      default -> "";
    };
  }

  private String getFqnPrefixCondition(String tableName, String fqnPrefix, String paramName) {
    String hash = FullyQualifiedName.buildHash(fqnPrefix);
    String prefix = hash + Entity.SEPARATOR;
    queryParams.put(paramName + "Hash", prefix + "%");
    // Companion bind for "direct children of this prefix only" — used by listings that need
    // the immediate level (e.g. ContainerDAO root listings). Matched against the generated
    // `parentFqnHash` column, so the depth test is an indexed equality rather than a
    // negated LIKE the planner can't use. Always bound — most queries don't reference it;
    // the cost is one map entry. Avoids threading an extra param through every listing site.
    queryParams.put(paramName + "HashExact", hash);
    return tableName == null
        ? String.format("fqnHash LIKE :%s", paramName + "Hash")
        : String.format("%s.fqnHash LIKE :%s", tableName, paramName + "Hash");
  }

  private String getFqnRegexCondition(String tableName, String regex, String paramName) {
    String fieldPath = queryParams.get(paramName + "RegexField");
    if (nullOrEmpty(fieldPath)) {
      fieldPath = "name";
    }
    if (Boolean.parseBoolean(queryParams.get("regexFilterByFqn"))) {
      int lastDot = fieldPath.lastIndexOf(".name");
      if (lastDot == -1) {
        fieldPath = "fullyQualifiedName";
      } else {
        fieldPath = fieldPath.substring(0, lastDot) + ".fullyQualifiedName";
      }
    }
    boolean exclude = RegexMode.EXCLUDE.value().equalsIgnoreCase(queryParams.get("regexMode"));
    queryParams.put(paramName + "Regex", regex);
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      String expr =
          tableName == null
              ? String.format("JSON_UNQUOTE(JSON_EXTRACT(json, '$.%s'))", fieldPath)
              : String.format("JSON_UNQUOTE(JSON_EXTRACT(%s.json, '$.%s'))", tableName, fieldPath);
      // Explicit flags keep filtering independent of the database's default collation.
      return String.format(
          "%sREGEXP_LIKE(%s, :%s, 'i')", exclude ? "NOT " : "", expr, paramName + "Regex");
    } else {
      String pgPath = "{" + fieldPath.replace(".", ",") + "}";
      String expr =
          tableName == null
              ? String.format("json #>> '%s'", pgPath)
              : String.format("%s.json #>> '%s'", tableName, pgPath);
      String operator = exclude ? "!~*" : "~*";
      return String.format("%s %s :%s", expr, operator, paramName + "Regex");
    }
  }

  private String getWebhookTypePrefixCondition(String tableName, String typePrefix) {
    typePrefix = String.format("%s%%", escape(typePrefix));
    queryParams.put("typePrefix", typePrefix);
    return tableName == null
        ? "webhookType LIKE :typePrefix"
        : tableName + ".webhookType LIKE :typePrefix";
  }

  private String getPipelineTypePrefixCondition(String tableName, String pipelineType) {
    String inCondition = buildIndexedBindParams("pipelineType", pipelineType);
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return tableName == null
          ? String.format("pipelineType IN (%s)", inCondition)
          : String.format(
              "%s.JSON_UNQUOTE(JSON_EXTRACT(ingestion_pipeline_entity.json, '$.pipelineType')) IN (%s)",
              tableName, inCondition);
    }
    return tableName == null
        ? String.format("pipelineType IN (%s)", inCondition)
        : String.format("%s.json->>'pipelineType' IN (%s)", tableName, inCondition);
  }

  protected String buildIndexedBindParams(String prefix, String commaSeparatedValues) {
    List<String> values =
        Arrays.stream(commaSeparatedValues.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .toList();
    if (values.isEmpty()) {
      return "''";
    }
    List<String> placeholders = new ArrayList<>();
    for (int i = 0; i < values.size(); i++) {
      String key = prefix + "_" + i;
      queryParams.put(key, values.get(i));
      placeholders.add(":" + key);
    }
    return String.join(",", placeholders);
  }

  private String getCategoryPrefixCondition(String tableName, String category) {
    category = String.format("%s%%", escape(category));
    queryParams.put("escapedCategory", category);
    return tableName == null
        ? "category LIKE :escapedCategory"
        : tableName + ".category LIKE :escapedCategory";
  }

  private String getStatusPrefixCondition(String tableName, String statusPrefix) {
    if (!statusPrefix.isEmpty()) {
      String inCondition = buildIndexedBindParams("status", statusPrefix);
      return tableName == null
          ? String.format("status IN (%s)", inCondition)
          : String.format("%s.status IN (%s)", tableName, inCondition);
    }
    queryParams.put("statusPrefix", String.format("%s%%", statusPrefix));
    return tableName == null
        ? "status LIKE :statusPrefix"
        : tableName + ".status LIKE :statusPrefix";
  }

  protected String addCondition(List<String> conditions) {
    StringBuilder condition = new StringBuilder();

    for (String c : conditions) {
      if (!c.isEmpty()) {
        if (!condition.isEmpty()) {
          // Add `AND` between conditions
          condition.append(" AND ");
        }
        condition.append(c);
      }
    }
    return condition.toString();
  }

  private String getNameFilterCondition() {
    String nameFilter = queryParams.get("nameFilter");
    if (nullOrEmpty(nameFilter)) {
      return "";
    }
    String escaped = "%" + escape(nameFilter.trim()) + "%";
    queryParams.put("nameFilterParam", escaped);
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return "(LOWER(name) LIKE LOWER(:nameFilterParam) "
          + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')), '')) LIKE LOWER(:nameFilterParam))";
    } else {
      return "(LOWER(name) LIKE LOWER(:nameFilterParam) "
          + "OR LOWER(COALESCE(json->>'displayName', '')) LIKE LOWER(:nameFilterParam))";
    }
  }

  public static String escapeApostrophe(String name) {
    // Escape string to be using in LIKE clause
    // "'" is used for indicated start and end of the string. Use "''" to escape it.
    // "_" is a wildcard and looks for any single character. Add "\\" in front of it to escape it
    return name.replace("'", "''");
  }

  /**
   * Defence-in-depth: when a value is embedded inside a single-quoted SQL string literal,
   * escape backslashes before apostrophes (MySQL treats {@code \} as a string-literal escape
   * by default, and Postgres does too when {@code standard_conforming_strings = off}). Run
   * this BEFORE {@link #escapeApostrophe} so the {@code \\} we just inserted isn't itself
   * re-doubled.
   */
  public static String escapeBackslashAndApostrophe(String name) {
    return escapeApostrophe(name.replace("\\", "\\\\"));
  }

  /**
   * Escapes a name for the replacement argument of a {@code REGEXP_REPLACE} rendered into MySQL
   * statement text: backslashes double for the regex layer, then backslashes and apostrophes
   * double again for the string literal.
   *
   * @deprecated the server's own statements bind these values
   *     (ADR:2026-11-03-dao-statements-bind-every-value); kept for extensions that still render
   *     them, until they move to bound parameters.
   */
  @Deprecated(forRemoval = true)
  public static String escapeForMySqlRegexReplacement(String name) {
    return escapeBackslashAndApostrophe(name.replace("\\", "\\\\"));
  }

  /**
   * Escape a value that travels as a LIKE <em>bind</em> parameter: only the LIKE metacharacters
   * and the escape character itself need escaping. Apostrophes stay as typed — {@link #escape}
   * doubles them for literal interpolation, which would make a bound search for "it's" match
   * nothing.
   */
  public static String escapeLikeBindValue(String value) {
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  public static String escape(String name) {
    // Escape string to be using in LIKE clause
    // "'" is used for indicated start and end of the string. Use "''" to escape it.
    name = escapeBackslashAndApostrophe(name);
    // "_" is a wildcard and looks for any single character. Add "\\" in front of it to escape it
    return name.replaceAll("_", "\\\\_");
  }

  private String getTaskStatusCondition(String tableName) {
    String statusGroup = queryParams.get("taskStatusGroup");
    String column = tableName == null ? "status" : tableName + ".status";
    String typeCol = tableName == null ? "type" : tableName + ".type";
    String condition = null;
    if (statusGroup != null) {
      condition = buildTaskStatusGroupCondition(statusGroup, column, typeCol);
    }
    if (condition == null) {
      condition = buildExplicitTaskStatusCondition(column);
    }
    return condition;
  }

  /**
   * Row-aware bucket predicates driven by {@link TaskBucketSql}. See that class for the bucket
   * definitions and drift-guard test. Every {@code (type, status)} combination lands in exactly
   * one of {@code open}/{@code closed} so {@code All = Open + Closed} reconciles for the mixed
   * inbox. Keep in sync with {@link CollectionDAO.TaskDAO#getTaskCountSummary}.
   */
  private String buildTaskStatusGroupCondition(String statusGroup, String column, String typeCol) {
    return switch (statusGroup.toLowerCase(Locale.ROOT)) {
      case TASK_STATUS_GROUP_OPEN -> String.format(
          "(%1$s IN (%2$s) OR (%3$s = '%4$s' AND %1$s = '%5$s'))",
          column,
          TaskBucketSql.SHARED_OPEN_STATUSES,
          typeCol,
          TaskBucketSql.TASK_TYPE_DAR,
          TaskBucketSql.STATUS_APPROVED);
      case TASK_STATUS_GROUP_ACTIVE -> String.format(
          "%s IN (%s)", column, TaskBucketSql.ACTIVE_STATUSES);
      case TASK_STATUS_GROUP_CLOSED -> String.format(
          "(%1$s IN (%2$s) OR (%3$s <> '%4$s' AND %1$s = '%5$s'))",
          column,
          TaskBucketSql.SHARED_TERMINAL_STATUSES,
          typeCol,
          TaskBucketSql.TASK_TYPE_DAR,
          TaskBucketSql.STATUS_APPROVED);
      default -> null;
    };
  }

  private String buildExplicitTaskStatusCondition(String column) {
    String taskStatus = queryParams.get("taskStatus");
    String result = "";
    if (!nullOrEmpty(taskStatus)) {
      String inCondition = buildIndexedBindParams("taskStatus", taskStatus);
      result = String.format("%s IN (%s)", column, inCondition);
    }
    return result;
  }

  // Restricts tasks to a [startTs, endTs] window on createdAt. Inlines the
  // validated Long values so the bigint comparison works on MySQL and PostgreSQL.
  private String getTaskCreatedAtRangeCondition(String tableName) {
    String column = tableName == null ? "createdAt" : tableName + ".createdAt";
    String start = queryParams.get("taskStartTs");
    String end = queryParams.get("taskEndTs");
    List<String> clauses = new ArrayList<>();
    if (!nullOrEmpty(start)) {
      clauses.add(String.format("%s >= %s", column, Long.parseLong(start)));
    }
    if (!nullOrEmpty(end)) {
      clauses.add(String.format("%s <= %s", column, Long.parseLong(end)));
    }
    return String.join(" AND ", clauses);
  }

  private String getTaskUpdatedSinceCondition(String tableName) {
    String since = queryParams.get("taskUpdatedSince");
    if (nullOrEmpty(since)) {
      return "";
    }
    String column = tableName == null ? "updatedAt" : tableName + ".updatedAt";
    return "%s >= %d".formatted(column, Long.parseLong(since));
  }

  private String getTaskApproverCondition() {
    String approvedById = queryParams.get("approverId");
    if (!nullOrEmpty(approvedById)) {
      String inCondition = buildIndexedBindParams("approverId", approvedById);
      return String.format("approvedById IN (%s)", inCondition);
    }

    String approverFqn = queryParams.get("approver");
    if (nullOrEmpty(approverFqn)) {
      return "";
    }
    String hashCsv =
        Arrays.stream(approverFqn.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .map(ListFilter::hashUserName)
            .collect(Collectors.joining(","));
    String inCondition = buildIndexedBindParams("approverFqnHash", hashCsv);
    return String.format(
        "(approvedById IN (SELECT u.id FROM user_entity u WHERE u.nameHash IN (%s)))", inCondition);
  }

  private String getTaskAboutServiceCondition() {
    String serviceFqn = queryParams.get("aboutService");
    if (nullOrEmpty(serviceFqn)) {
      return "";
    }
    return buildFqnPrefixOrCondition("aboutService", serviceFqn);
  }

  private String getTaskAccessTypeCondition() {
    String accessType = queryParams.get("accessType");
    if (nullOrEmpty(accessType)) {
      return "";
    }
    String inCondition = buildIndexedBindParams("accessType", accessType);
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return String.format(
          "JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.accessType')) IN (%s)", inCondition);
    }
    return String.format("json->'payload'->>'accessType' IN (%s)", inCondition);
  }

  /**
   * Free-text search across task fields. Used by the {@code q} query param on the task list
   * endpoints ({@code /v1/tasks}, {@code /v1/tasks/dataAccessRequests} and the user-scoped
   * {@code /assigned}, {@code /visible}, {@code /owned}, {@code /created} lists). Database-only — tasks are not
   * indexed into Elasticsearch. Matches against task name, displayName, the request reason in the
   * payload, and the about-entity FQN / displayName.
   */
  private String getTaskSearchCondition() {
    String search = queryParams.get("taskSearch");
    if (nullOrEmpty(search)) {
      return "";
    }
    // The anchor wildcards added here are the only ones allowed: `%` and `_` in the input are
    // escaped so callers can't probe rows via `q=%` or smuggle wildcards into the middle.
    String escaped = "%" + escapeLikeBindValue(search.trim()) + "%";
    queryParams.put("taskSearchParam", escaped);
    if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
      return "(LOWER(name) LIKE LOWER(:taskSearchParam) "
          + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.displayName')), '')) LIKE LOWER(:taskSearchParam) "
          + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.payload.reason')), '')) LIKE LOWER(:taskSearchParam) "
          + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.about.displayName')), '')) LIKE LOWER(:taskSearchParam) "
          + "OR LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.about.fullyQualifiedName')), '')) LIKE LOWER(:taskSearchParam))";
    }
    return "(LOWER(name) LIKE LOWER(:taskSearchParam) "
        + "OR LOWER(COALESCE(json->>'displayName', '')) LIKE LOWER(:taskSearchParam) "
        + "OR LOWER(COALESCE(json->'payload'->>'reason', '')) LIKE LOWER(:taskSearchParam) "
        + "OR LOWER(COALESCE(json->'about'->>'displayName', '')) LIKE LOWER(:taskSearchParam) "
        + "OR LOWER(COALESCE(json->'about'->>'fullyQualifiedName', '')) LIKE LOWER(:taskSearchParam))";
  }

  /**
   * Shared helper for the task_entity multi-value FQN filters (aboutEntity, aboutService).
   * Both filters target the same generated column, {@code task_entity.aboutFqnHash}: an
   * "aboutEntity" filter matches the dataset's FQN-hash exactly or as a prefix, and an
   * "aboutService" filter matches the parent service's FQN-hash as a prefix of any
   * dataset's FQN-hash beneath it. Splits the comma-separated input, hashes each FQN, and
   * produces an OR-joined fragment of {@code (aboutFqnHash = :hash OR aboutFqnHash LIKE
   * :hash_prefix)} groups.
   *
   * <p>This helper deliberately hard-codes {@code aboutFqnHash}; the {@code prefix} arg
   * only namespaces the bound parameter keys. Don't reuse it for other columns — copy and
   * adjust instead so the column choice stays explicit at the callsite.
   */
  private String buildFqnPrefixOrCondition(String prefix, String commaSeparatedFqns) {
    List<String> tokens =
        Arrays.stream(commaSeparatedFqns.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .toList();
    if (tokens.isEmpty()) {
      return "";
    }
    List<String> clauses = new ArrayList<>();
    for (int i = 0; i < tokens.size(); i++) {
      String hash = FullyQualifiedName.buildHash(tokens.get(i));
      String hashKey = prefix + "FqnHash_" + i;
      String prefixKey = prefix + "FqnHashPrefix_" + i;
      queryParams.put(hashKey, hash);
      queryParams.put(prefixKey, hash + ".%");
      clauses.add(
          String.format("(aboutFqnHash = :%s OR aboutFqnHash LIKE :%s)", hashKey, prefixKey));
    }
    return clauses.size() == 1 ? clauses.get(0) : "(" + String.join(" OR ", clauses) + ")";
  }

  // task_entity.id uses the MySQL 8 collation, while relationship IDs can inherit
  // the database default from an earlier release. Keep the indexed task ID bare.
  private static String taskIdOperand(String expression) {
    return Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
        ? "CONVERT(" + expression + " USING utf8mb4) COLLATE utf8mb4_0900_ai_ci"
        : expression;
  }

  private String getTaskWorkflowDefinitionCondition(String tableName) {
    final String fqn = queryParams.get("taskWorkflowDefinitionName");
    String condition = "";
    if (fqn != null) {
      queryParams.put("taskWorkflowDefinitionHash", FullyQualifiedName.buildHash(fqn));
      final String json = qualifyColumn(tableName, "json");
      final String workflowId =
          Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())
              ? "JSON_UNQUOTE(JSON_EXTRACT(%s, '$.workflowDefinitionId')) COLLATE utf8mb4_bin"
                  .formatted(json)
              : json + "->>'workflowDefinitionId'";
      condition =
          workflowId
              + " = (SELECT id FROM workflow_definition_entity WHERE fqnHash = :taskWorkflowDefinitionHash)";
    }
    return condition;
  }

  private String getTaskTypeCondition(String tableName) {
    String taskType = queryParams.get("taskType");
    if (taskType == null) {
      return "";
    }
    return tableName == null ? "type = :taskType" : String.format("%s.type = :taskType", tableName);
  }

  private String getTaskFormTypeCondition(String tableName) {
    String taskFormType = queryParams.get("taskFormType");
    if (taskFormType == null) {
      return "";
    }
    return tableName == null
        ? "taskType = :taskFormType"
        : String.format("%s.taskType = :taskFormType", tableName);
  }

  private String getTaskFormCategoryCondition(String tableName) {
    String taskFormCategory = queryParams.get("taskFormCategory");
    if (taskFormCategory == null) {
      return "";
    }
    return tableName == null
        ? "taskCategory = :taskFormCategory"
        : String.format("%s.taskCategory = :taskFormCategory", tableName);
  }

  private String getTaskPriorityCondition(String tableName) {
    String taskPriority = queryParams.get("taskPriority");
    if (taskPriority == null) {
      return "";
    }
    return tableName == null
        ? "priority = :taskPriority"
        : String.format("%s.priority = :taskPriority", tableName);
  }
}

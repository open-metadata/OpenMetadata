package org.openmetadata.service;

import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ResourceDescriptor;
import org.openmetadata.service.exception.CatalogExceptionMessage;

public class ResourceRegistry {
  private static final String OTHER = "Other";
  private static final List<ResourceDescriptor> RESOURCE_DESCRIPTORS = new ArrayList<>();
  protected static final Map<String, MetadataOperation> FIELD_TO_EDIT_OPERATION_MAP =
      new HashMap<>();
  protected static final Map<MetadataOperation, String> EDIT_OPERATION_TO_OPERATION_MAP =
      new EnumMap<>(MetadataOperation.class);
  protected static final Map<String, Map<String, MetadataOperation>>
      ENTITY_FIELD_TO_VIEW_OPERATION_MAP = new ConcurrentHashMap<>();
  protected static final Map<String, Map<String, MetadataOperation>>
      ENTITY_FIELD_TO_EDIT_OPERATION_MAP = new ConcurrentHashMap<>();
  private static final Map<String, Set<String>> ENTITY_FIELDS_AUTHORIZED_BY_CHANGE =
      new ConcurrentHashMap<>();

  // Operations common to all the entities
  protected static final List<MetadataOperation> COMMON_OPERATIONS =
      new ArrayList<>(
          listOf(
              MetadataOperation.CREATE,
              MetadataOperation.DELETE,
              MetadataOperation.VIEW_ALL,
              MetadataOperation.VIEW_BASIC,
              MetadataOperation.EDIT_ALL,
              MetadataOperation.EDIT_DESCRIPTION,
              MetadataOperation.EDIT_DISPLAY_NAME,
              MetadataOperation.EDIT_GLOSSARY_TERMS,
              MetadataOperation.EDIT_TIER,
              MetadataOperation.CREATE_TASK,
              MetadataOperation.EDIT_TASK));

  static {
    mapFieldOperation(MetadataOperation.EDIT_TAGS, Entity.FIELD_TAGS);
    mapFieldOperation(MetadataOperation.EDIT_OWNERS, Entity.FIELD_OWNERS);
    mapFieldOperation(MetadataOperation.EDIT_REVIEWERS, Entity.FIELD_REVIEWERS);
    mapFieldOperation(MetadataOperation.VIEW_CUSTOM_FIELDS, "extension");
    mapFieldOperation(MetadataOperation.EDIT_CUSTOM_FIELDS, "extension");
    mapFieldOperation(MetadataOperation.EDIT_USERS, "users");
    mapFieldOperation(MetadataOperation.EDIT_ROLE, "defaultRoles");
    mapFieldOperation(MetadataOperation.EDIT_ROLE, "roles");
    mapFieldOperation(MetadataOperation.EDIT_POLICY, "policies");
    mapFieldOperation(MetadataOperation.EDIT_TEAMS, "teams");
    mapFieldOperation(MetadataOperation.EDIT_DESCRIPTION, Entity.FIELD_DESCRIPTION);
    mapFieldOperation(MetadataOperation.EDIT_DISPLAY_NAME, Entity.FIELD_DISPLAY_NAME);
    mapFieldOperation(MetadataOperation.EDIT_CERTIFICATION, Entity.FIELD_CERTIFICATION);
    mapFieldOperation(MetadataOperation.EDIT_DOMAINS, Entity.FIELD_DOMAINS);

    // Set up "all" resource descriptor that includes operations for all entities
    List<MetadataOperation> allOperations = Arrays.asList(MetadataOperation.values());
    Collections.sort(allOperations);
    RESOURCE_DESCRIPTORS.add(
        new ResourceDescriptor().withName("all").withOperations(allOperations));
  }

  private ResourceRegistry() {}

  public static void addResource(
      String resourceName,
      List<MetadataOperation> entitySpecificOperations,
      Set<String> entityFields) {
    register(resourceName, getOperations(entitySpecificOperations, new ArrayList<>(entityFields)));
  }

  /**
   * Registers a resource that is not an entity, such as the audit log. It supports exactly the given
   * operations, without the {@link #COMMON_OPERATIONS} that only make sense for stored entities.
   */
  public static void addNonEntityResource(String resourceName, List<MetadataOperation> operations) {
    register(resourceName, new ArrayList<>(new TreeSet<>(operations)));
  }

  /**
   * Marks a registered resource as internal, so the policy editor does not offer it for new rules.
   * Policies that name it are still accepted and enforced.
   */
  public static void markInternal(String resourceName) {
    getResourceDescriptor(resourceName).setInternal(true);
  }

  /** Extensions may assign a display group after registering their resource. */
  public static void registerResourceGroup(String resourceName, String group) {
    getResourceDescriptor(resourceName).setGroup(group == null || group.isBlank() ? OTHER : group);
  }

  static String resourceGroup(String resource) {
    return switch (resource) {
      case Entity.API_COLLECTION,
          Entity.API_ENDPOINT,
          Entity.CHART,
          Entity.CONTAINER,
          Entity.DASHBOARD,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.DIRECTORY,
          Entity.FILE,
          Entity.MLMODEL,
          Entity.PIPELINE,
          Entity.QUERY,
          Entity.REPORT,
          Entity.SEARCH_INDEX,
          Entity.SPREADSHEET,
          Entity.STORED_PROCEDURE,
          Entity.TABLE,
          Entity.TOPIC,
          Entity.WORKSHEET -> "Data assets";
      case Entity.DATABASE_SERVICE,
          Entity.MESSAGING_SERVICE,
          Entity.DASHBOARD_SERVICE,
          Entity.PIPELINE_SERVICE,
          Entity.STORAGE_SERVICE,
          Entity.MLMODEL_SERVICE,
          Entity.METADATA_SERVICE,
          Entity.SEARCH_SERVICE,
          Entity.SECURITY_SERVICE,
          Entity.API_SERVICE,
          Entity.DRIVE_SERVICE,
          Entity.LLM_SERVICE,
          Entity.MCP_SERVICE -> "Services";
      case Entity.AGENT_EXECUTION,
          Entity.AI_APPLICATION,
          Entity.AI_FRAMEWORK_CONTROL,
          Entity.AI_GOVERNANCE_FRAMEWORK,
          Entity.AI_GOVERNANCE_POLICY,
          Entity.AI_SKILL,
          Entity.AUDIT_REPORT,
          Entity.LLM_MODEL,
          Entity.MCP_EXECUTION,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE -> "AI assets";
      case Entity.CLASSIFICATION,
          Entity.DATA_CONTRACT,
          Entity.DATA_PRODUCT,
          Entity.DOMAIN,
          Entity.GLOSSARY,
          Entity.GLOSSARY_TERM,
          Entity.METRIC,
          Entity.METRIC_GROUP,
          Entity.ONTOLOGY,
          Entity.ONTOLOGY_AXIOM,
          Entity.ONTOLOGY_CHANGE_SET,
          Entity.ONTOLOGY_CONCEPT,
          Entity.ONTOLOGY_PROPERTY,
          Entity.ONTOLOGY_RELEASE,
          Entity.ONTOLOGY_SHAPE,
          Entity.RELATIONSHIP_TYPE,
          Entity.TAG -> "Governance";
      case Entity.DATA_QUALITY_DIMENSION,
          Entity.TEST_CASE,
          Entity.TEST_CASE_DIMENSION_RESULT,
          Entity.TEST_CASE_RESOLUTION_STATUS,
          Entity.TEST_CASE_RESULT,
          Entity.TEST_DEFINITION,
          Entity.TEST_SUITE -> "Data quality";
      case Entity.CONTEXT_FILE,
          Entity.CONTEXT_MEMORY,
          Entity.DOCUMENT,
          Entity.FOLDER,
          Entity.LEARNING_RESOURCE -> "Knowledge";
      case Entity.DATA_INSIGHT_CHART,
          Entity.DATA_INSIGHT_CUSTOM_CHART,
          Entity.ENTITY_PROFILE,
          Entity.ENTITY_REPORT_DATA,
          Entity.KPI,
          Entity.QUERY_COST_RECORD,
          Entity.WEB_ANALYTIC_EVENT -> "Insights";
      case Entity.APPLICATION,
          Entity.APP_MARKET_PLACE_DEF,
          Entity.INGESTION_PIPELINE,
          Entity.WORKFLOW,
          Entity.WORKFLOW_DEFINITION,
          Entity.WORKFLOW_INSTANCE,
          Entity.WORKFLOW_INSTANCE_STATE -> "Automation";
      case Entity.AUDIT_LOG,
          Entity.BOT,
          Entity.PERSONA,
          Entity.POLICY,
          Entity.ROLE,
          Entity.TEAM,
          Entity.USER -> "People and access";
      case Entity.ANNOUNCEMENT,
          Entity.CONVERSATION,
          Entity.INTAKE_FORM,
          Entity.TASK,
          Entity.TASK_FORM_SCHEMA -> "Collaboration";
      case Entity.EVENT_SUBSCRIPTION,
          Entity.NOTIFICATION_TEMPLATE,
          Entity.TEST_CONNECTION_DEFINITION,
          Entity.TYPE,
          Entity.PAGE,
          Entity.RDF -> "Platform";
      default -> OTHER;
    };
  }

  private static void register(String resourceName, List<MetadataOperation> operations) {
    if (RESOURCE_DESCRIPTORS.stream().noneMatch(d -> d.getName().equals(resourceName))) {
      RESOURCE_DESCRIPTORS.add(
          new ResourceDescriptor()
              .withName(resourceName)
              .withOperations(operations)
              .withGroup(resourceGroup(resourceName)));
      RESOURCE_DESCRIPTORS.sort(Comparator.comparing(ResourceDescriptor::getName));
    }
  }

  private static List<MetadataOperation> getOperations(
      List<MetadataOperation> entitySpecificOperations, List<String> entityFields) {
    Set<MetadataOperation> operations = new TreeSet<>(COMMON_OPERATIONS);
    if (!nullOrEmpty(entitySpecificOperations)) {
      operations.addAll(entitySpecificOperations);
    }
    // Set up operations based on common fields present in an entity
    if (entityFields.contains(Entity.FIELD_TAGS)) {
      operations.add(MetadataOperation.EDIT_TAGS);
    }
    if (entityFields.contains(Entity.FIELD_OWNERS)) {
      operations.add(MetadataOperation.EDIT_OWNERS);
    }
    if (entityFields.contains(Entity.FIELD_EXTENSION)) {
      operations.add(MetadataOperation.VIEW_CUSTOM_FIELDS);
      operations.add(MetadataOperation.EDIT_CUSTOM_FIELDS);
    }
    if (entityFields.contains("roles") || entityFields.contains("defaultRoles")) {
      operations.add(MetadataOperation.EDIT_ROLE);
    }
    if (entityFields.contains("reviewers")) {
      operations.add(MetadataOperation.EDIT_REVIEWERS);
    }
    if (entityFields.contains(Entity.FIELD_CERTIFICATION)) {
      operations.add(MetadataOperation.EDIT_CERTIFICATION);
    }
    if (entityFields.contains(Entity.FIELD_DOMAINS)) {
      operations.add(MetadataOperation.EDIT_DOMAINS);
    }
    return new ArrayList<>(operations);
  }

  public static List<ResourceDescriptor> listResourceDescriptors() {
    return Collections.unmodifiableList(RESOURCE_DESCRIPTORS);
  }

  public static ResourceDescriptor getResourceDescriptor(String resourceType) {
    ResourceDescriptor rd =
        RESOURCE_DESCRIPTORS.stream()
            .filter(r -> r.getName().equalsIgnoreCase(resourceType))
            .findAny()
            .orElse(null);
    if (rd == null) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.resourceTypeNotFound(resourceType));
    }
    return rd;
  }

  public static Map<String, MetadataOperation> getResourceFieldViewOperations(String resourceType) {
    Map<String, MetadataOperation> rd = ENTITY_FIELD_TO_VIEW_OPERATION_MAP.get(resourceType);
    if (rd == null) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.resourceTypeNotFound(resourceType));
    }
    return rd;
  }

  /** Given an entity field name get the corresponding entity edit operation */
  public static MetadataOperation getEditOperation(String field) {
    return FIELD_TO_EDIT_OPERATION_MAP.get(field);
  }

  public static boolean hasEditOperation(String field) {
    return FIELD_TO_EDIT_OPERATION_MAP.containsKey(field);
  }

  /**
   * Look up an edit operation scoped to a specific entity type, falling back to the global field
   * map when the entity does not declare a per-field override. Lets resources reserve specific
   * fields for narrower operations (e.g. {@code task.assignees} → {@code ReassignTask}) without
   * affecting other resources that share the same field name.
   */
  public static MetadataOperation getEntityEditOperation(String entityType, String field) {
    if (entityType != null) {
      Map<String, MetadataOperation> perEntity = ENTITY_FIELD_TO_EDIT_OPERATION_MAP.get(entityType);
      if (perEntity != null) {
        MetadataOperation override = perEntity.get(field);
        if (override != null) {
          return override;
        }
      }
    }
    return FIELD_TO_EDIT_OPERATION_MAP.get(field);
  }

  public static boolean hasEntityEditOperation(String entityType, String field) {
    return getEntityEditOperation(entityType, field) != null;
  }

  /** Register a per-entity edit operation override for a JSON Patch field path component. */
  public static void mapEntityFieldOperation(
      String entityType, String field, MetadataOperation operation) {
    ENTITY_FIELD_TO_EDIT_OPERATION_MAP
        .computeIfAbsent(entityType, k -> new ConcurrentHashMap<>())
        .put(field, operation);
  }

  /**
   * Registers a field of an entity type whose edits are authorized by what they change, not by the
   * field they name: one location of it can need different operations, so the type's repository
   * derives them from the stored and the patched entity when the patch is applied.
   */
  public static void authorizeFieldByChange(String entityType, String field) {
    ENTITY_FIELDS_AUTHORIZED_BY_CHANGE
        .computeIfAbsent(entityType, k -> ConcurrentHashMap.newKeySet())
        .add(field);
  }

  public static Set<String> fieldsAuthorizedByChange(String entityType) {
    Set<String> fields =
        entityType == null ? null : ENTITY_FIELDS_AUTHORIZED_BY_CHANGE.get(entityType);
    return fields == null ? Set.of() : Collections.unmodifiableSet(fields);
  }

  /** Given an edit operation get the corresponding entity field */
  public static String getField(MetadataOperation operation) {
    return EDIT_OPERATION_TO_OPERATION_MAP.get(operation);
  }

  public static String[] getEditableFields() {
    return FIELD_TO_EDIT_OPERATION_MAP.keySet().toArray(new String[0]);
  }

  private static void mapFieldOperation(MetadataOperation operation, String field) {
    FIELD_TO_EDIT_OPERATION_MAP.put(field, operation);
    EDIT_OPERATION_TO_OPERATION_MAP.put(operation, field);
  }

  public static void entityFieldToViewOperation(
      String entityType, Map<String, MetadataOperation> operations) {
    ENTITY_FIELD_TO_VIEW_OPERATION_MAP.put(entityType, operations);
  }
}

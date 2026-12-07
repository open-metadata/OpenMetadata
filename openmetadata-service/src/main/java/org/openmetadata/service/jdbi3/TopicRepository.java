/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.FIELD_DESCRIPTION;
import static org.openmetadata.service.Entity.FIELD_DISPLAY_NAME;
import static org.openmetadata.service.Entity.FIELD_EXTENSION;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.Entity.populateEntityFieldTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsGracefully;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusiveForUserAppliedTags;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.services.MessagingService;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.topic.CleanupPolicy;
import org.openmetadata.schema.type.topic.TopicSampleData;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.resources.topics.TopicResource;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.util.EntityFieldPath;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;

public class TopicRepository extends EntityRepository<Topic> {
  private static final Set<String> CHANGE_SUMMARY_FIELDS =
      Set.of("messageSchema.schemaFields.description");
  public static final String TOPIC_SAMPLE_DATA_EXTENSION = "topic.sampleData";
  // A PUT loads the stored topic with these fields, and the bulk loader reads schema field tags
  // only with messageSchema. Without it, a re-run that sends no field tags indexes the fields bare.
  private static final String UPDATE_FIELDS = "messageSchema";
  // A PATCH loads the stored topic with these fields so schema field custom-property values,
  // references included, are in place before the patch applies; without them a second write to a
  // field drops the references it holds.
  private static final String PATCH_FIELDS = "messageSchema";
  private static final String MESSAGE_SCHEMA_FIELD = "messageSchema";
  private final TableMetadataLoader schemaFieldExtensions;

  public TopicRepository() {
    super(
        TopicResource.COLLECTION_PATH,
        Entity.TOPIC,
        Topic.class,
        Entity.getCollectionDAO().topicDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS,
        CHANGE_SUMMARY_FIELDS);
    supportsSearch = true;
    // Covered by the parent service delete cascade: search docs by service.id
    // (SearchRepository.deleteOrUpdateChildren) and field_relationship / tag_usage by
    // the root cleanup() FQN prefix. See EntityRepository#descendantsCoveredByAncestorCascade.
    descendantsCoveredByAncestorCascade = true;

    // Register bulk field fetchers for efficient database operations
    fieldFetchers.put(FIELD_TAGS, this::fetchAndSetSchemaFieldTags);
    fieldFetchers.put("followers", this::fetchAndSetFollowers);
    fieldFetchers.put("usageSummary", this::fetchAndSetUsageSummaries);
    fieldFetchers.put("service", this::fetchAndSetServices);
    // The loader's extension read is keyed by child FQN hash, not by entity type, so it serves
    // schema fields exactly as it does table columns.
    schemaFieldExtensions =
        new TableMetadataLoader(
            () -> daoCollection.entityExtensionDAO(), this::customPropertyReferences, Entity.TOPIC);
  }

  @Override
  public void setFullyQualifiedName(Topic topic) {
    topic.setFullyQualifiedName(
        FullyQualifiedName.add(topic.getService().getFullyQualifiedName(), topic.getName()));
    if (topic.getMessageSchema() != null) {
      setFieldFQN(topic.getFullyQualifiedName(), topic.getMessageSchema().getSchemaFields());
    }
  }

  @Override
  public void prepare(Topic topic, boolean update) {
    var messagingService = (MessagingService) getCachedParentOrLoad(topic.getService(), "", ALL);
    topic.setService(messagingService.getEntityReference());
    topic.setServiceType(messagingService.getServiceType());
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("service");
  }

  @Override
  protected ObjectNode storageJsonNode(Topic topic) {
    ObjectNode node = super.storageJsonNode(topic);
    JsonNode messageSchema = node.get("messageSchema");
    if (!(messageSchema instanceof ObjectNode messageSchemaNode)) {
      return node;
    }
    stripSchemaFieldTags(messageSchemaNode.get("schemaFields"));
    stripColumnReferences(messageSchemaNode.get("schemaFields"));
    return node;
  }

  @Override
  protected List<Field> getColumnsForExtensionPersistence(Topic topic) {
    return schemaFieldsOf(topic);
  }

  private void stripSchemaFieldTags(JsonNode schemaFields) {
    if (!(schemaFields instanceof ArrayNode schemaFieldArray)) {
      return;
    }
    for (JsonNode schemaField : schemaFieldArray) {
      if (!(schemaField instanceof ObjectNode schemaFieldNode)) {
        continue;
      }
      schemaFieldNode.remove("tags");
      stripSchemaFieldTags(schemaFieldNode.get("children"));
    }
  }

  @Override
  public void storeEntity(Topic topic, boolean update) {
    store(topic, update);
  }

  @Override
  public void storeEntities(List<Topic> topics) {
    storeMany(topics);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Topic> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Topic::getId).toList();
    deleteToMany(ids, entityType, Relationship.CONTAINS, null);
  }

  @Override
  public void storeRelationships(Topic topic) {
    addServiceRelationship(topic, topic.getService());
  }

  @Override
  protected void storeEntitySpecificRelationshipsForMany(List<Topic> entities) {
    List<CollectionDAO.EntityRelationshipObject> relationships = new ArrayList<>();
    for (Topic topic : entities) {
      EntityReference service = topic.getService();
      if (service == null || service.getId() == null) {
        continue;
      }
      relationships.add(
          newRelationship(
              service.getId(),
              topic.getId(),
              service.getType(),
              entityType,
              Relationship.CONTAINS));
    }
    bulkInsertRelationships(relationships);
  }

  @Override
  public void setFields(Topic topic, Fields fields, RelationIncludes relationIncludes) {
    // Set default service field
    topic.setService(getContainer(topic.getId()));

    if (topic.getMessageSchema() != null) {
      populateEntityFieldTags(
          entityType,
          topic.getMessageSchema().getSchemaFields(),
          topic.getFullyQualifiedName(),
          fields.contains(FIELD_TAGS));
    }
    if (fields.contains(MESSAGE_SCHEMA_FIELD) && fields.contains(FIELD_EXTENSION)) {
      schemaFieldExtensions.loadColumnExtensions(topic.getId(), schemaFieldsOf(topic));
    } else if (fields.contains(MESSAGE_SCHEMA_FIELD)) {
      applyColumnReferences(List.of(topic), TopicRepository::schemaFieldsOf, false);
    }
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<Topic> entities) {
    // Always set default service field for all topics
    fetchAndSetDefaultService(entities);

    fetchAndSetFields(entities, fields);
    fetchAndSetTopicSpecificFields(entities, fields);
    setInheritedFields(entities, fields);
    if (fields.contains(MESSAGE_SCHEMA_FIELD)) {
      applyColumnReferences(
          entities, TopicRepository::schemaFieldsOf, fields.contains(FIELD_EXTENSION));
    }
    entities.forEach(entity -> clearFieldsInternal(entity, fields));
  }

  private void fetchAndSetTopicSpecificFields(List<Topic> topics, Fields fields) {
    if (topics == null || topics.isEmpty()) {
      return;
    }

    if (fields.contains(FIELD_TAGS)) {
      fetchAndSetSchemaFieldTags(topics, fields);
    }

    if (fields.contains("followers")) {
      fetchAndSetFollowers(topics, fields);
    }

    if (fields.contains("usageSummary")) {
      fetchAndSetUsageSummaries(topics, fields);
    }

    if (fields.contains("service")) {
      fetchAndSetServices(topics, fields);
    }
  }

  private void fetchAndSetSchemaFieldTags(List<Topic> topics, Fields fields) {
    if (!fields.contains(FIELD_TAGS) || topics == null || topics.isEmpty()) {
      return;
    }

    // First, fetch topic-level tags (important for search indexing)
    List<String> entityFQNs = topics.stream().map(Topic::getFullyQualifiedName).toList();
    Map<String, List<TagLabel>> tagsMap = batchFetchTags(entityFQNs);
    for (Topic topic : topics) {
      topic.setTags(
          addDerivedTagsGracefully(
              tagsMap.getOrDefault(topic.getFullyQualifiedName(), Collections.emptyList())));
    }

    // Then, if messageSchema field is requested, also fetch schema field tags
    if (fields.contains("messageSchema")) {
      // Filter topics that have message schemas and use bulk tag fetching
      List<Topic> topicsWithSchemas =
          topics.stream().filter(t -> t.getMessageSchema() != null).toList();

      if (!topicsWithSchemas.isEmpty()) {
        bulkPopulateEntityFieldTags(topicsWithSchemas, t -> t.getMessageSchema().getSchemaFields());
        inheritEntityTermsOnFields(
            topicsWithSchemas, t -> t.getMessageSchema().getSchemaFields(), tagsMap);
      }
    }
  }

  private void fetchAndSetFollowers(List<Topic> topics, Fields fields) {
    if (!fields.contains("followers") || topics == null || topics.isEmpty()) {
      return;
    }
    setFieldFromMap(true, topics, batchFetchFollowers(topics), Topic::setFollowers);
  }

  private void fetchAndSetUsageSummaries(List<Topic> topics, Fields fields) {
    if (!fields.contains("usageSummary") || topics == null || topics.isEmpty()) {
      return;
    }
    setFieldFromMap(
        true,
        topics,
        EntityUtil.getLatestUsageForEntities(daoCollection.usageDAO(), entityListToUUID(topics)),
        Topic::setUsageSummary);
  }

  private void fetchAndSetServices(List<Topic> topics, Fields fields) {
    if (!fields.contains("service") || topics == null || topics.isEmpty()) {
      return;
    }
    setFieldFromMap(true, topics, batchFetchServices(topics), Topic::setService);
  }

  @Override
  public void clearFields(Topic topic, Fields fields) {
    /* Nothing to do */
  }

  @Override
  public EntityRepository<Topic>.EntityUpdater getUpdater(
      Topic original, Topic updated, Operation operation, ChangeSource changeSource) {
    return new TopicUpdater(original, updated, operation, changeSource);
  }

  public Topic getSampleData(UUID topicId, boolean authorizePII) {
    // Validate the request content
    Topic topic = find(topicId, NON_DELETED);

    TopicSampleData sampleData =
        JsonUtils.readValue(
            daoCollection
                .entityExtensionDAO()
                .getExtension(topic.getId(), TOPIC_SAMPLE_DATA_EXTENSION),
            TopicSampleData.class);
    topic.setSampleData(sampleData);
    setFieldsInternal(topic, Fields.EMPTY_FIELDS);

    // Set the fields tags. Will be used to mask the sample data
    if (!authorizePII) {
      List<Field> schemaFields =
          topic.getMessageSchema() != null ? topic.getMessageSchema().getSchemaFields() : List.of();
      populateEntityFieldTags(entityType, schemaFields, topic.getFullyQualifiedName(), true);
      topic.setTags(getTags(topic));
      return PIIMasker.getSampleData(topic);
    }

    return topic;
  }

  @Transaction
  public Topic addSampleData(UUID topicId, TopicSampleData sampleData) {
    // Validate the request content
    Topic topic = daoCollection.topicDAO().findEntityById(topicId);

    daoCollection
        .entityExtensionDAO()
        .insert(
            topicId,
            TOPIC_SAMPLE_DATA_EXTENSION,
            "topicSampleData",
            JsonUtils.pojoToJson(sampleData));
    setFieldsInternal(topic, Fields.EMPTY_FIELDS);
    return topic.withSampleData(sampleData);
  }

  @Transaction
  public Topic deleteSampleData(UUID topicId) {
    Topic topic = find(topicId, NON_DELETED);
    daoCollection.entityExtensionDAO().delete(topicId, TOPIC_SAMPLE_DATA_EXTENSION);
    setFieldsInternal(topic, Fields.EMPTY_FIELDS);
    return topic;
  }

  /** One search request against a topic's schema fields; a null sortBy keeps schema order. */
  public record SchemaFieldSearch(
      String query,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder) {}

  /**
   * Matches name, displayName or description at every nesting level, so a hit on a nested field
   * comes back as its own row. See ADR:2026-11-16-topic-schema-field-search-returns-flat-rows.
   */
  public ResultList<Field> searchSchemaFieldsByFQN(String fqn, SchemaFieldSearch search) {
    final String requestedFields =
        search.fieldsParam() != null && search.fieldsParam().contains(FIELD_TAGS) ? FIELD_TAGS : "";
    final Topic topic = getByName(null, fqn, getFields(requestedFields), search.include(), false);
    final List<Field> matches =
        filterSchemaFields(flattenSchemaFields(schemaFieldsOf(topic)), search.query());
    final List<Field> ordered = sortSchemaFields(matches, search.sortBy(), search.sortOrder());
    final ResultList<Field> page = pageOfSchemaFields(ordered, search.limit(), search.offset());
    setSchemaFieldExtensions(topic.getId(), page.getData(), search.fieldsParam());
    return page;
  }

  @Override
  public ChildFieldPageReader.ChildPageEnricher childPageEnricher() {
    return (parent, page, fieldsParam) -> {
      setSchemaFieldExtensions(
          parent.getId(), page.stream().map(Field.class::cast).toList(), fieldsParam);
      return page;
    };
  }

  /**
   * Stored values, references included, when the caller asked for {@code extension}; otherwise the
   * inline copy without its reference values, which are served only with their rows.
   */
  private void setSchemaFieldExtensions(UUID topicId, List<Field> fields, String fieldsParam) {
    if (fieldsParam != null && fieldsParam.contains(FIELD_EXTENSION)) {
      schemaFieldExtensions.loadColumnExtensions(topicId, fields);
    } else {
      schemaFieldExtensions.stripColumnReferences(fields);
    }
  }

  static List<Field> sortSchemaFields(List<Field> fields, String sortBy, String sortOrder) {
    return ChildFieldPageReader.sortChildFields(
            new ArrayList<FieldInterface>(fields), sortBy, sortOrder)
        .stream()
        .map(Field.class::cast)
        .toList();
  }

  private static List<Field> schemaFieldsOf(Topic topic) {
    return topic.getMessageSchema() == null
        ? List.of()
        : listOrEmpty(topic.getMessageSchema().getSchemaFields());
  }

  static List<Field> flattenSchemaFields(List<Field> fields) {
    final List<Field> flattened = new ArrayList<>();
    for (Field field : fields) {
      flattened.add(field);
      flattened.addAll(flattenSchemaFields(listOrEmpty(field.getChildren())));
    }
    return flattened;
  }

  static List<Field> filterSchemaFields(List<Field> fields, String query) {
    if (nullOrEmpty(query) || query.isBlank()) {
      return fields;
    }
    final String searchTerm = query.trim().toLowerCase(Locale.ROOT);
    return fields.stream().filter(field -> schemaFieldMatches(field, searchTerm)).toList();
  }

  private static boolean schemaFieldMatches(Field field, String searchTerm) {
    return Stream.of(field.getName(), field.getDisplayName(), field.getDescription())
        .anyMatch(value -> value != null && value.toLowerCase(Locale.ROOT).contains(searchTerm));
  }

  static ResultList<Field> pageOfSchemaFields(List<Field> fields, int limit, int offset) {
    final int total = fields.size();
    final int fromIndex = Math.min(offset, total);
    final int toIndex = Math.min(offset + limit, total);
    final String before = offset > 0 ? String.valueOf(Math.max(0, offset - limit)) : null;
    final String after = toIndex < total ? String.valueOf(toIndex) : null;
    final List<Field> page =
        fields.subList(fromIndex, toIndex).stream().map(TopicRepository::withoutChildren).toList();
    return new ResultList<>(new ArrayList<>(page), before, after, total);
  }

  /**
   * Search lists every match as its own row, so a matched parent must not also carry its children:
   * a child that matches too would appear twice with the same FQN. Copied because the parent topic
   * may be a cached instance.
   */
  private static Field withoutChildren(Field field) {
    return JsonUtils.deepCopy(field, Field.class).withChildren(null);
  }

  private void setFieldFQN(String parentFQN, List<Field> fields) {
    fields.forEach(
        c -> {
          FullyQualifiedName.validateFqnName(c.getName());
          String fieldFqn = FullyQualifiedName.add(parentFQN, c.getName());
          c.setFullyQualifiedName(fieldFqn);
          if (c.getChildren() != null) {
            setFieldFQN(fieldFqn, c.getChildren());
          }
        });
  }

  List<Field> cloneWithoutTags(List<Field> fields) {
    if (nullOrEmpty(fields)) {
      return fields;
    }
    List<Field> copy = new ArrayList<>();
    fields.forEach(f -> copy.add(cloneWithoutTags(f)));
    return copy;
  }

  private Field cloneWithoutTags(Field field) {
    List<Field> children = cloneWithoutTags(field.getChildren());
    return new Field()
        .withDescription(field.getDescription())
        .withName(field.getName())
        .withDisplayName(field.getDisplayName())
        .withFullyQualifiedName(field.getFullyQualifiedName())
        .withDataType(field.getDataType())
        .withDataTypeDisplay(field.getDataTypeDisplay())
        .withChildren(children);
  }

  private void validateSchemaFieldTags(List<Field> fields) {
    // Add field level tags by adding tag to field relationship
    for (Field field : fields) {
      validateTags(field.getTags());
      field.setTags(addDerivedTags(field.getTags()));
      checkMutuallyExclusiveForUserAppliedTags(field.getTags());
      if (field.getChildren() != null) {
        validateSchemaFieldTags(field.getChildren());
      }
    }
  }

  private void applyTags(List<Field> fields) {
    // Add field level tags by adding tag to field relationship
    for (Field field : fields) {
      applyTags(field.getTags(), field.getFullyQualifiedName());
      if (field.getChildren() != null) {
        applyTags(field.getChildren());
      }
    }
  }

  @Override
  public void applyTags(Topic topic) {
    // Add table level tags by adding tag to table relationship
    super.applyTags(topic);
    if (topic.getMessageSchema() != null) {
      applyTags(topic.getMessageSchema().getSchemaFields());
    }
  }

  @Override
  protected EntityReference getParentReference(Topic entity) {
    return entity.getService();
  }

  @Override
  public EntityInterface<?> getParentEntity(Topic entity, String fields) {
    if (entity.getService() == null) {
      return null;
    }
    return Entity.getEntity(entity.getService(), fields, Include.ALL);
  }

  @Override
  public void validateTags(Topic entity) {
    super.validateTags(entity);
    if (entity.getMessageSchema() != null) {
      validateSchemaFieldTags(entity.getMessageSchema().getSchemaFields());
    }
  }

  @Override
  public List<TagLabel> getAllTags(EntityInterface<?> entity) {
    List<TagLabel> allTags = new ArrayList<>();
    Topic topic = (Topic) entity;
    EntityUtil.mergeTags(allTags, topic.getTags());
    List<Field> schemaFields =
        topic.getMessageSchema() != null ? topic.getMessageSchema().getSchemaFields() : null;
    EntityUtil.mergeFieldTags(allTags, schemaFields);
    return allTags;
  }

  @Override
  public Fields getPolicyTagFields() {
    return getOnlySupportedFields("tags,messageSchema");
  }

  public static Set<TagLabel> getAllFieldTags(Field field) {
    Set<TagLabel> tags = new HashSet<>();
    if (!listOrEmpty(field.getTags()).isEmpty()) {
      tags.addAll(field.getTags());
    }
    for (Field c : listOrEmpty(field.getChildren())) {
      tags.addAll(getAllFieldTags(c));
    }
    return tags;
  }

  private Map<UUID, List<EntityReference>> batchFetchFollowers(List<Topic> topics) {
    var followersMap = new HashMap<UUID, List<EntityReference>>();
    if (topics == null || topics.isEmpty()) {
      return followersMap;
    }

    // Initialize empty lists for all topics
    topics.forEach(topic -> followersMap.put(topic.getId(), new ArrayList<>()));

    // Single batch query to get all followers for all topics
    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(topics),
                org.openmetadata.schema.type.Relationship.FOLLOWS.ordinal());

    // Group followers by topic ID
    records.forEach(
        record -> {
          var topicId = UUID.fromString(record.getToId());
          var followerRef =
              Entity.getEntityReferenceById(
                  record.getFromEntity(), UUID.fromString(record.getFromId()), NON_DELETED);
          followersMap.get(topicId).add(followerRef);
        });

    return followersMap;
  }

  private Map<UUID, EntityReference> batchFetchServices(List<Topic> topics) {
    var serviceMap = new HashMap<UUID, EntityReference>();
    if (topics == null || topics.isEmpty()) {
      return serviceMap;
    }

    final var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(topics),
                org.openmetadata.schema.type.Relationship.CONTAINS.ordinal());

    final var serviceIds =
        records.stream().map(record -> UUID.fromString(record.getFromId())).toList();
    final var serviceRefs =
        Entity.getEntityReferencesByIds(Entity.MESSAGING_SERVICE, serviceIds, NON_DELETED).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity()));
    for (final var record : records) {
      final var serviceId = UUID.fromString(record.getFromId());
      final var serviceRef = serviceRefs.get(serviceId);
      if (serviceRef == null) {
        throw EntityNotFoundException.byMessage(
            CatalogExceptionMessage.entityNotFound(Entity.MESSAGING_SERVICE, serviceId));
      }
      serviceMap.put(UUID.fromString(record.getToId()), serviceRef);
    }

    return serviceMap;
  }

  private void fetchAndSetDefaultService(List<Topic> topics) {
    if (topics == null || topics.isEmpty()) {
      return;
    }

    // Use the existing batch fetch method
    var serviceMap = batchFetchServices(topics);

    // Set service for all topics
    topics.forEach(topic -> topic.setService(serviceMap.get(topic.getId())));
  }

  public class TopicUpdater extends ColumnEntityUpdater {
    public static final String FIELD_DATA_TYPE_DISPLAY = "dataTypeDisplay";

    public TopicUpdater(
        Topic original, Topic updated, Operation operation, ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
    }

    @Override
    protected boolean supportsColumnExtension() {
      return true;
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(
          "maximumMessageSize",
          () ->
              recordChange(
                  "maximumMessageSize",
                  original.getMaximumMessageSize(),
                  updated.getMaximumMessageSize()));
      compareAndUpdate(
          "minimumInSyncReplicas",
          () ->
              recordChange(
                  "minimumInSyncReplicas",
                  original.getMinimumInSyncReplicas(),
                  updated.getMinimumInSyncReplicas()));
      compareAndUpdate(
          "partitions",
          () -> {
            // Partitions is a required field. Cannot be null.
            if (updated.getPartitions() != null) {
              recordChange("partitions", original.getPartitions(), updated.getPartitions());
            }
          });
      compareAndUpdate(
          "replicationFactor",
          () ->
              recordChange(
                  "replicationFactor",
                  original.getReplicationFactor(),
                  updated.getReplicationFactor()));
      compareAndUpdate(
          "retentionTime",
          () ->
              recordChange(
                  "retentionTime", original.getRetentionTime(), updated.getRetentionTime()));
      compareAndUpdate(
          "retentionSize",
          () ->
              recordChange(
                  "retentionSize", original.getRetentionSize(), updated.getRetentionSize()));
      compareAndUpdate(
          "messageSchema",
          () -> {
            if (updated.getMessageSchema() != null) {
              recordChange(
                  "messageSchema.schemaText",
                  original.getMessageSchema() == null
                      ? null
                      : original.getMessageSchema().getSchemaText(),
                  updated.getMessageSchema().getSchemaText());
              recordChange(
                  "messageSchema.schemaType",
                  original.getMessageSchema() == null
                      ? null
                      : original.getMessageSchema().getSchemaType(),
                  updated.getMessageSchema().getSchemaType());
              updateSchemaFields(
                  "messageSchema.schemaFields",
                  original.getMessageSchema() == null
                      ? new ArrayList<>()
                      : listOrEmpty(original.getMessageSchema().getSchemaFields()),
                  listOrEmpty(updated.getMessageSchema().getSchemaFields()),
                  EntityUtil.schemaFieldMatch);
            }
          });
      compareAndUpdate(
          "topicConfig",
          () -> recordChange("topicConfig", original.getTopicConfig(), updated.getTopicConfig()));
      compareAndUpdate("cleanupPolicies", () -> updateCleanupPolicies(original, updated));
      compareAndUpdate(
          "sourceUrl",
          () -> recordChange("sourceUrl", original.getSourceUrl(), updated.getSourceUrl()));
      compareAndUpdate(
          "sourceHash",
          () ->
              recordChange(
                  "sourceHash",
                  original.getSourceHash(),
                  updated.getSourceHash(),
                  false,
                  EntityUtil.objectMatch,
                  false));
    }

    private void updateCleanupPolicies(Topic original, Topic updated) {
      List<CleanupPolicy> added = new ArrayList<>();
      List<CleanupPolicy> deleted = new ArrayList<>();
      recordListChange(
          "cleanupPolicies",
          original.getCleanupPolicies(),
          updated.getCleanupPolicies(),
          added,
          deleted,
          CleanupPolicy::equals);
    }

    private void updateSchemaFields(
        String fieldName,
        List<Field> origFields,
        List<Field> updatedFields,
        BiPredicate<Field, Field> fieldMatch) {
      // The loop below names each updated field "updated", hiding the updated topic.
      UUID topicId = original.getId();
      List<Field> deletedFields = new ArrayList<>();
      List<Field> addedFields = new ArrayList<>();
      recordListChange(
          fieldName, origFields, updatedFields, addedFields, deletedFields, fieldMatch);
      // carry forward tags and description if deletedFields matches added field
      Map<String, Field> addedFieldMap =
          addedFields.stream().collect(Collectors.toMap(Field::getName, Function.identity()));

      for (Field deleted : deletedFields) {
        if (addedFieldMap.containsKey(deleted.getName())) {
          Field addedField = addedFieldMap.get(deleted.getName());
          if (nullOrEmpty(addedField.getDescription()) && nullOrEmpty(deleted.getDescription())) {
            addedField.setDescription(deleted.getDescription());
          }
          if (nullOrEmpty(addedField.getTags()) && nullOrEmpty(deleted.getTags())) {
            addedField.setTags(deleted.getTags());
          }
        }
      }

      // Delete tags and custom-property values related to deleted fields
      deletedFields.forEach(
          deleted -> {
            daoCollection
                .tagUsageDAO()
                .deleteFieldTags(
                    deleted.getFullyQualifiedName(), addedFieldMap.containsKey(deleted.getName()));
            deleteColumnExtension(topicId, deleted.getFullyQualifiedName());
          });

      // Add tags related to newly added fields
      for (Field added : addedFields) {
        applyTags(added.getTags(), added.getFullyQualifiedName());
      }
      // Added fields are skipped by the existing-field loop below.
      storeColumnExtensions(topicId, addedFields);

      // Carry forward the user generated metadata from existing fields to new fields
      for (Field updated : updatedFields) {
        // Find stored field matching name, data type and ordinal position
        Field stored =
            origFields.stream().filter(c -> fieldMatch.test(c, updated)).findAny().orElse(null);
        if (stored == null) { // New field added
          continue;
        }

        String schemaFieldPrefix = EntityFieldPath.childKey(fieldName, updated.getName());
        updateFieldDescription(schemaFieldPrefix, stored, updated);
        updateFieldDataTypeDisplay(schemaFieldPrefix, stored, updated);
        updateFieldDisplayName(schemaFieldPrefix, stored, updated);
        updated.setTags(
            updateTags(
                stored.getFullyQualifiedName(),
                EntityUtil.getFieldName(schemaFieldPrefix, FIELD_TAGS),
                stored.getTags(),
                updated.getTags()));
        updateColumnExtension(topicId, schemaFieldPrefix, stored, updated);

        if (updated.getChildren() != null && stored.getChildren() != null) {
          updateSchemaFields(
              schemaFieldPrefix,
              listOrEmpty(stored.getChildren()),
              listOrEmpty(updated.getChildren()),
              fieldMatch);
        }
      }

      majorVersionChange = majorVersionChange || !deletedFields.isEmpty();
    }

    private void updateFieldDescription(String fieldPrefix, Field origField, Field updatedField) {
      if (operation.isPut() && !nullOrEmpty(origField.getDescription()) && updatedByBot()) {
        updatedField.setDescription(origField.getDescription());
        return;
      }
      recordChange(
          EntityUtil.getFieldName(fieldPrefix, FIELD_DESCRIPTION),
          origField.getDescription(),
          updatedField.getDescription());
    }

    private void updateFieldDisplayName(String fieldPrefix, Field origField, Field updatedField) {
      if (operation.isPut() && !nullOrEmpty(origField.getDisplayName()) && updatedByBot()) {
        updatedField.setDisplayName(origField.getDisplayName());
        return;
      }
      recordChange(
          EntityUtil.getFieldName(fieldPrefix, FIELD_DISPLAY_NAME),
          origField.getDisplayName(),
          updatedField.getDisplayName());
    }

    private void updateFieldDataTypeDisplay(
        String fieldPrefix, Field origField, Field updatedField) {
      if (operation.isPut() && !nullOrEmpty(origField.getDataTypeDisplay()) && updatedByBot()) {
        updatedField.setDataTypeDisplay(origField.getDataTypeDisplay());
        return;
      }
      recordChange(
          EntityUtil.getFieldName(fieldPrefix, FIELD_DATA_TYPE_DISPLAY),
          origField.getDataTypeDisplay(),
          updatedField.getDataTypeDisplay());
    }
  }
}

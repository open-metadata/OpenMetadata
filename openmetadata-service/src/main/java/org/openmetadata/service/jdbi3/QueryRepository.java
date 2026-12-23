package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_FIELDS_CHANGED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.USER;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.context.review.MemoryEvidenceHolds;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.resources.query.QueryResource;
import org.openmetadata.service.search.vector.QueryBodyTextContributor;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

@Slf4j
public class QueryRepository extends EntityRepository<Query> {
  private static final List<StoredParentReference<Query>> STORED_PARENT_REFERENCES =
      List.of(new StoredParentReference<>(Query::getService, Query::setService));

  private static final String QUERY_USED_IN_FIELD = "queryUsedIn";
  private static final String QUERY_USERS_FIELD = "users";
  private static final String QUERY_PATCH_FIELDS = "users,query,queryUsedIn,processedLineage";
  private static final String QUERY_UPDATE_FIELDS = "users,queryUsedIn,processedLineage";
  public static final int DOMAIN_REINDEX_BATCH_SIZE = 100;
  private static final String INITIAL_QUERY_ID_CURSOR = "";
  private static final Set<String> QUERY_ANCESTOR_DOMAIN_SOURCE_TYPES =
      Set.of(Entity.DATABASE_SERVICE, Entity.DATABASE, Entity.DATABASE_SCHEMA);

  public QueryRepository() {
    super(
        QueryResource.COLLECTION_PATH,
        Entity.QUERY,
        Query.class,
        Entity.getCollectionDAO().queryDAO(),
        QUERY_PATCH_FIELDS,
        QUERY_UPDATE_FIELDS);
    supportsSearch = true;
    QueryBodyTextContributor.INSTANCE.register();
  }

  @Override
  public void setFullyQualifiedName(Query query) {
    query.setFullyQualifiedName(
        FullyQualifiedName.add(query.getService().getFullyQualifiedName(), query.getName()));
  }

  /**
   * Runs before every delete, direct or cascaded from the service, while the relationship rows
   * naming the memories this Query supports still exist: a Query has no soft delete.
   */
  @Override
  protected void preDelete(Query query, String deletedBy, boolean hardDelete) {
    MemoryEvidenceHolds.inCatalog().holdMemoriesSupportedBy(query);
  }

  @Override
  protected void entitySpecificCleanup(Query entityInterface) {
    daoCollection
        .queryCostRecordTimeSeriesDAO()
        .deleteWithEntityFqnHash(entityInterface.getFullyQualifiedName());
  }

  @Override
  public void setFields(Query entity, EntityUtil.Fields fields, RelationIncludes relationIncludes) {
    entity.setQueryUsedIn(getQueryUsageForFields(entity, fields));
    entity.withUsers(fields.contains("users") ? getQueryUsers(entity) : entity.getUsers());
  }

  @Override
  protected void setInheritedFields(Query query, EntityUtil.Fields fields) {
    setInheritedFields(List.of(query), fields);
  }

  @Override
  protected void setInheritedFields(List<Query> queries, EntityUtil.Fields fields) {
    if (fields.contains(FIELD_DOMAINS) && !nullOrEmpty(queries)) {
      final Map<UUID, Table> tablesById = loadTablesWithDomains(queries);
      queries.forEach(query -> query.setDomains(QueryDomainInheritance.resolve(query, tablesById)));
    }
  }

  @Override
  public void clearFields(Query entity, EntityUtil.Fields fields) {
    entity.withQueryUsedIn(fields.contains(QUERY_USED_IN_FIELD) ? entity.getQueryUsedIn() : null);
    entity.withUsers(fields.contains("users") ? entity.getUsers() : null);
  }

  @Override
  public void setFieldsInBulk(EntityUtil.Fields fields, List<Query> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    // Bulk fetch and set services for all queries first
    fetchAndSetServices(entities);

    // Bulk fetch and set query-specific fields
    fetchAndSetQueryUsage(entities, fields);
    fetchAndSetQueryUsers(entities, fields);

    // Then call parent's implementation which handles standard fields
    super.setFieldsInBulk(fields, entities);
  }

  private void fetchAndSetServices(List<Query> queries) {
    if (queries == null || queries.isEmpty()) {
      return;
    }

    // Many queries already have service set from when they were created
    // For those that don't, we need to fetch it
    var queriesNeedingService = queries.stream().filter(q -> q.getService() == null).toList();

    if (!queriesNeedingService.isEmpty()) {
      // For queries, service information is stored differently
      // Query doesn't have a direct CONTAINS relationship with service
      // Instead, it has the service reference stored in its JSON
      queriesNeedingService.forEach(
          query -> {
            try {
              // The service should already be set in setFields for individual entities
              // This is a fallback for bulk operations
              var service =
                  Entity.getEntityReferenceByName(
                      Entity.DATABASE_SERVICE, query.getService().getName(), Include.NON_DELETED);
              query.withService(service);
            } catch (Exception e) {
              LOG.warn("Could not fetch service for query: {}", query.getId(), e);
            }
          });
    }
  }

  private void fetchAndSetQueryUsage(List<Query> queries, EntityUtil.Fields fields) {
    if (!needsQueryUsage(fields) || queries == null || queries.isEmpty()) {
      return;
    }
    final Map<UUID, List<EntityReference>> queryUsageMap =
        fields.contains(QUERY_USED_IN_FIELD) ? getQueryUsage(queries) : getTableUsage(queries);
    queries.forEach(
        query -> query.setQueryUsedIn(queryUsageMap.getOrDefault(query.getId(), List.of())));
  }

  /** {@link #getQueryUsage(Query)} for many queries in one batch, keyed by query id. */
  public Map<UUID, List<EntityReference>> getQueryUsage(List<Query> queries) {
    if (queries.isEmpty()) {
      return Map.of();
    }
    final List<CollectionDAO.EntityRelationshipObject> relationships =
        daoCollection
            .relationshipDAO()
            .findFromBatch(queryIds(queries), Entity.QUERY, Relationship.MENTIONED_IN.ordinal());
    final Map<String, Map<UUID, EntityReference>> referencesByType =
        loadQueryUsageReferences(relationships);
    final Map<UUID, List<EntityReference>> queryUsageMap = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : relationships) {
      final EntityReference entityRef =
          referencesByType
              .getOrDefault(record.getFromEntity(), Map.of())
              .get(UUID.fromString(record.getFromId()));
      if (entityRef != null) {
        queryUsageMap
            .computeIfAbsent(UUID.fromString(record.getToId()), ignored -> new ArrayList<>())
            .add(entityRef);
      }
    }
    return queryUsageMap;
  }

  /** The tables each query is used in, as bare references: all that domain inheritance reads. */
  private Map<UUID, List<EntityReference>> getTableUsage(List<Query> queries) {
    final Map<UUID, List<EntityReference>> queryUsageMap = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record :
        findActiveTableUsageRelationships(queryIds(queries))) {
      if (Entity.TABLE.equals(record.getFromEntity())) {
        queryUsageMap
            .computeIfAbsent(UUID.fromString(record.getToId()), ignored -> new ArrayList<>())
            .add(
                new EntityReference()
                    .withId(UUID.fromString(record.getFromId()))
                    .withType(Entity.TABLE));
      }
    }
    return queryUsageMap;
  }

  private static List<String> queryIds(List<Query> queries) {
    return queries.stream().map(q -> q.getId().toString()).toList();
  }

  private Map<String, Map<UUID, EntityReference>> loadQueryUsageReferences(
      List<CollectionDAO.EntityRelationshipObject> relationships) {
    final Map<String, Set<UUID>> idsByType = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : relationships) {
      idsByType
          .computeIfAbsent(record.getFromEntity(), ignored -> new HashSet<>())
          .add(UUID.fromString(record.getFromId()));
    }

    final Map<String, Map<UUID, EntityReference>> referencesByType = new HashMap<>();
    idsByType.forEach(
        (type, ids) -> {
          final List<EntityReference> references =
              Entity.getEntityReferencesByIds(type, new ArrayList<>(ids), Include.ALL);
          referencesByType.put(
              type,
              references.stream()
                  .collect(Collectors.toMap(EntityReference::getId, Function.identity())));
        });
    return referencesByType;
  }

  private boolean needsQueryUsage(EntityUtil.Fields fields) {
    return fields.contains(QUERY_USED_IN_FIELD) || fields.contains(FIELD_DOMAINS);
  }

  private List<EntityReference> getQueryUsageForFields(Query query, EntityUtil.Fields fields) {
    if (fields.contains(QUERY_USED_IN_FIELD)) {
      return getQueryUsage(query);
    }
    if (fields.contains(FIELD_DOMAINS)) {
      return findActiveTableUsageRelationships(List.of(query.getId().toString())).stream()
          .map(
              record ->
                  new EntityReference()
                      .withId(UUID.fromString(record.getFromId()))
                      .withType(record.getFromEntity()))
          .toList();
    }
    return query.getQueryUsedIn();
  }

  private List<CollectionDAO.EntityRelationshipObject> findActiveTableUsageRelationships(
      List<String> queryIds) {
    return daoCollection
        .relationshipDAO()
        .findFromBatch(queryIds, Relationship.MENTIONED_IN.ordinal(), Entity.TABLE, Entity.QUERY);
  }

  private Map<UUID, Table> loadTablesWithDomains(List<Query> queries) {
    final Set<UUID> tableIds = getUsedTableIds(queries);
    Map<UUID, Table> result = Map.of();
    if (!tableIds.isEmpty()) {
      final TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
      final List<Table> tables =
          repository.get(
              null,
              new ArrayList<>(tableIds),
              repository.getFields(FIELD_DOMAINS),
              Include.NON_DELETED);
      result = tables.stream().collect(Collectors.toMap(Table::getId, Function.identity()));
    }
    return result;
  }

  private Set<UUID> getUsedTableIds(List<Query> queries) {
    return queries.stream()
        .filter(query -> !QueryDomainInheritance.hasExplicitDomains(query))
        .flatMap(query -> listOrEmpty(query.getQueryUsedIn()).stream())
        .filter(reference -> Entity.TABLE.equals(reference.getType()))
        .map(EntityReference::getId)
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  /**
   * Loads the users of every query with one relationship read and one reference read, under the
   * rules {@link #getQueryUsers} applies to a single query: users only, and only ones not deleted.
   * clearFields keeps this list, so a list and a single read return the same users.
   */
  private void fetchAndSetQueryUsers(List<Query> queries, EntityUtil.Fields fields) {
    if (!fields.contains("users") || queries == null || queries.isEmpty()) {
      return;
    }
    Set<String> queryIds =
        queries.stream().map(q -> q.getId().toString()).collect(Collectors.toSet());
    Map<UUID, List<UUID>> userIdsByQuery = new HashMap<>();
    Set<UUID> userIds = new LinkedHashSet<>();
    for (CollectionDAO.EntityRelationshipObject relationship :
        findFromRecordsBatch(queryIds, Entity.QUERY, Relationship.USES, USER)) {
      UUID userId = UUID.fromString(relationship.getFromId());
      userIdsByQuery
          .computeIfAbsent(UUID.fromString(relationship.getToId()), k -> new ArrayList<>())
          .add(userId);
      userIds.add(userId);
    }
    Map<UUID, EntityReference> usersById =
        Entity.getEntityRelationshipRepository()
            .getEntityReferences(
                userIds.stream()
                    .map(id -> EntityRelationshipRecord.builder().id(id).type(USER).build())
                    .toList(),
                Include.NON_DELETED)
            .stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a));
    queries.forEach(
        query ->
            query.withUsers(
                userIdsByQuery.getOrDefault(query.getId(), List.of()).stream()
                    .map(usersById::get)
                    .filter(Objects::nonNull)
                    .sorted(EntityUtil.compareEntityReference)
                    .toList()));
  }

  public List<EntityReference> getQueryUsage(Query queryEntity) {
    return queryEntity == null
        ? Collections.emptyList()
        : findFrom(queryEntity.getId(), Entity.QUERY, Relationship.MENTIONED_IN, null);
  }

  public List<EntityReference> getQueryUsers(Query queryEntity) {
    return queryEntity == null
        ? Collections.emptyList()
        : findFrom(queryEntity.getId(), Entity.QUERY, Relationship.USES, USER);
  }

  public void forEachQueryBatchForDomainSource(
      String sourceType,
      UUID sourceId,
      String sourceFqn,
      Consumer<List<EntityReference>> batchConsumer) {
    String afterQueryId = INITIAL_QUERY_ID_CURSOR;
    List<String> queryIds =
        getQueryIdsForDomainSource(sourceType, sourceId, sourceFqn, afterQueryId);
    while (!queryIds.isEmpty()) {
      batchConsumer.accept(toQueryReferences(queryIds));
      afterQueryId = queryIds.getLast();
      queryIds =
          queryIds.size() == DOMAIN_REINDEX_BATCH_SIZE
              ? getQueryIdsForDomainSource(sourceType, sourceId, sourceFqn, afterQueryId)
              : List.of();
    }
  }

  private List<String> getQueryIdsForDomainSource(
      String sourceType, UUID sourceId, String sourceFqn, String afterQueryId) {
    List<String> queryIds = List.of();
    if (Entity.TABLE.equals(sourceType)) {
      queryIds =
          daoCollection
              .relationshipDAO()
              .findQueryIdsForTableAfter(
                  sourceId,
                  Relationship.MENTIONED_IN.ordinal(),
                  afterQueryId,
                  DOMAIN_REINDEX_BATCH_SIZE);
    } else if (QUERY_ANCESTOR_DOMAIN_SOURCE_TYPES.contains(sourceType) && !nullOrEmpty(sourceFqn)) {
      queryIds =
          daoCollection
              .relationshipDAO()
              .findQueryIdsForTableFqnPrefixAfter(
                  FullyQualifiedName.buildHash(sourceFqn) + ".%",
                  Relationship.MENTIONED_IN.ordinal(),
                  afterQueryId,
                  DOMAIN_REINDEX_BATCH_SIZE);
    }
    return queryIds;
  }

  private List<EntityReference> toQueryReferences(List<String> queryIds) {
    return queryIds.stream()
        .map(UUID::fromString)
        .map(queryId -> new EntityReference().withId(queryId).withType(Entity.QUERY))
        .toList();
  }

  @Override
  public EntityInterface<?> getParentEntity(Query entity, String fields) {
    return Entity.getEntity(entity.getService(), fields, Include.ALL);
  }

  @Override
  @SneakyThrows
  public void prepare(Query entity, boolean update) {
    if (nullOrEmpty(entity.getName())) {
      String checkSum = EntityUtil.hash(entity.getQuery());
      entity.setChecksum(checkSum);
      entity.setName(checkSum);
    }
    entity.setUsers(EntityUtil.populateEntityReferences(entity.getUsers()));
    DatabaseService service = Entity.getEntity(entity.getService(), "", Include.ALL);
    entity.setService(service.getEntityReference());
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("queryUsedIn", "users");
  }

  @Override
  public void storeEntity(Query queryEntity, boolean update) {
    store(queryEntity, update);
  }

  @Override
  public void storeEntities(List<Query> entities) {
    storeMany(entities);
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Query> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Query::getId).toList();
    deleteToMany(ids, Entity.QUERY, Relationship.USES, Entity.USER);
    deleteToMany(ids, entityType, Relationship.CONTAINS, null);
    deleteFromMany(ids, Entity.QUERY, Relationship.MENTIONED_IN, null);
  }

  @Override
  public void storeRelationships(Query queryEntity) {
    // Store Query Users Relation
    if (queryEntity.getUsers() != null) {
      for (EntityReference entityRef : queryEntity.getUsers()) {
        addRelationship(
            entityRef.getId(), queryEntity.getId(), USER, Entity.QUERY, Relationship.USES);
      }
    }

    // Store Query Used in Relation
    storeQueryUsedIn(queryEntity.getId(), queryEntity.getQueryUsedIn(), null);
    // The service contains the query
    addServiceRelationship(queryEntity, queryEntity.getService());
  }

  @Override
  public EntityRepository<Query>.EntityUpdater getUpdater(
      Query original, Query updated, Operation operation, ChangeSource changeSource) {
    return new QueryUpdater(original, updated, operation);
  }

  private void storeQueryUsedIn(
      UUID queryId, List<EntityReference> addQueryUsedIn, List<EntityReference> deleteQueryUsedIn) {
    for (EntityReference entityRef : listOrEmpty(addQueryUsedIn)) {
      addRelationship(
          entityRef.getId(), queryId, entityRef.getType(), Entity.QUERY, Relationship.MENTIONED_IN);
    }
    for (EntityReference entityRef : listOrEmpty(deleteQueryUsedIn)) {
      deleteRelationship(
          entityRef.getId(), entityRef.getType(), queryId, Entity.QUERY, Relationship.MENTIONED_IN);
    }
  }

  public RestUtil.PutResponse<?> addQueryUser(
      UriInfo uriInfo, String updatedBy, UUID queryId, List<String> userFqnList) {
    Query query = Entity.getEntity(Entity.QUERY, queryId, QUERY_USERS_FIELD, Include.NON_DELETED);
    List<EntityReference> oldValue = query.getUsers();

    for (String userFqn : userFqnList) {
      User user = Entity.getEntityByName(USER, userFqn, "", Include.NON_DELETED);
      EntityReference entityRef = user.getEntityReference();
      addRelationship(
          entityRef.getId(), queryId, entityRef.getType(), Entity.QUERY, Relationship.USES);
    }
    // Populate Fields
    setFieldsInternal(query, new EntityUtil.Fields(allowedFields, QUERY_USERS_FIELD));
    Entity.withHref(uriInfo, query.getUsers());
    ChangeEvent changeEvent =
        getQueryChangeEvent(
            updatedBy, QUERY_USERS_FIELD, oldValue, query.getUsers(), withHref(uriInfo, query));
    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  public RestUtil.PutResponse<?> addQueryUsedBy(
      UriInfo uriInfo, String updatedBy, UUID queryId, List<String> userList) {
    Query query = Entity.getEntity(Entity.QUERY, queryId, QUERY_UPDATE_FIELDS, Include.NON_DELETED);
    Query oldQuery = JsonUtils.readValue(JsonUtils.pojoToJson(query), Query.class);
    query.getUsedBy().addAll(userList);
    ChangeEvent changeEvent =
        getQueryChangeEvent(
            updatedBy,
            QUERY_USERS_FIELD,
            oldQuery.getUsedBy(),
            query.getUsers(),
            withHref(uriInfo, query));
    update(uriInfo, oldQuery, query, updatedBy);
    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  public RestUtil.PutResponse<?> addQueryUsage(
      UriInfo uriInfo, String updatedBy, UUID queryId, List<EntityReference> entityIds) {
    Query query = Entity.getEntity(Entity.QUERY, queryId, QUERY_USED_IN_FIELD, Include.NON_DELETED);
    List<EntityReference> oldValue = query.getQueryUsedIn();
    // Create Relationships
    entityIds.forEach(
        entityRef ->
            addRelationship(
                entityRef.getId(),
                queryId,
                entityRef.getType(),
                Entity.QUERY,
                Relationship.MENTIONED_IN));

    // Populate Fields
    populateQueryUsageAndDomains(query);
    Entity.withHref(uriInfo, query.getQueryUsedIn());
    ChangeEvent changeEvent =
        getQueryChangeEvent(
            updatedBy,
            QUERY_USED_IN_FIELD,
            oldValue,
            query.getQueryUsedIn(),
            withHref(uriInfo, query));
    dispatchQueryUsageUpdate(query, changeEvent);
    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  public RestUtil.PutResponse<?> removeQueryUsedIn(
      UriInfo uriInfo, String updatedBy, UUID queryId, List<EntityReference> entityIds) {
    Query query = Entity.getEntity(Entity.QUERY, queryId, QUERY_USED_IN_FIELD, Include.NON_DELETED);
    List<EntityReference> oldValue = query.getQueryUsedIn();

    for (EntityReference ref : entityIds) {
      deleteRelationship(
          ref.getId(), ref.getType(), queryId, Entity.QUERY, Relationship.MENTIONED_IN);
    }

    // Populate Fields
    populateQueryUsageAndDomains(query);
    Entity.withHref(uriInfo, query.getQueryUsedIn());
    ChangeEvent changeEvent =
        getQueryChangeEvent(
            updatedBy,
            QUERY_USED_IN_FIELD,
            oldValue,
            query.getQueryUsedIn(),
            withHref(uriInfo, query));
    dispatchQueryUsageUpdate(query, changeEvent);
    return new RestUtil.PutResponse<>(Response.Status.CREATED, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  private void dispatchQueryUsageUpdate(final Query query, final ChangeEvent changeEvent) {
    query.setIncrementalChangeDescription(changeEvent.getChangeDescription());
    query.setChangeDescription(changeEvent.getChangeDescription());
    postUpdate(query, query);
  }

  @Override
  protected void postUpdate(Query original, Query updated) {
    populateQueryUsageAndDomains(updated);
    super.postUpdate(original, updated);
  }

  private void populateQueryUsageAndDomains(Query query) {
    EntityUtil.Fields fields =
        new EntityUtil.Fields(allowedFields, QUERY_USED_IN_FIELD + "," + FIELD_DOMAINS);
    setFieldsInternal(query, fields);
    setInheritedFields(query, fields);
  }

  private ChangeEvent getQueryChangeEvent(
      String updatedBy, String fieldUpdated, Object oldValue, Object newValue, Query updatedQuery) {
    FieldChange fieldChange =
        new FieldChange().withName(fieldUpdated).withNewValue(newValue).withOldValue(oldValue);
    ChangeDescription change =
        new ChangeDescription().withPreviousVersion(updatedQuery.getVersion());
    change.getFieldsUpdated().add(fieldChange);
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEntity(updatedQuery)
        .withChangeDescription(change)
        .withEventType(ENTITY_UPDATED)
        .withEntityType(entityType)
        .withEntityId(updatedQuery.getId())
        .withEntityFullyQualifiedName(updatedQuery.getFullyQualifiedName())
        .withUserName(updatedBy)
        .withTimestamp(System.currentTimeMillis())
        .withCurrentVersion(updatedQuery.getVersion())
        .withPreviousVersion(updatedQuery.getVersion());
  }

  public class QueryUpdater extends EntityUpdater {
    public QueryUpdater(Query original, Query updated, Operation operation) {
      super(original, updated, operation);
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      compareAndUpdate(
          "users",
          () ->
              updateFromRelationships(
                  "users",
                  USER,
                  original.getUsers(),
                  updated.getUsers() == null ? new ArrayList<>() : updated.getUsers(),
                  Relationship.USES,
                  Entity.QUERY,
                  original.getId()));
      compareAndUpdate(
          "queryUsedIn",
          () -> {
            List<EntityReference> added = new ArrayList<>();
            List<EntityReference> deleted = new ArrayList<>();
            recordListChange(
                "queryUsedIn",
                original.getQueryUsedIn(),
                updated.getQueryUsedIn(),
                added,
                deleted,
                EntityUtil.entityReferenceMatch);
            storeQueryUsedIn(updated.getId(), added, deleted);
          });
      compareAndUpdate(
          "processedLineage",
          () ->
              recordChange(
                  "processedLineage",
                  original.getProcessedLineage(),
                  updated.getProcessedLineage()));
      compareAndUpdate(
          "usedBy", () -> recordChange("usedBy", original.getUsedBy(), updated.getUsedBy(), true));
      compareAndUpdate(
          "query",
          () -> {
            // Query is a required field. Cannot be removed.
            if (updated.getQuery() != null) {
              String originalChecksum = EntityUtil.hash(original.getQuery());
              String updatedChecksum = EntityUtil.hash(updated.getQuery());
              if (!originalChecksum.equals(updatedChecksum)) {
                updated.setChecksum(updatedChecksum);
                recordChange("query", original.getQuery(), updated.getQuery());
                recordChange("checksum", original.getChecksum(), updated.getChecksum());
              }
            }
          });
    }
  }

  @Override
  protected List<StoredParentReference<Query>> getStoredParentReferences() {
    return STORED_PARENT_REFERENCES;
  }
}

package org.openmetadata.service.jdbi3;

import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.getEntityFields;
import static org.openmetadata.service.search.EntityBuilderConstant.MAX_AGGREGATE_SIZE;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getAfterOffset;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getBeforeOffset;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getOffset;

import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityTimeSeriesInterface;
import org.openmetadata.schema.system.EntityError;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchResultListMapper;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.RestUtil;

@Getter
@Repository
@Slf4j
public abstract class EntityTimeSeriesRepository<T extends EntityTimeSeriesInterface> {
  protected final String collectionPath;
  protected final EntityTimeSeriesDAO timeSeriesDao;
  protected final SearchRepository searchRepository;
  protected final String entityType;
  protected final Class<T> entityClass;
  protected final CollectionDAO daoCollection;
  protected final Set<String> allowedFields;

  public EntityTimeSeriesRepository(
      String collectionPath,
      EntityTimeSeriesDAO timeSeriesDao,
      Class<T> entityClass,
      String entityType) {
    this.collectionPath = collectionPath;
    this.timeSeriesDao = timeSeriesDao;
    this.entityClass = entityClass;
    this.entityType = entityType;
    this.searchRepository = Entity.getSearchRepository();
    this.daoCollection = Entity.getCollectionDAO();
    this.allowedFields = getEntityFields(entityClass);
    Entity.registerEntity(entityClass, entityType, this);
  }

  /**
   * The search document field that marks a record deleted, or null when it carries none: its own
   * {@code deleted} when the schema has one. Read once at registration, from the constructor, so an
   * override returns a constant.
   */
  public String getSearchDeletedField() {
    return allowedFields.contains(Entity.FIELD_DELETED) ? Entity.FIELD_DELETED : null;
  }

  @Transaction
  public T createNewRecord(T recordEntity, String recordFQN) {
    return createNewRecord(recordEntity, null, recordFQN);
  }

  @Transaction
  public T createNewRecord(T recordEntity, String extension, String recordFQN) {
    recordEntity.setId(UUID.randomUUID());
    storeInternal(recordEntity, recordFQN, extension);
    storeRelationshipInternal(recordEntity);
    postCreate(recordEntity);
    return recordEntity;
  }

  @Transaction
  protected void storeInternal(T recordEntity, String recordFQN) {
    storeInternal(recordEntity, recordFQN, null);
  }

  @Transaction
  protected void storeInternal(T recordEntity, String recordFQN, String extension) {
    if (extension != null) {
      timeSeriesDao.insert(recordFQN, extension, entityType, JsonUtils.pojoToJson(recordEntity));
    } else {
      timeSeriesDao.insert(recordFQN, entityType, JsonUtils.pojoToJson(recordEntity));
    }
  }

  public final EntityUtil.Fields getFields(String fields) {
    if ("*".equals(fields)) {
      return new EntityUtil.Fields(allowedFields, String.join(",", allowedFields));
    }
    return new EntityUtil.Fields(allowedFields, fields);
  }

  protected void storeRelationshipInternal(T recordEntity) {
    storeRelationship(recordEntity);
  }

  protected void storeRelationship(T recordEntity) {
    // Nothing to do in the default implementation
  }

  protected void setInheritedFields(T recordEntity) {
    // Nothing to do in the default implementation
  }

  /**
   * Allow specific repositories to skip malformed/orphaned search results instead of failing the
   * entire listing.
   */
  protected boolean shouldSkipSearchResultOnInheritedFieldError(
      RuntimeException exception, T entity) {
    return false;
  }

  protected T setFieldsInternal(T recordEntity, EntityUtil.Fields fields) {
    setFields(recordEntity, fields);
    return recordEntity;
  }

  protected void setFields(T recordEntity, EntityUtil.Fields fields) {
    // Nothing to do in the default implementation
  }

  protected void clearFieldsInternal(T recordEntity, EntityUtil.Fields fields) {
    clearFields(recordEntity, fields);
  }

  protected void clearFields(T recordEntity, EntityUtil.Fields fields) {
    // Nothing to do in the default implementation
  }

  protected void setUpdatedFields(T updated, String user) {
    // Nothing to do in the default implementation
  }

  protected void validatePatchFields(T updated, T original) {
    // Nothing to do in the default implementation
  }

  @Transaction
  public final void addRelationship(
      UUID fromId,
      UUID toId,
      String fromEntity,
      String toEntity,
      Relationship relationship,
      String json,
      boolean bidirectional) {
    UUID from = fromId;
    UUID to = toId;
    if (bidirectional && fromId.compareTo(toId) > 0) {
      // For bidirectional relationship, instead of adding two row fromId -> toId and toId ->
      // fromId, just add one row where fromId is alphabetically less than toId
      from = toId;
      to = fromId;
    }
    daoCollection
        .relationshipDAO()
        .insert(from, to, fromEntity, toEntity, relationship.ordinal(), json);
  }

  protected void postCreate(T recordEntity) {
    searchRepository.createTimeSeriesEntity(JsonUtils.deepCopy(recordEntity, entityClass));
  }

  protected void postDelete(T recordEntity, boolean hardDelete) {
    searchRepository.deleteTimeSeriesEntityById(JsonUtils.deepCopy(recordEntity, entityClass));
  }

  protected void postUpdate(T updated) {
    searchRepository.updateTimeSeriesEntity(updated);
  }

  // Database Repository Methods
  // -------------------------
  public final List<CollectionDAO.EntityRelationshipRecord> findFromRecords(
      UUID toId, String toEntityType, Relationship relationship, String fromEntityType) {
    // When fromEntityType is null, all the relationships from any entity is returned
    return fromEntityType == null
        ? daoCollection.relationshipDAO().findFrom(toId, toEntityType, relationship.ordinal())
        : daoCollection
            .relationshipDAO()
            .findFrom(toId, toEntityType, relationship.ordinal(), fromEntityType);
  }

  protected EntityReference getFromEntityRef(
      UUID toId, Relationship relationship, String fromEntityType, boolean mustHaveRelationship) {
    List<CollectionDAO.EntityRelationshipRecord> records =
        findFromRecords(toId, entityType, relationship, fromEntityType);
    EntityRepository.ensureSingleRelationship(
        entityType, toId, records, relationship.value(), fromEntityType, mustHaveRelationship);
    return !records.isEmpty()
        ? Entity.getEntityReferenceById(records.get(0).getType(), records.get(0).getId(), ALL)
        : null;
  }

  public final ResultList<T> getResultList(
      List<T> entities,
      String beforeCursor,
      String afterCursor,
      int total,
      List<EntityError> errors) {
    if (errors == null) {
      return new ResultList<>(entities, beforeCursor, afterCursor, total);
    }
    return new ResultList<>(entities, errors, beforeCursor, afterCursor, total);
  }

  public final ResultList<T> getResultList(
      List<T> entities, String beforeCursor, String afterCursor, int total) {
    return getResultList(entities, beforeCursor, afterCursor, total, null);
  }

  /**
   * Forward paginate a list of entities ordered and paginated by timestamp
   *
   * @return ResultList
   */
  public ResultList<T> listWithOffset(
      String offset,
      ListFilter filter,
      int limitParam,
      Long startTs,
      Long endTs,
      boolean latest,
      boolean skipErrors) {
    // Mirror the data query's branching in listWithOffsetInternal: without a time range the
    // ranged count would evaluate `timestamp BETWEEN NULL AND NULL`, reporting total = 0 for a
    // non-empty listing and suppressing the after-cursor, and latest would count revisions
    // instead of the partitions its listing returns one row per.
    int total =
        (startTs != null && endTs != null)
            ? timeSeriesDao.listCount(filter, startTs, endTs, latest)
            : timeSeriesDao.listCount(filter, latest);
    return listWithOffsetInternal(
        offset, filter, limitParam, startTs, endTs, latest, skipErrors, total);
  }

  public ResultList<T> listWithOffset(
      String offset, ListFilter filter, int limitParam, boolean skipErrors) {
    int total = timeSeriesDao.listCount(filter);
    return listWithOffsetInternal(offset, filter, limitParam, null, null, false, skipErrors, total);
  }

  private ResultList<T> listWithOffsetInternal(
      String offset,
      ListFilter filter,
      int limitParam,
      Long startTs,
      Long endTs,
      boolean latest,
      boolean skipErrors,
      int total) {
    List<T> entityList = new ArrayList<>();
    List<EntityError> errors = null;

    int offsetInt = getOffset(offset);
    String afterOffset = getAfterOffset(offsetInt, limitParam, total);
    String beforeOffset = getBeforeOffset(offsetInt, limitParam);
    if (limitParam > 0) {
      List<String> jsons =
          (startTs != null && endTs != null)
              ? timeSeriesDao.listWithOffset(filter, limitParam, offsetInt, startTs, endTs, latest)
              : timeSeriesDao.listWithOffset(filter, limitParam, offsetInt, latest);
      Map<String, List<?>> entityListMap = getEntityList(jsons, skipErrors);
      entityList = (List<T>) entityListMap.get("entityList");
      if (skipErrors) {
        errors = (List<EntityError>) entityListMap.get("errors");
      }
      return getResultList(entityList, beforeOffset, afterOffset, total, errors);
    } else {
      return getResultList(entityList, null, null, total);
    }
  }

  public ResultList<T> list(
      String offset, Long startTs, Long endTs, int limitParam, ListFilter filter, boolean latest) {
    return listWithOffset(offset, filter, limitParam, startTs, endTs, latest, false);
  }

  public ResultList<T> listAfterKeyset(
      ListFilter filter,
      int limitParam,
      long afterTs,
      String afterFQNHash,
      int cachedTotal,
      boolean skipErrors) {
    List<EntityTimeSeriesDAO.TimeSeriesRow> rows =
        timeSeriesDao.listAfterKeyset(filter, limitParam + 1, afterTs, afterFQNHash);
    return buildKeysetResultList(rows, limitParam, cachedTotal, skipErrors);
  }

  public ResultList<T> listAfterKeyset(
      ListFilter filter,
      int limitParam,
      Long startTs,
      Long endTs,
      long afterTs,
      String afterFQNHash,
      int cachedTotal,
      boolean skipErrors) {
    if (startTs != null && endTs != null) {
      return listAfterKeysetWithRange(
          filter, limitParam, startTs, endTs, afterTs, afterFQNHash, cachedTotal, skipErrors);
    }
    return listAfterKeyset(filter, limitParam, afterTs, afterFQNHash, cachedTotal, skipErrors);
  }

  public ResultList<T> listAfterKeysetWithRange(
      ListFilter filter,
      int limitParam,
      long startTs,
      long endTs,
      long afterTs,
      String afterFQNHash,
      int cachedTotal,
      boolean skipErrors) {
    List<EntityTimeSeriesDAO.TimeSeriesRow> rows =
        timeSeriesDao.listAfterKeysetWithRange(
            filter, limitParam + 1, startTs, endTs, afterTs, afterFQNHash);
    return buildKeysetResultList(rows, limitParam, cachedTotal, skipErrors);
  }

  @SuppressWarnings("unchecked")
  private ResultList<T> buildKeysetResultList(
      List<EntityTimeSeriesDAO.TimeSeriesRow> rows,
      int limitParam,
      int cachedTotal,
      boolean skipErrors) {
    if (limitParam <= 0 || rows.isEmpty()) {
      return getResultList(new ArrayList<>(), null, null, cachedTotal);
    }

    EntityTimeSeriesDAO.KeysetPage page = EntityTimeSeriesDAO.KeysetPage.from(rows, limitParam);
    Map<String, List<?>> entityListMap = getEntityList(page.jsons(), skipErrors);
    List<T> entityList = (List<T>) entityListMap.get("entityList");
    List<EntityError> errors = new ArrayList<>();
    if (skipErrors) {
      errors = (List<EntityError>) entityListMap.get("errors");
    }

    if (!errors.isEmpty()) {
      return getResultList(entityList, null, page.afterCursor(), cachedTotal, errors);
    }
    return getResultList(entityList, null, page.afterCursor(), cachedTotal);
  }

  public String getCursorAtOffset(ListFilter filter, int offset) {
    EntityTimeSeriesDAO.TimeSeriesRow row = timeSeriesDao.getCursorAtOffset(filter, offset);
    if (row == null) {
      return null;
    }
    return RestUtil.encodeCursor(
        EntityTimeSeriesDAO.TimeSeriesCursor.format(row.timestamp(), row.entityFQNHash()));
  }

  public T getLatestRecord(String recordFQN) {
    String jsonRecord = timeSeriesDao.getLatestRecord(recordFQN);
    if (jsonRecord == null) {
      return null;
    }
    T entityRecord = JsonUtils.readValue(jsonRecord, entityClass);
    setInheritedFields(entityRecord);
    return entityRecord;
  }

  public T getLatestRecord(String recordFQN, String extension) {
    String jsonRecord = timeSeriesDao.getLatestExtension(recordFQN, extension);
    if (jsonRecord == null) {
      return null;
    }
    T entityRecord = JsonUtils.readValue(jsonRecord, entityClass);
    setInheritedFields(entityRecord);
    return entityRecord;
  }

  /**
   * {@link #getById} answers a missing row with {@code null}, which a resource that has to
   * dereference the record — to authorize against the entity it belongs to, say — turns into a
   * NullPointerException and a 500. Callers that want the read to fail rather than degrade should
   * use this instead, so the miss surfaces as a 404.
   */
  public T getByIdOrNotFound(UUID id) {
    T entityRecord = getById(id);
    if (entityRecord == null) {
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(entityType, id));
    }
    return entityRecord;
  }

  public T getById(UUID id) {
    String jsonRecord = timeSeriesDao.getById(id);
    if (jsonRecord == null) {
      return null;
    }
    T entityRecord = JsonUtils.readValue(jsonRecord, entityClass);
    setInheritedFields(entityRecord);
    return entityRecord;
  }

  public boolean existsById(UUID id) {
    return timeSeriesDao.existsById(id);
  }

  @Transaction
  public void deleteById(UUID id, boolean hardDelete) {
    // time series entities by definition cannot be soft deleted
    if (hardDelete) {
      String jsonRecord = timeSeriesDao.getById(id);
      T entityRecord = JsonUtils.readValue(jsonRecord, entityClass);
      if (entityRecord != null) {
        daoCollection.relationshipDAO().deleteAll(id, entityType);
        timeSeriesDao.deleteById(id);
        postDelete(entityRecord, hardDelete);
      }
    }
  }

  private Map<String, List<?>> getEntityList(List<String> jsons, boolean skipErrors) {
    List<T> entityList = new ArrayList<>();
    List<EntityError> errors = new ArrayList<>();

    Map<String, List<?>> resultList = new HashMap<>();

    for (String json : jsons) {
      try {
        T recordEntity = JsonUtils.readValue(json, entityClass);
        setInheritedFields(recordEntity);
        entityList.add(recordEntity);
      } catch (Exception e) {
        if (!skipErrors) {
          throw e;
        }
        errors.add(new EntityError().withMessage(e.getMessage()));
      }
    }
    resultList.put("entityList", entityList);
    resultList.put("errors", errors);
    return resultList;
  }

  public RestUtil.PatchResponse<T> patch(UUID id, JsonPatch patch, String user) {
    String originalJson = timeSeriesDao.getById(id);
    if (originalJson == null) {
      throw new EntityNotFoundException(String.format("Entity with id %s not found", id));
    }
    T original = JsonUtils.readValue(originalJson, entityClass);
    T updated = JsonUtils.applyPatch(original, patch, entityClass);

    setUpdatedFields(updated, user);
    validatePatchFields(updated, original);

    timeSeriesDao.update(JsonUtils.pojoToJson(updated), id);
    postUpdate(updated);
    return new RestUtil.PatchResponse<>(Response.Status.OK, updated, ENTITY_UPDATED);
  }

  // Search Repository Methods
  // -------------------------
  public ResultList<T> listFromSearchWithOffset(
      EntityUtil.Fields fields,
      SearchListFilter searchListFilter,
      int limit,
      int offset,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString)
      throws IOException {
    return listFromSearchWithOffset(
        fields, searchListFilter, limit, offset, searchSortFilter, q, queryString, null);
  }

  /**
   * Same as {@link #listFromSearchWithOffset(EntityUtil.Fields, SearchListFilter, int, int,
   * SearchSortFilter, String, String)} but evaluates the caller's policies against the search query,
   * so a listing cannot return time series documents the caller may not read. Domain conditions such
   * as {@code hasDomain()} can only be enforced here: {@code RuleEvaluator#hasDomain} short-circuits
   * to {@code true} for list operations because no single resource is in scope, and relies on this
   * search-side filtering instead. Passing a {@code null} subject keeps the unfiltered behaviour.
   */
  public ResultList<T> listFromSearchWithOffset(
      EntityUtil.Fields fields,
      SearchListFilter searchListFilter,
      int limit,
      int offset,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SubjectContext subjectContext)
      throws IOException {
    List<T> entityList = new ArrayList<>();
    long total;

    setIncludeSearchFields(searchListFilter);
    setExcludeSearchFields(searchListFilter);
    if (limit > 0) {
      SearchResultListMapper results =
          searchPage(
              searchListFilter, limit, offset, searchSortFilter, q, queryString, subjectContext);
      total = results.getTotal();
      for (Map<String, Object> json : results.getResults()) {
        T entity = setFieldsInternal(readTimeSeriesSource(json), fields);
        try {
          setInheritedFields(entity);
        } catch (RuntimeException e) {
          if (shouldSkipSearchResultOnInheritedFieldError(e, entity)) {
            LOG.warn(
                "Skipping orphaned {} search result {} while hydrating inherited fields: {}",
                entityType,
                entity != null ? entity.getId() : null,
                e.getMessage());
            continue;
          }
          throw e;
        }
        clearFieldsInternal(entity, fields);
        entityList.add(entity);
      }
      return new ResultList<>(entityList, offset, limit, (int) total);
    } else {
      SearchResultListMapper results =
          searchPage(
              searchListFilter, limit, offset, searchSortFilter, q, queryString, subjectContext);
      total = results.getTotal();
      return new ResultList<>(entityList, null, limit, (int) total);
    }
  }

  /**
   * A {@code null} subject is the unfiltered listing documented on {@link
   * #listFromSearchWithOffset(EntityUtil.Fields, SearchListFilter, int, int, SearchSortFilter,
   * String, String, SubjectContext)}. It takes the system-scoped search, since a user scope
   * refuses a missing subject.
   */
  private SearchResultListMapper searchPage(
      SearchListFilter searchListFilter,
      int limit,
      int offset,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SubjectContext subjectContext)
      throws IOException {
    return subjectContext == null
        ? searchRepository.listWithOffset(
            searchListFilter, limit, offset, entityType, searchSortFilter, q, queryString)
        : searchRepository.listWithOffset(
            searchListFilter,
            limit,
            offset,
            entityType,
            searchSortFilter,
            q,
            queryString,
            subjectContext);
  }

  @SuppressWarnings("unchecked")
  public ResultList<T> listLatestFromSearch(
      EntityUtil.Fields fields,
      SearchListFilter contentFilter,
      String groupBy,
      String q,
      Integer limit,
      Integer offset,
      String sortField,
      String sortType)
      throws IOException {
    return listLatestFromSearch(
        fields, contentFilter, groupBy, q, limit, offset, sortField, sortType, null);
  }

  /**
   * Subject-aware variant of {@link #listLatestFromSearch(EntityUtil.Fields, SearchListFilter,
   * String, String, Integer, Integer, String, String)}. The aggregation that picks the latest
   * document per group must be filtered by the caller's policies too, otherwise {@code latest=true}
   * bypasses the filtering applied to the plain listing.
   */
  public ResultList<T> listLatestFromSearch(
      EntityUtil.Fields fields,
      SearchListFilter contentFilter,
      String groupBy,
      String q,
      Integer limit,
      Integer offset,
      String sortField,
      String sortType,
      SubjectContext subjectContext)
      throws IOException {
    return listLatestWithCompleteness(
            fields, contentFilter, groupBy, q, limit, offset, sortField, sortType, subjectContext)
        .results();
  }

  /** The latest record of each group, and whether some groups had to be left out. */
  public record LatestResults<T>(ResultList<T> results, boolean truncated) {}

  /**
   * Same listing as {@link #listLatestFromSearch(EntityUtil.Fields, SearchListFilter, String,
   * String, Integer, Integer, String, String, SubjectContext)}, for callers that must know whether
   * it is complete.
   */
  @SuppressWarnings("unchecked")
  public LatestResults<T> listLatestWithCompleteness(
      EntityUtil.Fields fields,
      SearchListFilter contentFilter,
      String groupBy,
      String q,
      Integer limit,
      Integer offset,
      String sortField,
      String sortType,
      SubjectContext subjectContext)
      throws IOException {
    List<T> entityList = new ArrayList<>();
    SearchListFilter searchListFilter =
        groupScopeFilter(contentFilter, getGroupInvariantParams(groupBy));
    setIncludeSearchFields(searchListFilter);
    setExcludeSearchFields(searchListFilter);
    String aggregationPath = "$.sterms#byTerms.buckets";
    SearchAggregation searchAggregation =
        buildComplexAggregation(groupBy, contentFilter, limit, offset, sortField, sortType);
    JsonObject jsonObjResults =
        subjectContext == null
            ? searchRepository.aggregate(q, entityType, searchAggregation, searchListFilter)
            : searchRepository.aggregate(
                q, entityType, searchAggregation, searchListFilter, subjectContext);

    Optional<List> jsonObjects =
        JsonUtils.readJsonAtPath(jsonObjResults.toString(), aggregationPath, List.class);
    jsonObjects.ifPresent(
        jsonObjectList -> {
          for (Map<String, Object> json : (List<Map<String, Object>>) jsonObjectList) {
            String bucketAggregationPath = "top_hits#latest.hits.hits";
            Optional<List> hits =
                JsonUtils.readJsonAtPath(
                    JsonUtils.pojoToJson(json), bucketAggregationPath, List.class);
            hits.ifPresent(
                hitList -> {
                  for (Map<String, Object> hit : (List<Map<String, Object>>) hitList) {
                    Map<String, Object> source = extractAndFilterSource(hit);
                    T entity = setFieldsInternal(readTimeSeriesSource(source), fields);
                    if (entity != null) {
                      try {
                        setInheritedFields(entity);
                      } catch (RuntimeException e) {
                        if (shouldSkipSearchResultOnInheritedFieldError(e, entity)) {
                          LOG.warn(
                              "Skipping orphaned {} search result {} while hydrating inherited fields: {}",
                              entityType,
                              entity.getId(),
                              e.getMessage());
                          continue;
                        }
                        throw e;
                      }
                      clearFieldsInternal(entity, fields);
                      entityList.add(entity);
                    }
                  }
                });
          }
        });

    int totalCount = entityList.size();
    if (limit != null && limit > 0) {
      try {
        String statsBucketPath = "$.stats_bucket#total_bucket_count.count";
        Optional<Integer> statsBucketCount =
            JsonUtils.readJsonAtPath(jsonObjResults.toString(), statsBucketPath, Integer.class);
        if (statsBucketCount.isPresent()) {
          totalCount = statsBucketCount.get();
        }
      } catch (Exception e) {
        LOG.warn("Failed to extract stats_bucket total count, falling back to page size", e);
      }
    }

    boolean truncated = isTruncated(jsonObjResults);
    if (truncated) {
      LOG.warn(
          "Latest {} listing grouped by {} exceeded {} groups; the result is incomplete",
          entityType,
          groupBy,
          MAX_AGGREGATE_SIZE);
    }
    return new LatestResults<>(new ResultList<>(entityList, offset, limit, totalCount), truncated);
  }

  /**
   * Query params whose value is the same for every record of a group when grouping by {@code
   * groupBy}. Filtering on them before grouping only removes whole groups, so it cannot change
   * which record is the latest of a group that stays; it just stops unrelated groups from taking
   * up buckets. Params that can differ between records of a group (status, time range, suite
   * membership) must stay out: they are applied to each group's latest record instead.
   */
  protected Set<String> getGroupInvariantParams(String groupBy) {
    return Set.of();
  }

  static SearchListFilter groupScopeFilter(
      SearchListFilter contentFilter, Set<String> invariantParams) {
    // Whether a record's parent is deleted is shared by every record of a group, so the scope
    // carries the caller's include rather than defaulting to non-deleted.
    SearchListFilter scope = new SearchListFilter(contentFilter.getInclude());
    for (String param : invariantParams) {
      String value = contentFilter.getQueryParam(param);
      if (value != null) {
        scope.addQueryParam(param, value);
      }
    }
    return scope;
  }

  /** Whether the group-by aggregation left groups out because it hit its bucket limit. */
  static boolean isTruncated(JsonObject aggregations) {
    return Stream.of("sterms#byTerms", "sterms#byTermsCount")
        .map(aggregations::getJsonObject)
        .filter(Objects::nonNull)
        .map(terms -> terms.getJsonNumber("sum_other_doc_count"))
        .anyMatch(otherDocs -> otherDocs != null && otherDocs.longValue() > 0);
  }

  private SearchAggregation buildComplexAggregation(
      String groupBy,
      SearchListFilter contentFilter,
      Integer limit,
      Integer offset,
      String sortField,
      String sortType) {
    String contentFilters = contentFilter.getFilterQuery(entityType);

    List<SearchAggregationNode> nodes =
        buildAggregationNodes(
            groupBy,
            contentFilters,
            limit,
            offset,
            sortField,
            sortType,
            MAX_AGGREGATE_SIZE,
            getIncludeSearchFields());
    SearchAggregationNode root = new SearchAggregationNode("root", "root", null);
    nodes.forEach(root::addChild);
    return SearchAggregation.fromTree(root);
  }

  static List<SearchAggregationNode> buildAggregationNodes(
      String groupBy,
      String contentFilters,
      Integer limit,
      Integer offset,
      String sortField,
      String sortType,
      int maxAggSize) {
    return buildAggregationNodes(
        groupBy, contentFilters, limit, offset, sortField, sortType, maxAggSize, List.of());
  }

  static List<SearchAggregationNode> buildAggregationNodes(
      String groupBy,
      String contentFilters,
      Integer limit,
      Integer offset,
      String sortField,
      String sortType,
      int maxAggSize,
      List<String> sourceFields) {
    List<SearchAggregationNode> rootNodes = new ArrayList<>();

    // Every group the filters can reach must get a bucket: the content filters are applied inside
    // each bucket, so a group left out here is silently missing from the result, with or without
    // pagination.
    SearchAggregationNode termsAgg = SearchAggregation.terms("byTerms", groupBy, maxAggSize);

    // top_hits fetches the latest document per group — the actual entity we return to the caller.
    termsAgg.addChild(
        sourceFields.isEmpty()
            ? SearchAggregation.topHits("latest", 1, "timestamp", "desc")
            : SearchAggregation.topHits("latest", 1, "timestamp", "desc", sourceFields));
    // max_timestamp is the reference value for bucket_selector to compare against.
    termsAgg.addChild(SearchAggregation.max("max_timestamp", "timestamp"));

    // Re-apply content filters inside the bucket to find the latest document that also matches.
    // This lets bucket_selector decide whether the group's latest doc satisfies the filters.
    SearchAggregationNode filterAgg =
        SearchAggregation.filter("with_content_filters", contentFilters);
    filterAgg.addChild(SearchAggregation.max("max_matching_timestamp", "timestamp"));
    filterAgg.addChild(SearchAggregation.valueCount("count", "timestamp"));
    termsAgg.addChild(filterAgg);

    // Discard groups where the latest document does not match the content filters.
    // The check "latest_timestamp == matching_timestamp" means the most recent doc passed the
    // filter.
    termsAgg.addChild(
        SearchAggregation.bucketSelector(
            "filter_groups",
            "if (params.matching_count == 0) return false; return params.latest_timestamp == params.matching_timestamp;",
            "latest_timestamp,matching_count,matching_timestamp",
            "max_timestamp,with_content_filters>count,with_content_filters>max_matching_timestamp"));

    if (limit != null && limit > 0) {
      // Slice the surviving buckets into pages. Must run after bucket_selector.
      Integer effectiveLimit = Math.min(limit, maxAggSize);
      Integer effectiveOffset = offset != null ? offset : 0;
      String aggSortField = mapSortFieldToAggregationField(sortField);
      String aggSortOrder = sortType != null ? sortType.toLowerCase() : "desc";
      termsAgg.addChild(
          SearchAggregation.bucketSort(
              "pagination", effectiveLimit, effectiveOffset, aggSortField, aggSortOrder));
    }

    rootNodes.add(termsAgg);

    if (limit != null && limit > 0) {
      // byTermsCount is a sibling of byTerms with identical filters but no top_hits and no
      // bucket_sort. Its sole purpose is to count all post-filter groups so stats_bucket can
      // compute an exact total — bypassing the pagination slice applied to byTerms.
      SearchAggregationNode termsCountAgg =
          SearchAggregation.terms("byTermsCount", groupBy, maxAggSize);
      termsCountAgg.addChild(SearchAggregation.max("max_timestamp", "timestamp"));

      SearchAggregationNode countFilterAgg =
          SearchAggregation.filter("with_content_filters", contentFilters);
      countFilterAgg.addChild(SearchAggregation.max("max_matching_timestamp", "timestamp"));
      countFilterAgg.addChild(SearchAggregation.valueCount("count", "timestamp"));
      termsCountAgg.addChild(countFilterAgg);

      termsCountAgg.addChild(
          SearchAggregation.bucketSelector(
              "filter_groups",
              "if (params.matching_count == 0) return false; return params.latest_timestamp == params.matching_timestamp;",
              "latest_timestamp,matching_count,matching_timestamp",
              "max_timestamp,with_content_filters>count,with_content_filters>max_matching_timestamp"));

      rootNodes.add(termsCountAgg);
      // stats_bucket counts how many buckets survived in byTermsCount, giving an exact total
      // that reflects filters but not the pagination window.
      rootNodes.add(
          SearchAggregation.statsBucket("total_bucket_count", "byTermsCount>max_timestamp"));
    }

    return rootNodes;
  }

  static String mapSortFieldToAggregationField(String sortField) {
    if (sortField == null) {
      return "max_timestamp";
    }
    return switch (sortField.toLowerCase()) {
      case "updatedat", "timestamp", "createdat" -> "max_timestamp";
      case "_key" -> "_key";
      default -> "max_timestamp";
    };
  }

  public T latestFromSearch(EntityUtil.Fields fields, SearchListFilter searchListFilter, String q)
      throws IOException {
    setIncludeSearchFields(searchListFilter);
    setExcludeSearchFields(searchListFilter);
    SearchSortFilter searchSortFilter = new SearchSortFilter("timestamp", "desc", null, null);
    SearchResultListMapper results =
        searchRepository.listWithOffset(searchListFilter, 1, 0, entityType, searchSortFilter, q);
    for (Map<String, Object> json : results.getResults()) {
      T entity = setFieldsInternal(readTimeSeriesSource(json), fields);
      setInheritedFields(entity);
      clearFieldsInternal(entity, fields);
      return entity;
    }
    return null;
  }

  protected void setIncludeSearchFields(SearchListFilter searchListFilter) {
    // Nothing to do in the default implementation
  }

  /**
   * Deserializes a search hit source into the time-series entity type. Strict by default so any
   * genuine schema drift fails loudly. Targeted scrub of the legacy {@code deleted} field — the
   * one known-pollution field stamped onto time-series docs by the soft-delete script before
   * the Phase 1 fix — keeps that specific case from breaking reads, without the blanket
   * unknown-field tolerance that {@link JsonUtils#readOrConvertValueLenient} would impose.
   * Once a recreate-style reindex has cleaned the index, the scrub is a no-op.
   */
  @SuppressWarnings("unchecked")
  private T readTimeSeriesSource(Object source) {
    if (source instanceof Map<?, ?> mapSource && mapSource.containsKey(Entity.FIELD_DELETED)) {
      Map<String, Object> scrubbed = new HashMap<>((Map<String, Object>) mapSource);
      scrubbed.remove(Entity.FIELD_DELETED);
      return JsonUtils.readOrConvertValue(scrubbed, entityClass);
    }
    return JsonUtils.readOrConvertValue(source, entityClass);
  }

  protected void setExcludeSearchFields(SearchListFilter searchListFilter) {
    // Nothing to do in the default implementation
  }

  protected List<String> getIncludeSearchFields() {
    return new ArrayList<>();
  }

  protected List<String> getExcludeSearchFields() {
    return new ArrayList<>();
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> extractAndFilterSource(Map<String, Object> hit) {
    List<String> includeSearchFields = getIncludeSearchFields();
    List<String> excludeSearchFields = getExcludeSearchFields();

    Map<String, Object> source = (Map<String, Object>) hit.get("_source");
    if (source == null) {
      return new HashMap<>();
    }

    if (CommonUtil.nullOrEmpty(includeSearchFields)
        && CommonUtil.nullOrEmpty(excludeSearchFields)) {
      return source;
    }

    Map<String, Object> filteredSource = new HashMap<>();
    for (Map.Entry<String, Object> entry : source.entrySet()) {
      String fieldName = entry.getKey();
      if (shouldIncludeField(fieldName, includeSearchFields, excludeSearchFields)) {
        filteredSource.put(fieldName, entry.getValue());
      }
    }

    return filteredSource;
  }

  private boolean shouldIncludeField(
      String fieldName, List<String> includeFields, List<String> excludeFields) {
    if (!CommonUtil.nullOrEmpty(includeFields)) {
      return includeFields.contains(fieldName);
    }
    if (!CommonUtil.nullOrEmpty(excludeFields)) {
      return !excludeFields.contains(fieldName);
    }
    return true;
  }
}

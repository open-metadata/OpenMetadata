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

import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.Entity.populateEntityFieldTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsGracefully;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.databases.DatabaseUtil;
import org.openmetadata.service.resources.datamodels.DashboardDataModelResource;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RefreshScheduleValidator;

@Slf4j
public class DashboardDataModelRepository extends EntityRepository<DashboardDataModel> {
  private final TableMetadataLoader columnExtensions;
  private static final Set<String> CHANGE_SUMMARY_FIELDS = Set.of("columns.description");
  private static final String FIELD_REFRESH_SCHEDULES = "refreshSchedules";
  // A column's reference values live outside the row JSON, so a PATCH or PUT baseline needs the
  // columns loaded to carry them, as it does for a table.
  public static final String PATCH_FIELDS = "columns";
  public static final String UPDATE_FIELDS = "columns";

  public DashboardDataModelRepository() {
    super(
        DashboardDataModelResource.COLLECTION_PATH,
        Entity.DASHBOARD_DATA_MODEL,
        DashboardDataModel.class,
        Entity.getCollectionDAO().dashboardDataModelDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS,
        CHANGE_SUMMARY_FIELDS);
    supportsSearch = true;
    // Covered by the parent service delete cascade: search docs by service.id
    // (SearchRepository.deleteOrUpdateChildren) and field_relationship / tag_usage by
    // the root cleanup() FQN prefix. See EntityRepository#descendantsCoveredByAncestorCascade.
    descendantsCoveredByAncestorCascade = true;

    // Register bulk field fetchers for efficient database operations
    fieldFetchers.put(FIELD_TAGS, this::fetchAndSetColumnTags);
    // The loader's column-extension read is keyed by column FQN hash, not by entity type, so it
    // serves data model columns exactly as it does table columns.
    columnExtensions =
        new TableMetadataLoader(
            () -> daoCollection.entityExtensionDAO(),
            this::customPropertyReferences,
            Entity.DASHBOARD_DATA_MODEL);
  }

  /** A data model's FQN puts "model" after its service's: the FQN of a chart named "model". */
  @Override
  protected boolean nestsUnderUnrelatedFqns() {
    return true;
  }

  /** A data model is a descendant of the dashboard service whose FQN it extends. */
  @Override
  protected String fqnParentType() {
    return Entity.DASHBOARD_SERVICE;
  }

  @Override
  public void setFullyQualifiedName(DashboardDataModel dashboardDataModel) {
    // Use getFullyQualifiedName() instead of getName() to properly handle service names with dots
    // Service FQN is already properly quoted (e.g., "service.with.dots" for names containing dots)
    String serviceFqn = dashboardDataModel.getService().getFullyQualifiedName();
    dashboardDataModel.setFullyQualifiedName(
        FullyQualifiedName.add(serviceFqn + ".model", dashboardDataModel.getName()));
    ColumnUtil.setColumnFQN(
        dashboardDataModel.getFullyQualifiedName(), dashboardDataModel.getColumns());
  }

  @Override
  public void prepare(DashboardDataModel dashboardDataModel, boolean update) {
    var dashboardService =
        (DashboardService) getCachedParentOrLoad(dashboardDataModel.getService(), "", Include.ALL);
    dashboardDataModel.setService(dashboardService.getEntityReference());
    dashboardDataModel.setServiceType(dashboardService.getServiceType());
    RefreshScheduleValidator.validate(dashboardDataModel.getRefreshSchedules());
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("service");
  }

  @Override
  public void storeEntity(DashboardDataModel dashboardDataModel, boolean update) {
    store(dashboardDataModel, update);
  }

  @Override
  public void storeEntities(List<DashboardDataModel> entities) {
    storeMany(entities);
  }

  @Override
  protected List<Column> getColumnsForExtensionPersistence(DashboardDataModel entity) {
    return entity.getColumns();
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<DashboardDataModel> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(DashboardDataModel::getId).toList();
    deleteToMany(ids, entityType, Relationship.CONTAINS, null);
  }

  @Override
  @SneakyThrows
  public void storeRelationships(DashboardDataModel dashboardDataModel) {
    addServiceRelationship(dashboardDataModel, dashboardDataModel.getService());
  }

  @Override
  protected void storeEntitySpecificRelationshipsForMany(List<DashboardDataModel> entities) {
    List<CollectionDAO.EntityRelationshipObject> relationships = new ArrayList<>();
    for (DashboardDataModel dataModel : entities) {
      EntityReference service = dataModel.getService();
      if (service == null || service.getId() == null) {
        continue;
      }
      relationships.add(
          newRelationship(
              service.getId(),
              dataModel.getId(),
              service.getType(),
              entityType,
              Relationship.CONTAINS));
    }
    bulkInsertRelationships(relationships);
  }

  @Override
  public void setFields(
      DashboardDataModel dashboardDataModel, Fields fields, RelationIncludes relationIncludes) {
    setDefaultFields(dashboardDataModel);
    populateEntityFieldTags(
        entityType,
        dashboardDataModel.getColumns(),
        dashboardDataModel.getFullyQualifiedName(),
        fields.contains(FIELD_TAGS));
    if (fields.contains("columns") && fields.contains("extension")) {
      columnExtensions.loadColumnExtensions(
          dashboardDataModel.getId(), dashboardDataModel.getColumns());
    } else if (fields.contains("columns")) {
      applyColumnReferences(List.of(dashboardDataModel), DashboardDataModel::getColumns, false);
    }
  }

  private void setDefaultFields(DashboardDataModel dashboardDataModel) {
    EntityReference service = getContainer(dashboardDataModel.getId());
    dashboardDataModel.withService(service);
  }

  // Individual field fetchers registered in constructor
  private void fetchAndSetColumnTags(List<DashboardDataModel> dataModels, Fields fields) {
    if (!fields.contains(FIELD_TAGS) || dataModels == null || dataModels.isEmpty()) {
      return;
    }

    // First, fetch entity-level tags (important for search indexing)
    List<String> entityFQNs =
        dataModels.stream().map(DashboardDataModel::getFullyQualifiedName).toList();
    Map<String, List<TagLabel>> tagsMap = batchFetchTags(entityFQNs);
    for (DashboardDataModel dataModel : dataModels) {
      dataModel.setTags(
          addDerivedTagsGracefully(
              tagsMap.getOrDefault(dataModel.getFullyQualifiedName(), Collections.emptyList())));
    }

    // Then, if columns field is requested, also fetch column-level tags
    if (fields.contains("columns")) {
      // Use bulk tag fetching to avoid N+1 queries
      bulkPopulateEntityFieldTags(dataModels, DashboardDataModel::getColumns);
      inheritEntityTermsOnFields(dataModels, DashboardDataModel::getColumns, tagsMap);
    }
  }

  @Override
  public void clearFields(DashboardDataModel dashboardDataModel, Fields fields) {}

  @Override
  public void setFieldsInBulk(Fields fields, List<DashboardDataModel> dataModels) {
    if (dataModels.isEmpty()) {
      return;
    }

    // Set default fields (service) for all data models
    for (DashboardDataModel dataModel : dataModels) {
      setDefaultFields(dataModel);
    }

    fetchAndSetFields(dataModels, fields);
    setInheritedFields(dataModels, fields);
    if (fields.contains("columns")) {
      applyColumnReferences(
          dataModels, DashboardDataModel::getColumns, fields.contains("extension"));
    }

    // Bulk fetch tags for columns if needed
    fetchAndSetColumnTags(dataModels, fields);
  }

  @Override
  public void restorePatchAttributes(DashboardDataModel original, DashboardDataModel updated) {
    // Patch can't make changes to following fields. Ignore the changes
    super.restorePatchAttributes(original, updated);
    updated.withService(original.getService());
  }

  @Override
  public void applyTags(DashboardDataModel dashboardDataModel) {
    // Add table level tags by adding tag to table relationship
    super.applyTags(dashboardDataModel);
    applyColumnTags(dashboardDataModel.getColumns());
  }

  @Override
  protected EntityReference getParentReference(DashboardDataModel entity) {
    return entity.getService();
  }

  @Override
  public EntityInterface<?> getParentEntity(DashboardDataModel entity, String fields) {
    if (entity.getService() == null) {
      return null;
    }
    return Entity.getEntity(entity.getService(), fields, ALL);
  }

  @Override
  public EntityRepository<DashboardDataModel>.EntityUpdater getUpdater(
      DashboardDataModel original,
      DashboardDataModel updated,
      Operation operation,
      ChangeSource changeSource) {
    return new DataModelUpdater(original, updated, operation, changeSource);
  }

  @Override
  public void validateTags(DashboardDataModel entity) {
    super.validateTags(entity);
    validateColumnTags(entity.getColumns());
  }

  @Override
  public List<TagLabel> getAllTags(EntityInterface<?> entity) {
    List<TagLabel> allTags = new ArrayList<>();
    DashboardDataModel dashboardDataModel = (DashboardDataModel) entity;
    EntityUtil.mergeTags(allTags, dashboardDataModel.getTags());
    EntityUtil.mergeColumnTags(allTags, dashboardDataModel.getColumns());
    return allTags;
  }

  @Override
  public Fields getPolicyTagFields() {
    return getOnlySupportedFields("tags,columns");
  }

  public class DataModelUpdater extends ColumnEntityUpdater {

    public DataModelUpdater(
        DashboardDataModel original,
        DashboardDataModel updated,
        Operation operation,
        ChangeSource changeSource) {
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
          "columns",
          () -> {
            DatabaseUtil.validateColumns(original.getColumns());
            updateColumns(
                "columns", original.getColumns(), updated.getColumns(), EntityUtil.columnMatch);
          });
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
      compareAndUpdate("sql", () -> recordChange("sql", original.getSql(), updated.getSql()));
      compareAndUpdate(FIELD_REFRESH_SCHEDULES, this::updateRefreshSchedules);
    }

    /**
     * A connector omits the schedules when it could not read them, so a PUT without them keeps the
     * stored ones; a list that is sent replaces them whole.
     * ADR:2026-12-21-data-models-carry-source-refresh-schedules
     */
    private void updateRefreshSchedules() {
      if (operation.isPut() && updated.getRefreshSchedules() == null) {
        updated.setRefreshSchedules(original.getRefreshSchedules());
      }
      recordChange(
          FIELD_REFRESH_SCHEDULES,
          original.getRefreshSchedules(),
          updated.getRefreshSchedules(),
          true);
    }
  }

  public ResultList<Column> getDataModelColumns(
      UUID dataModelId,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      ChildFieldPageReader.ChildSort sort) {
    DashboardDataModel dataModel = find(dataModelId, include);
    return getDataModelColumnsInternal(dataModel, limit, offset, fieldsParam, include, sort);
  }

  public ResultList<Column> getDataModelColumnsByFQN(
      String fqn,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      ChildFieldPageReader.ChildSort sort) {
    DashboardDataModel dataModel = findByName(fqn, include);
    return getDataModelColumnsInternal(dataModel, limit, offset, fieldsParam, include, sort);
  }

  private ResultList<Column> getDataModelColumnsInternal(
      DashboardDataModel dataModel,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      ChildFieldPageReader.ChildSort sort) {
    // For paginated column access, we need to load the data model with columns
    // but we'll optimize the field loading to only process what we need
    DashboardDataModel fullDataModel =
        get(null, dataModel.getId(), getFields(Set.of("columns")), include, false);

    // A null sortBy keeps the stored column order, which is this endpoint's default and differs
    // from the table endpoint's name-ascending default.
    ResultList<FieldInterface> page =
        new ChildFieldPageReader(this, ChildFieldResolver.specFor(Entity.DASHBOARD_DATA_MODEL))
            .read(
                fullDataModel,
                limit,
                offset,
                fieldsParam,
                sort.sortBy(),
                sort.sortOrder(),
                (parent, columns, requestedFields) ->
                    addColumnExtensions(dataModel, columns, requestedFields));

    ResultList<Column> result = new ResultList<>();
    result.setData(page.getData().stream().map(Column.class::cast).toList());
    result.setPaging(page.getPaging());
    return result;
  }

  private List<FieldInterface> addColumnExtensions(
      DashboardDataModel dataModel, List<FieldInterface> page, String fieldsParam) {
    if (fieldsParam != null && fieldsParam.contains("extension")) {
      // The page holds Columns typed as FieldInterface, and the loader sets the extension on
      // the elements, so the mapped list reaches the same objects.
      columnExtensions.loadColumnExtensions(
          dataModel.getId(), page.stream().map(Column.class::cast).toList());
    } else {
      columnExtensions.stripColumnReferences(page.stream().map(Column.class::cast).toList());
    }
    return page;
  }

  public Column enrichSingleColumnFields(
      DashboardDataModel dataModel, Column column, String fieldsParam) {
    if (fieldsParam == null) {
      return column;
    }
    List<Column> singleton = new ArrayList<>(List.of(column));
    if (fieldsParam.contains("tags")) {
      populateEntityFieldTags(entityType, singleton, dataModel.getFullyQualifiedName(), true);
    }
    if (fieldsParam.contains("extension")) {
      columnExtensions.loadColumnExtensions(dataModel.getId(), singleton);
    } else {
      columnExtensions.stripColumnReferences(singleton);
    }
    return column;
  }

  public ResultList<Column> searchDataModelColumnsById(
      UUID id, ColumnSearch search, Include include) {
    DashboardDataModel dataModel = get(null, id, getFields(search.fieldsParam()), include, false);
    return searchDataModelColumnsInternal(dataModel, search);
  }

  public ResultList<Column> searchDataModelColumnsByFQN(
      String fqn, ColumnSearch search, Include include) {
    DashboardDataModel dataModel =
        getByName(null, fqn, getFields(search.fieldsParam()), include, false);
    return searchDataModelColumnsInternal(dataModel, search);
  }

  /** One page of a column search: the query, the page window, the requested fields and order. */
  public record ColumnSearch(
      String query,
      int limit,
      int offset,
      String fieldsParam,
      ChildFieldPageReader.ChildSort sort) {}

  private ResultList<Column> searchDataModelColumnsInternal(
      DashboardDataModel dataModel, ColumnSearch search) {
    String query = search.query();
    int limit = search.limit();
    int offset = search.offset();
    String fieldsParam = search.fieldsParam();
    List<Column> allColumns = dataModel.getColumns();
    if (allColumns == null || allColumns.isEmpty()) {
      return new ResultList<>(List.of(), null, null, 0);
    }

    // Flatten nested columns for search
    List<Column> flattenedColumns = flattenColumns(allColumns);

    List<Column> matchingColumns;
    if (query == null || query.trim().isEmpty()) {
      matchingColumns = flattenedColumns;
    } else {
      String searchTerm = query.toLowerCase().trim();
      matchingColumns =
          flattenedColumns.stream()
              .filter(
                  column -> {
                    if (column.getName() != null
                        && column.getName().toLowerCase().contains(searchTerm)) {
                      return true;
                    }
                    if (column.getDisplayName() != null
                        && column.getDisplayName().toLowerCase().contains(searchTerm)) {
                      return true;
                    }
                    return column.getDescription() != null
                        && column.getDescription().toLowerCase().contains(searchTerm);
                  })
              .toList();
    }

    if (search.sort().sortBy() != null) {
      matchingColumns =
          ChildFieldPageReader.sortChildFields(
                  new ArrayList<FieldInterface>(matchingColumns),
                  search.sort().sortBy(),
                  search.sort().sortOrder())
              .stream()
              .map(Column.class::cast)
              .toList();
    }

    int total = matchingColumns.size();
    int startIndex = Math.min(offset, total);
    int endIndex = Math.min(offset + limit, total);

    List<Column> paginatedResults =
        startIndex < total ? matchingColumns.subList(startIndex, endIndex) : List.of();

    Fields fields = getFields(fieldsParam);
    if (fields.contains("tags") || fields.contains("*")) {
      populateEntityFieldTags(
          entityType, paginatedResults, dataModel.getFullyQualifiedName(), true);
    }
    if (fields.contains("extension")) {
      columnExtensions.loadColumnExtensions(dataModel.getId(), paginatedResults);
    } else {
      columnExtensions.stripColumnReferences(paginatedResults);
    }

    String before = offset > 0 ? String.valueOf(Math.max(0, offset - limit)) : null;
    String after = endIndex < total ? String.valueOf(endIndex) : null;
    return new ResultList<>(paginatedResults, before, after, total);
  }

  private List<Column> flattenColumns(List<Column> columns) {
    List<Column> flattened = new ArrayList<>();
    for (Column column : columns) {
      flattened.add(column);
      if (column.getChildren() != null && !column.getChildren().isEmpty()) {
        flattened.addAll(flattenColumns(column.getChildren()));
      }
    }
    return flattened;
  }
}

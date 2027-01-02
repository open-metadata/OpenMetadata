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

import static java.util.stream.Collectors.groupingBy;
import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.addField;
import static org.openmetadata.csv.CsvUtil.addGlossaryTerms;
import static org.openmetadata.csv.CsvUtil.addTagLabels;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.DATABASE_SCHEMA;
import static org.openmetadata.service.Entity.FIELD_CERTIFICATION;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.Entity.TABLE;
import static org.openmetadata.service.Entity.TABLE_COLUMN;
import static org.openmetadata.service.Entity.TEST_SUITE;
import static org.openmetadata.service.Entity.getEntityReferenceById;
import static org.openmetadata.service.Entity.populateEntityFieldTags;
import static org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.SYSTEM_PROFILE_EXTENSION;
import static org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.TABLE_COLUMN_PROFILE_EXTENSION;
import static org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.TABLE_PROFILE_EXTENSION;
import static org.openmetadata.service.monitoring.RequestLatencyContext.phase;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsGracefully;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsWithPreFetched;
import static org.openmetadata.service.resources.tags.TagLabelUtil.batchFetchDerivedTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.mergeTagsWithIncomingPrecedence;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.util.EntityUtil.getLocalColumnName;
import static org.openmetadata.service.util.FullyQualifiedName.getColumnName;
import static org.openmetadata.service.util.LambdaExceptionUtil.ignoringComparator;
import static org.openmetadata.service.util.LambdaExceptionUtil.rethrowFunction;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.collect.Streams;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.commons.lang3.tuple.Triple;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.csv.CsvEntityDiff;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.data.CreateEntityProfile;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.CustomMetric;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnJoin;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.ColumnProfilerConfig;
import org.openmetadata.schema.type.DailyCount;
import org.openmetadata.schema.type.DataModel;
import org.openmetadata.schema.type.EntityProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.JoinedWith;
import org.openmetadata.schema.type.PipelineObservability;
import org.openmetadata.schema.type.ProfileSampleConfig;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.StaticSamplingConfig;
import org.openmetadata.schema.type.SystemProfile;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableJoins;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TableProfilerConfig;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.exception.EntitySpecViolationException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.ApprovedGlossaryTermGuard.HeldTerm;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecord;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.resources.databases.DatabaseUtil;
import org.openmetadata.service.resources.databases.TableResource;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.indexes.PipelineExecutionIndex;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.JsonPatchUtils;
import org.openmetadata.service.util.LikeEscape;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.ValidatorUtil;

@Slf4j
public class TableRepository extends EntityRepository<Table> {
  private static final List<StoredParentReference<Table>> STORED_PARENT_REFERENCES =
      List.of(
          new StoredParentReference<>(Table::getDatabaseSchema, Table::setDatabaseSchema),
          new StoredParentReference<>(Table::getDatabase, Table::setDatabase));

  // Table fields that can be patched in a PATCH request
  public static final String PATCH_FIELDS =
      "tableConstraints,tablePartition,tableSharding,columns,schemaDefinition";
  // Table fields that can be updated in a PUT request
  public static final String UPDATE_FIELDS =
      "tableConstraints,tablePartition,tableSharding,dataModel,sourceUrl,columns,schemaDefinition";

  public static final String FIELD_RELATION_COLUMN_TYPE = "table.columns.column";
  public static final String FIELD_RELATION_TABLE_TYPE = "table";
  public static final String TABLE_SAMPLE_DATA_EXTENSION = "table.sampleData";
  public static final String TABLE_PROFILER_CONFIG_EXTENSION = "table.tableProfilerConfig";
  public static final String TABLE_PIPELINE_OBSERVABILITY_EXTENSION = "table.pipelineObservability";
  public static final String TABLE_COLUMN_EXTENSION = TableMetadataLoader.TABLE_COLUMN_EXTENSION;
  public static final String TABLE_EXTENSION = TableMetadataLoader.TABLE_EXTENSION;
  public static final String CUSTOM_METRICS_EXTENSION =
      TableMetadataLoader.CUSTOM_METRICS_EXTENSION;
  public static final String COLUMN_EXTENSION_JSON_SCHEMA = "columnExtension";
  public static final String TABLE_PROFILER_CONFIG = "tableProfilerConfig";
  private static final ReadPrefetchKey PREFETCH_DEFAULT_FIELDS =
      ReadPrefetchKey.TABLE_DEFAULT_FIELDS;
  private static final String DEFAULT_SCHEMA_FIELDS = "database,service,serviceType";

  public static final String COLUMN_FIELD = "columns";
  private static final int TABLE_ANCESTORS = 3; // schema, database and service
  public static final String TABLE_CONSTRAINTS_FIELD = "tableConstraints";
  public static final String CUSTOM_METRICS = "customMetrics";
  private static final String RETENTION_PERIOD_FIELD = "retentionPeriod";
  private static final Set<String> CHANGE_SUMMARY_FIELDS =
      Set.of("description", "owners", "columns.description");
  private final TableMetadataLoader metadataLoader;

  public TableRepository() {
    super(
        TableResource.COLLECTION_PATH,
        TABLE,
        Table.class,
        Entity.getCollectionDAO().tableDAO(),
        PATCH_FIELDS,
        UPDATE_FIELDS,
        CHANGE_SUMMARY_FIELDS);
    supportsSearch = true;
    // A recursive hard-delete of an ancestor (database service / database / schema) removes table
    // docs from search (deleteOrUpdateChildren by service.id / database.id / databaseSchema.id) and
    // field_relationship / tag_usage via the root cleanup() FQN prefix, so the bulk path skips the
    // per-table search dispatch and FQN-satellite deletes.
    descendantsCoveredByAncestorCascade = true;
    metadataLoader =
        new TableMetadataLoader(
            () -> daoCollection.entityExtensionDAO(), this::customPropertyReferences, Entity.TABLE);

    // Register bulk field fetchers for efficient database operations
    fieldFetchers.put("usageSummary", this::fetchAndSetUsageSummaries);
    fieldFetchers.put("testSuite", this::fetchAndSetTestSuites);
    fieldFetchers.put(TABLE_PROFILER_CONFIG, this::fetchAndSetTableProfilerConfigs);
    fieldFetchers.put("joins", this::fetchAndSetJoins);
    fieldFetchers.put(CUSTOM_METRICS, this::fetchAndSetCustomMetrics);
    fieldFetchers.put(FIELD_TAGS, this::fetchAndSetTableTags);
    fieldFetchers.put(COLUMN_FIELD, this::fetchAndSetColumnTags);
    fieldFetchers.put("pipelineObservability", this::fetchAndSetPipelineObservability);
  }

  @Override
  public void setFields(Table table, Fields fields, RelationIncludes relationIncludes) {
    setDefaultFields(table);
    if (table.getUsageSummary() == null) {
      table.setUsageSummary(
          fields.contains("usageSummary")
              ? EntityUtil.getLatestUsage(daoCollection.usageDAO(), table.getId())
              : table.getUsageSummary());
    }
    if (fields.contains(COLUMN_FIELD)) {
      populateEntityFieldTags(entityType, table.getColumns(), table.getFullyQualifiedName(), true);
    }
    table.setJoins(fields.contains("joins") ? getJoins(table) : table.getJoins());
    table.setTableProfilerConfig(
        fields.contains(TABLE_PROFILER_CONFIG)
            ? getTableProfilerConfig(table)
            : table.getTableProfilerConfig());
    table.setTestSuite(fields.contains("testSuite") ? getTestSuite(table) : table.getTestSuite());
    if (fields.contains(CUSTOM_METRICS)) {
      metadataLoader.loadMetrics(List.of(table), fields.contains(COLUMN_FIELD));
    }
    if (fields.contains(COLUMN_FIELD) && fields.contains("extension")) {
      metadataLoader.loadColumnExtensions(table.getId(), table.getColumns());
    } else if (fields.contains(COLUMN_FIELD)) {
      applyColumnReferences(List.of(table), Table::getColumns, false);
    }
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<Table> entities) {
    // Bulk fetch and set default fields for all tables
    // The page's schemas are already loaded, so only the database copy still needs a query.
    fetchAndSetDefaultFields(entities);
    refreshStoredReferences(entities, Table::getDatabase, Table::setDatabase);

    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    if (fields.contains(COLUMN_FIELD)) {
      applyColumnReferences(entities, Table::getColumns, fields.contains("extension"));
    }

    entities.forEach(table -> clearFieldsInternal(table, fields));
  }

  // Individual field fetchers registered in constructor
  private void fetchAndSetUsageSummaries(List<Table> tables, Fields fields) {
    if (!fields.contains("usageSummary") || tables == null || tables.isEmpty()) {
      return;
    }
    setFieldFromMap(
        true,
        tables,
        EntityUtil.getLatestUsageForEntities(daoCollection.usageDAO(), entityListToUUID(tables)),
        Table::setUsageSummary);
  }

  private void fetchAndSetTestSuites(List<Table> tables, Fields fields) {
    if (!fields.contains("testSuite") || tables == null || tables.isEmpty()) {
      return;
    }
    setFieldFromMap(true, tables, batchFetchTestSuites(tables), Table::setTestSuite);
  }

  private void fetchAndSetTableProfilerConfigs(List<Table> tables, Fields fields) {
    if (!fields.contains(TABLE_PROFILER_CONFIG) || tables == null || tables.isEmpty()) {
      return;
    }
    setFieldFromMap(
        true, tables, batchFetchTableProfilerConfigs(tables), Table::setTableProfilerConfig);
  }

  private void fetchAndSetJoins(List<Table> tables, Fields fields) {
    if (!fields.contains("joins") || tables == null || tables.isEmpty()) {
      return;
    }
    setFieldFromMap(true, tables, batchFetchJoins(tables), Table::setJoins);
  }

  private void fetchAndSetCustomMetrics(List<Table> tables, Fields fields) {
    if (!fields.contains(CUSTOM_METRICS) || tables == null || tables.isEmpty()) {
      return;
    }
    metadataLoader.loadMetrics(tables, fields.contains(COLUMN_FIELD));
  }

  private void fetchAndSetTableTags(List<Table> tables, Fields fields) {
    if (!fields.contains(FIELD_TAGS) || tables == null || tables.isEmpty()) {
      return;
    }
    List<String> entityFQNs = tables.stream().map(Table::getFullyQualifiedName).toList();
    Map<String, List<TagLabel>> tagsMap = batchFetchTags(entityFQNs);
    for (Table table : tables) {
      table.setTags(
          addDerivedTagsGracefully(
              tagsMap.getOrDefault(table.getFullyQualifiedName(), Collections.emptyList())));
    }
  }

  private void fetchAndSetColumnTags(List<Table> tables, Fields fields) {
    if (fields.contains(COLUMN_FIELD)) {
      bulkPopulateEntityFieldTags(tables, Table::getColumns);
      inheritEntityTermsOnFields(tables, Table::getColumns);
    }
  }

  private void fetchAndSetPipelineObservability(List<Table> tables, Fields fields) {
    if (!fields.contains("pipelineObservability") || tables == null || tables.isEmpty()) {
      return;
    }
    setFieldFromMap(
        true, tables, batchFetchPipelineObservability(tables), Table::setPipelineObservability);
  }

  @Override
  public void clearFields(Table table, Fields fields) {
    table.setTableConstraints(
        fields.contains(TABLE_CONSTRAINTS_FIELD) ? table.getTableConstraints() : null);
    table.setUsageSummary(fields.contains("usageSummary") ? table.getUsageSummary() : null);
    table.setJoins(fields.contains("joins") ? table.getJoins() : null);
    table.setSchemaDefinition(
        fields.contains("schemaDefinition") ? table.getSchemaDefinition() : null);
    table.setTableProfilerConfig(
        fields.contains(TABLE_PROFILER_CONFIG) ? table.getTableProfilerConfig() : null);
    table.setTestSuite(fields.contains("testSuite") ? table.getTestSuite() : null);
  }

  @Override
  protected boolean requiresParentForInheritance(Table table, Fields fields) {
    return super.requiresParentForInheritance(table, fields)
        || (shouldResolveRetentionInheritance(fields) && table.getRetentionPeriod() == null);
  }

  @Override
  public void setInheritedFields(Table table, Fields fields) {
    if (hasId(table.getDatabaseSchema())) {
      inheritFromSchema(table, fields);
    }
  }

  private void inheritFromSchema(final Table table, final Fields fields) {
    final boolean needsOwnersOrDomains = requiresParentForOwnersOrDomains(table, fields);
    final boolean needsRetention =
        shouldResolveRetentionInheritance(fields) && table.getRetentionPeriod() == null;
    final boolean needsTags = requiresParentForPropagatedTags(fields) && hasTaggedAncestor(table);
    final DatabaseSchema schema =
        needsOwnersOrDomains || needsRetention || needsTags
            ? loadInheritanceParentLeniently(
                table.getDatabaseSchema(),
                inheritanceParentFields(needsOwnersOrDomains, needsRetention, needsTags),
                DatabaseSchema.class)
            : null;
    if (schema != null && needsOwnersOrDomains) {
      inheritOwners(table, fields, schema);
      inheritDomains(table, fields, schema);
    }
    if (schema != null && needsRetention) {
      table.withRetentionPeriod(schema.getRetentionPeriod());
    }
    if (schema != null && needsTags) {
      // The schema was loaded through the inheritance path, so its own tags already carry the
      // database's and the service's -- that is what makes propagation transitive.
      inheritTags(table, fields, schema);
    }
  }

  /**
   * One lookup decides whether the schema, database and service have to be loaded for their tags,
   * which costs several queries for each. It uses the names of the resolved parent references: the
   * prefix of the table's own name can be stale on a legacy row. An unresolved parent is loaded.
   */
  private boolean hasTaggedAncestor(final Table table) {
    final List<String> ancestors =
        Stream.of(table.getDatabaseSchema(), table.getDatabase(), table.getService())
            .filter(Objects::nonNull)
            .map(EntityReference::getFullyQualifiedName)
            .filter(Objects::nonNull)
            .toList();
    return ancestors.size() < TABLE_ANCESTORS
        || !daoCollection.tagUsageDAO().getTagsInternalBatch(ancestors).isEmpty();
  }

  private void setDefaultFields(Table table) {
    if (hasDefaultFields(table)) {
      return;
    }

    EntityReference schemaRef = table.getDatabaseSchema();
    EntityReference databaseRef = table.getDatabase();
    DatabaseSchema schema = null;

    // Fallback for legacy rows where table JSON may not contain parent references.
    if (!hasId(schemaRef)) {
      schemaRef = getContainer(table.getId(), DATABASE_SCHEMA);
    }

    // If database ref is missing, load schema once to recover it.
    if (!hasId(databaseRef) && hasId(schemaRef)) {
      schema = Entity.getEntity(DATABASE_SCHEMA, schemaRef.getId(), DEFAULT_SCHEMA_FIELDS, ALL);
      databaseRef = schema.getDatabase();
    }

    EntityReference serviceRef = table.getService();
    if (!hasId(serviceRef) && hasId(databaseRef)) {
      // Fast path: table JSON already stores database ref, resolve service directly from database.
      serviceRef =
          getFromEntityRef(
              databaseRef.getId(), Entity.DATABASE, Relationship.CONTAINS, null, false);
    }

    if (table.getServiceType() == null && hasId(schemaRef)) {
      if (schema == null) {
        schema = Entity.getEntity(DATABASE_SCHEMA, schemaRef.getId(), DEFAULT_SCHEMA_FIELDS, ALL);
      }
      table.withServiceType(schema.getServiceType());
      if (!hasId(databaseRef)) {
        databaseRef = schema.getDatabase();
      }
      if (!hasId(serviceRef)) {
        serviceRef = schema.getService();
      }
    }

    table.withDatabaseSchema(schemaRef).withDatabase(databaseRef).withService(serviceRef);
  }

  private boolean shouldResolveRetentionInheritance(Fields fields) {
    return fields == null
        || fields.getFieldList().isEmpty()
        || fields.contains(RETENTION_PERIOD_FIELD);
  }

  private boolean hasDefaultFields(Table table) {
    return hasId(table.getDatabaseSchema())
        && hasId(table.getDatabase())
        && hasId(table.getService())
        && table.getServiceType() != null;
  }

  @Override
  protected void augmentReadPlan(
      ReadPlanBuilder builder, Table entity, Fields fields, RelationIncludes relationIncludes) {
    builder.addEntitySpecificPrefetch(PREFETCH_DEFAULT_FIELDS);
  }

  @Override
  protected void prefetchEntitySpecificReadData(Table table, ReadPlan readPlan, ReadBundle bundle) {
    if (table == null
        || table.getId() == null
        || hasDefaultFields(table)
        || !readPlan.hasEntitySpecificPrefetch(PREFETCH_DEFAULT_FIELDS)) {
      return;
    }
    setDefaultFields(table);
  }

  private void fetchAndSetDefaultFields(List<Table> tables) {
    if (tables == null || tables.isEmpty()) {
      return;
    }

    List<Table> tablesMissingDefaults =
        tables.stream().filter(table -> !hasDefaultFields(table)).toList();
    if (tablesMissingDefaults.isEmpty()) {
      return;
    }

    var schemaRefsMap = new HashMap<UUID, EntityReference>();
    List<Table> tablesNeedingSchemaLookup = new ArrayList<>();
    for (Table table : tablesMissingDefaults) {
      if (hasId(table.getDatabaseSchema())) {
        schemaRefsMap.put(table.getId(), table.getDatabaseSchema());
      } else {
        tablesNeedingSchemaLookup.add(table);
      }
    }
    if (!tablesNeedingSchemaLookup.isEmpty()) {
      schemaRefsMap.putAll(batchFetchSchemas(tablesNeedingSchemaLookup));
    }
    if (schemaRefsMap.isEmpty()) {
      return;
    }

    var uniqueSchemaIds =
        schemaRefsMap.values().stream().map(EntityReference::getId).distinct().toList();

    var schemaRepository = (DatabaseSchemaRepository) Entity.getEntityRepository(DATABASE_SCHEMA);
    var schemasList =
        schemaRepository.getDao().findEntitiesByIds(new ArrayList<>(uniqueSchemaIds), ALL);
    var schemas =
        schemasList.stream().collect(Collectors.toMap(DatabaseSchema::getId, schema -> schema));
    var databaseIdsNeedingService = new HashSet<UUID>();
    for (Table table : tablesMissingDefaults) {
      var schemaRef = schemaRefsMap.get(table.getId());
      if (!hasId(schemaRef)) {
        continue;
      }
      var schema = schemas.get(schemaRef.getId());
      if (schema == null) {
        continue;
      }
      EntityReference databaseRef =
          hasId(table.getDatabase()) ? table.getDatabase() : schema.getDatabase();
      if (!hasId(table.getService()) && hasId(databaseRef)) {
        databaseIdsNeedingService.add(databaseRef.getId());
      }
    }
    var servicesByDatabase = batchFetchServicesByDatabase(databaseIdsNeedingService);

    tablesMissingDefaults.forEach(
        table -> {
          var schemaRef = schemaRefsMap.get(table.getId());
          if (!hasId(schemaRef)) {
            return;
          }
          var schema = schemas.get(schemaRef.getId());
          if (schema == null) {
            return;
          }

          EntityReference databaseRef =
              hasId(table.getDatabase()) ? table.getDatabase() : schema.getDatabase();
          EntityReference serviceRef =
              hasId(table.getService()) ? table.getService() : schema.getService();
          if (!hasId(serviceRef) && hasId(databaseRef)) {
            serviceRef = servicesByDatabase.get(databaseRef.getId());
          }

          // Every stored row reaches this path because service is stripped from storage
          // (hasDefaultFields is false), which is what keeps the schema reference current on lists.
          table
              .withDatabaseSchema(schema.getEntityReference())
              .withDatabase(databaseRef)
              .withService(serviceRef);
          if (table.getServiceType() == null) {
            table.withServiceType(schema.getServiceType());
          }
        });
  }

  private boolean hasId(EntityReference ref) {
    return ref != null && ref.getId() != null;
  }

  private Map<UUID, EntityReference> batchFetchSchemas(List<Table> tables) {
    var schemaMap = new HashMap<UUID, EntityReference>();
    if (tables == null || tables.isEmpty()) {
      return schemaMap;
    }
    // Use Include.ALL to get all relationships including those for soft-deleted entities
    var relations =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(tables), Relationship.CONTAINS.ordinal(), ALL);

    // Collect all unique schema IDs first
    var schemaIds =
        relations.stream()
            .filter(rel -> DATABASE_SCHEMA.equals(rel.getFromEntity()))
            .map(rel -> UUID.fromString(rel.getFromId()))
            .distinct()
            .toList();

    // Batch fetch all schema entity references
    var schemaRefs = Entity.getEntityReferencesByIds(DATABASE_SCHEMA, schemaIds, ALL);
    var schemaRefMap =
        schemaRefs.stream().collect(Collectors.toMap(EntityReference::getId, ref -> ref));

    // Map tables to their schema references
    relations.forEach(
        rel -> {
          if (DATABASE_SCHEMA.equals(rel.getFromEntity())) {
            var tableId = UUID.fromString(rel.getToId());
            var schemaId = UUID.fromString(rel.getFromId());
            var schemaRef = schemaRefMap.get(schemaId);
            if (schemaRef != null) {
              schemaMap.put(tableId, schemaRef);
            }
          }
        });
    return schemaMap;
  }

  private Map<UUID, EntityReference> batchFetchServicesByDatabase(Set<UUID> databaseIds) {
    var servicesByDatabase = new HashMap<UUID, EntityReference>();
    if (databaseIds == null || databaseIds.isEmpty()) {
      return servicesByDatabase;
    }

    List<String> databaseIdStrings = databaseIds.stream().map(UUID::toString).toList();
    var relations =
        daoCollection
            .relationshipDAO()
            .findFromBatch(databaseIdStrings, Relationship.CONTAINS.ordinal(), ALL);
    if (relations.isEmpty()) {
      return servicesByDatabase;
    }

    var serviceIdsByType = new HashMap<String, Set<UUID>>();
    for (var relation : relations) {
      if (!Entity.DATABASE.equals(relation.getToEntity())) {
        continue;
      }
      serviceIdsByType
          .computeIfAbsent(relation.getFromEntity(), ignored -> new HashSet<>())
          .add(UUID.fromString(relation.getFromId()));
    }

    var serviceRefsById = new HashMap<UUID, EntityReference>();
    for (var entry : serviceIdsByType.entrySet()) {
      List<EntityReference> refs =
          Entity.getEntityReferencesByIds(entry.getKey(), new ArrayList<>(entry.getValue()), ALL);
      refs.forEach(ref -> serviceRefsById.put(ref.getId(), ref));
    }

    for (var relation : relations) {
      if (!Entity.DATABASE.equals(relation.getToEntity())) {
        continue;
      }
      UUID databaseId = UUID.fromString(relation.getToId());
      UUID serviceId = UUID.fromString(relation.getFromId());
      var serviceRef = serviceRefsById.get(serviceId);
      if (serviceRef != null) {
        servicesByDatabase.putIfAbsent(databaseId, serviceRef);
      }
    }
    return servicesByDatabase;
  }

  @Override
  public void restorePatchAttributes(Table original, Table updated) {
    // Patch can't make changes to following fields. Ignore the changes.
    super.restorePatchAttributes(original, updated);
    updated.withDatabase(original.getDatabase()).withService(original.getService());
  }

  @Override
  public void setFullyQualifiedName(Table table) {
    table.setFullyQualifiedName(
        FullyQualifiedName.add(table.getDatabaseSchema().getFullyQualifiedName(), table.getName()));
    ColumnUtil.setColumnFQN(table.getFullyQualifiedName(), table.getColumns());
  }

  @Transaction
  public Table addJoins(UUID tableId, TableJoins joins) {
    // Validate the request content
    Table table = find(tableId, NON_DELETED);
    if (!CommonUtil.dateInRange(RestUtil.DATE_FORMAT, joins.getStartDate(), 0, 30)) {
      throw new IllegalArgumentException("Date range can only include past 30 days starting today");
    }

    // Validate joined columns
    for (ColumnJoin join : joins.getColumnJoins()) {
      validateColumn(table, join.getColumnName());
      validateColumnFQNs(join.getJoinedWith());
    }

    // Validate direct table joins
    for (JoinedWith join : joins.getDirectTableJoins()) {
      validateTableFQN(join.getFullyQualifiedName());
    }

    // With all validation done, add new joins
    for (ColumnJoin join : joins.getColumnJoins()) {
      String columnFQN =
          FullyQualifiedName.add(table.getFullyQualifiedName(), join.getColumnName());
      addJoinedWith(
          joins.getStartDate(), columnFQN, FIELD_RELATION_COLUMN_TYPE, join.getJoinedWith());
    }

    addJoinedWith(
        joins.getStartDate(),
        table.getFullyQualifiedName(),
        FIELD_RELATION_TABLE_TYPE,
        joins.getDirectTableJoins());

    return table.withJoins(getJoins(table));
  }

  @Transaction
  public Table addSampleData(UUID tableId, TableData tableData) {
    Table table;
    try (var ignored = phase("tableSampleDataFind")) {
      table = find(tableId, NON_DELETED);
    }

    try (var ignored = phase("tableSampleDataValidate")) {
      for (String columnName : tableData.getColumns()) {
        validateColumn(table, columnName);
      }
      for (List<Object> row : tableData.getRows()) {
        if (row.size() != tableData.getColumns().size()) {
          throw new IllegalArgumentException(
              String.format(
                  "Number of columns is %d but row has %d sample values",
                  tableData.getColumns().size(), row.size()));
        }
      }
    }

    try (var ignored = phase("tableSampleDataStore")) {
      daoCollection
          .entityExtensionDAO()
          .insert(
              tableId, TABLE_SAMPLE_DATA_EXTENSION, "tableData", JsonUtils.pojoToJson(tableData));
    }
    try (var ignored = phase("tableSampleDataHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    return table.withSampleData(tableData);
  }

  public Table getSampleData(UUID tableId, boolean authorizePII) {
    Table table;
    try (var ignored = phase("tableSampleDataFind")) {
      table = find(tableId, NON_DELETED);
    }
    TableData sampleData;
    try (var ignored = phase("tableSampleDataLoad")) {
      sampleData =
          JsonUtils.readValue(
              daoCollection
                  .entityExtensionDAO()
                  .getExtension(table.getId(), TABLE_SAMPLE_DATA_EXTENSION),
              TableData.class);
    }
    table.setSampleData(sampleData);
    try (var ignored = phase("tableSampleDataHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }

    // Set the column tags. Will be used to mask the sample data
    if (!authorizePII) {
      try (var ignored = phase("tableSampleDataMaskPII")) {
        populateEntityFieldTags(
            entityType, table.getColumns(), table.getFullyQualifiedName(), true);
        table.setTags(getTags(table));
        return PIIMasker.getSampleData(table);
      }
    }

    return table;
  }

  @Transaction
  public Table deleteSampleData(UUID tableId) {
    Table table;
    try (var ignored = phase("tableSampleDataFind")) {
      table = find(tableId, NON_DELETED);
    }
    try (var ignored = phase("tableSampleDataDelete")) {
      daoCollection.entityExtensionDAO().delete(tableId, TABLE_SAMPLE_DATA_EXTENSION);
    }
    try (var ignored = phase("tableSampleDataHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    return table;
  }

  @Transaction
  public Table addPipelineObservability(
      UUID tableId, List<PipelineObservability> pipelineObservabilityList) {
    Table table;
    try (var ignored = phase("tablePipelineObsFind")) {
      table = find(tableId, NON_DELETED);
    }

    // Store each pipeline observability individually using pipeline FQN as unique key
    try (var ignored = phase("tablePipelineObsStore")) {
      for (PipelineObservability observability : pipelineObservabilityList) {
        if (observability.getPipeline() != null
            && observability.getPipeline().getFullyQualifiedName() != null) {
          String pipelineFqn = observability.getPipeline().getFullyQualifiedName();
          String extension = TABLE_PIPELINE_OBSERVABILITY_EXTENSION + "." + pipelineFqn;

          daoCollection
              .entityExtensionDAO()
              .insert(
                  tableId, extension, "pipelineObservability", JsonUtils.pojoToJson(observability));

          // Index pipeline status data to Elasticsearch for Trends and Metrics APIs
          try (var searchIgnored = phase("tablePipelineObsIndexSearch")) {
            indexPipelineStatus(table, observability);
          } catch (Exception e) {
            LOG.error(
                "Failed to index pipeline status for table {} and pipeline {}: {}",
                table.getFullyQualifiedName(),
                pipelineFqn,
                e.getMessage(),
                e);
          }
        }
      }
    }

    try (var ignored = phase("tablePipelineObsHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    // Return table with updated observability data
    try (var ignored = phase("tablePipelineObsLoadAll")) {
      return table.withPipelineObservability(getAllPipelineObservability(table));
    }
  }

  @Transaction
  public Table addSinglePipelineObservability(
      UUID tableId, PipelineObservability pipelineObservability) {
    Table table;
    try (var ignored = phase("tablePipelineObsFind")) {
      table = find(tableId, NON_DELETED);
    }

    if (pipelineObservability.getPipeline() != null
        && pipelineObservability.getPipeline().getFullyQualifiedName() != null) {
      String pipelineFqn = pipelineObservability.getPipeline().getFullyQualifiedName();
      String extension = TABLE_PIPELINE_OBSERVABILITY_EXTENSION + "." + pipelineFqn;

      try (var ignored = phase("tablePipelineObsStore")) {
        daoCollection
            .entityExtensionDAO()
            .insert(
                tableId,
                extension,
                "pipelineObservability",
                JsonUtils.pojoToJson(pipelineObservability));
      }

      // Index pipeline status data to Elasticsearch for Trends and Metrics APIs
      try (var ignored = phase("tablePipelineObsIndexSearch")) {
        indexPipelineStatus(table, pipelineObservability);
      } catch (Exception e) {
        LOG.error(
            "Failed to index pipeline status for table {} and pipeline {}: {}",
            table.getFullyQualifiedName(),
            pipelineFqn,
            e.getMessage(),
            e);
      }
    }

    try (var ignored = phase("tablePipelineObsHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    try (var ignored = phase("tablePipelineObsLoadAll")) {
      return table.withPipelineObservability(getAllPipelineObservability(table));
    }
  }

  public List<PipelineObservability> getPipelineObservability(UUID tableId) {
    Table table;
    try (var ignored = phase("tablePipelineObsFind")) {
      table = find(tableId, NON_DELETED);
    }
    try (var ignored = phase("tablePipelineObsLoadAll")) {
      return getAllPipelineObservability(table);
    }
  }

  public List<PipelineObservability> getPipelineObservabilityByName(String tableFqn) {
    Table table;
    try (var ignored = phase("tablePipelineObsFindByName")) {
      table = findByName(tableFqn, NON_DELETED);
    }
    try (var ignored = phase("tablePipelineObsLoadAll")) {
      return getAllPipelineObservability(table);
    }
  }

  private List<PipelineObservability> getAllPipelineObservability(Table table) {
    List<ExtensionRecord> extensionRecords = Collections.emptyList();
    try (var ignored = phase("tablePipelineObsLoadExtensions")) {
      extensionRecords =
          daoCollection
              .entityExtensionDAO()
              .getExtensions(table.getId(), TABLE_PIPELINE_OBSERVABILITY_EXTENSION);
    }

    List<PipelineObservability> pipelineObservabilityList = new ArrayList<>();
    try (var ignored = phase("tablePipelineObsHydratePipelines")) {
      for (ExtensionRecord extensionRecord : extensionRecords) {
        PipelineObservability observability =
            JsonUtils.readValue(extensionRecord.extensionJson(), PipelineObservability.class);

        if (observability.getPipeline() != null) {
          try {
            Pipeline pipeline =
                Entity.getEntity(
                    Entity.PIPELINE, observability.getPipeline().getId(), "", Include.NON_DELETED);

            if (observability.getServiceType() == null
                && pipeline != null
                && pipeline.getServiceType() != null) {
              observability.setServiceType(pipeline.getServiceType());
            }
          } catch (Exception e) {
            LOG.debug(
                "Skipping pipeline observability for deleted or inaccessible pipeline {}: {}",
                observability.getPipeline().getFullyQualifiedName(),
                e.getMessage());
            continue;
          }
        }

        pipelineObservabilityList.add(observability);
      }
    }

    return pipelineObservabilityList;
  }

  @Transaction
  public Table deletePipelineObservability(UUID tableId) {
    Table table;
    try (var ignored = phase("tablePipelineObsFind")) {
      table = find(tableId, NON_DELETED);
    }

    List<ExtensionRecord> extensionRecords = Collections.emptyList();
    try (var ignored = phase("tablePipelineObsLoadExtensions")) {
      extensionRecords =
          daoCollection
              .entityExtensionDAO()
              .getExtensions(tableId, TABLE_PIPELINE_OBSERVABILITY_EXTENSION);
    }

    try (var ignored = phase("tablePipelineObsDeleteAll")) {
      for (ExtensionRecord record : extensionRecords) {
        daoCollection.entityExtensionDAO().delete(tableId, record.extensionName());
      }
    }

    try (var ignored = phase("tablePipelineObsHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    return table;
  }

  @Transaction
  public Table deleteSinglePipelineObservability(UUID tableId, String pipelineFqn) {
    Table table;
    try (var ignored = phase("tablePipelineObsFind")) {
      table = find(tableId, NON_DELETED);
    }
    String extension = TABLE_PIPELINE_OBSERVABILITY_EXTENSION + "." + pipelineFqn;
    try (var ignored = phase("tablePipelineObsDeleteSingle")) {
      daoCollection.entityExtensionDAO().delete(tableId, extension);
    }
    try (var ignored = phase("tablePipelineObsHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    try (var ignored = phase("tablePipelineObsLoadAll")) {
      return table.withPipelineObservability(getAllPipelineObservability(table));
    }
  }

  public TableProfilerConfig getTableProfilerConfig(Table table) {
    return JsonUtils.readValue(
        daoCollection
            .entityExtensionDAO()
            .getExtension(table.getId(), TABLE_PROFILER_CONFIG_EXTENSION),
        TableProfilerConfig.class);
  }

  public EntityReference getTestSuite(Table table) {
    return getToEntityRef(table.getId(), Relationship.CONTAINS, TEST_SUITE, false);
  }

  @Transaction
  public Table addTableProfilerConfig(UUID tableId, TableProfilerConfig tableProfilerConfig) {
    Table table;
    try (var ignored = phase("tableProfilerConfigFind")) {
      table = find(tableId, NON_DELETED);
    }

    try (var ignored = phase("tableProfilerConfigValidate")) {
      if (tableProfilerConfig.getExcludeColumns() != null) {
        for (String columnName : tableProfilerConfig.getExcludeColumns()) {
          validateColumn(table, columnName);
        }
      }

      if (tableProfilerConfig.getIncludeColumns() != null) {
        for (ColumnProfilerConfig columnProfilerConfig : tableProfilerConfig.getIncludeColumns()) {
          validateColumn(table, columnProfilerConfig.getColumnName());
        }
      }
      ProfileSampleConfig profileSampleConfig = tableProfilerConfig.getProfileSampleConfig();
      if (!nullOrEmpty(profileSampleConfig) && !nullOrEmpty(profileSampleConfig.getConfig())) {
        ProfileSampleConfig.SampleConfigType sampleConfigType =
            profileSampleConfig.getSampleConfigType();
        if (!nullOrEmpty(sampleConfigType)
            && sampleConfigType.equals(ProfileSampleConfig.SampleConfigType.STATIC)) {
          StaticSamplingConfig staticConfig =
              JsonUtils.convertValue(profileSampleConfig.getConfig(), StaticSamplingConfig.class);
          if (staticConfig.getProfileSampleType() != null
              && staticConfig.getProfileSample() != null) {
            EntityUtil.validateProfileSample(
                staticConfig.getProfileSampleType().toString(), staticConfig.getProfileSample());
          }
        }
      }
    }

    try (var ignored = phase("tableProfilerConfigStore")) {
      daoCollection
          .entityExtensionDAO()
          .insert(
              tableId,
              TABLE_PROFILER_CONFIG_EXTENSION,
              TABLE_PROFILER_CONFIG,
              JsonUtils.pojoToJson(tableProfilerConfig));
    }
    try (var ignored = phase("tableProfilerConfigClearFields")) {
      clearFields(table, Fields.EMPTY_FIELDS);
    }
    return table.withTableProfilerConfig(tableProfilerConfig);
  }

  @Transaction
  public Table deleteTableProfilerConfig(UUID tableId) {
    Table table;
    try (var ignored = phase("tableProfilerConfigFind")) {
      table = find(tableId, NON_DELETED);
    }
    try (var ignored = phase("tableProfilerConfigDelete")) {
      daoCollection.entityExtensionDAO().delete(tableId, TABLE_PROFILER_CONFIG_EXTENSION);
    }
    try (var ignored = phase("tableProfilerConfigClearFields")) {
      clearFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    return table;
  }

  private Column getColumnNameForProfiler(
      List<Column> columnList, ColumnProfile columnProfile, String parentName) {
    for (Column col : columnList) {
      String columnName;
      if (parentName != null) {
        columnName = String.format("%s.%s", parentName, col.getName());
      } else {
        columnName = col.getName();
      }
      if (columnName.equals(columnProfile.getName())) {
        return col;
      }
      if (col.getChildren() != null) {
        Column childColumn = getColumnNameForProfiler(col.getChildren(), columnProfile, columnName);
        if (childColumn != null) {
          return childColumn;
        }
      }
    }
    return null;
  }

  public Table addTableProfileData(UUID tableId, CreateTableProfile createTableProfile) {
    Table table;
    try (var ignored = phase("tableProfileDataFind")) {
      table = find(tableId, NON_DELETED);
    }
    try (var ignored = phase("tableProfileDataValidateTs")) {
      validateProfilerTimestamps(createTableProfile);
    }
    TableProfile tableProfile = createTableProfile.getTableProfile();
    EntityProfile entityProfile;
    try (var ignored = phase("tableProfileDataStoreTable")) {
      entityProfile =
          new EntityProfile()
              .withProfileData(tableProfile)
              .withId(UUID.randomUUID())
              .withProfileType(CreateEntityProfile.ProfileTypeEnum.TABLE)
              .withTimestamp(tableProfile.getTimestamp())
              .withEntityReference(table.getEntityReference());
      daoCollection
          .profilerDataTimeSeriesDao()
          .insert(
              table.getFullyQualifiedName(),
              TABLE_PROFILE_EXTENSION,
              "tableProfile",
              JsonUtils.pojoToJson(entityProfile));
    }

    try (var ignored = phase("tableProfileDataStoreColumns")) {
      for (ColumnProfile columnProfile : createTableProfile.getColumnProfile()) {
        Column column = getColumnNameForProfiler(table.getColumns(), columnProfile, null);
        if (column == null) {
          throw new IllegalArgumentException("Invalid column name " + columnProfile.getName());
        }
        entityProfile =
            new EntityProfile()
                .withProfileData(columnProfile)
                .withId(UUID.randomUUID())
                .withProfileType(CreateEntityProfile.ProfileTypeEnum.COLUMN)
                .withTimestamp(columnProfile.getTimestamp())
                .withEntityReference(table.getEntityReference());
        daoCollection
            .profilerDataTimeSeriesDao()
            .insert(
                column.getFullyQualifiedName(),
                TABLE_COLUMN_PROFILE_EXTENSION,
                "columnProfile",
                JsonUtils.pojoToJson(entityProfile));
      }
    }

    List<SystemProfile> systemProfiles = createTableProfile.getSystemProfile();
    if (systemProfiles != null && !systemProfiles.isEmpty()) {
      try (var ignored = phase("tableProfileDataStoreSystem")) {
        for (SystemProfile systemProfile : createTableProfile.getSystemProfile()) {
          entityProfile = systemEntityProfile(table, systemProfile);
          // system metrics timestamp is the one of the operation. We'll need to
          // update the entry if it already exists in the database
          String storedSystemProfile =
              daoCollection
                  .profilerDataTimeSeriesDao()
                  .getSystemProfileAtTimestamp(
                      table.getFullyQualifiedName(),
                      SYSTEM_PROFILE_EXTENSION,
                      systemProfile.getTimestamp(),
                      systemProfile.getOperation().value());
          daoCollection
              .profilerDataTimeSeriesDao()
              .storeSystemProfile(
                  table.getFullyQualifiedName(),
                  SYSTEM_PROFILE_EXTENSION,
                  "systemProfile",
                  JsonUtils.pojoToJson(entityProfile),
                  systemProfile.getTimestamp(),
                  systemProfile.getOperation().value(),
                  storedSystemProfile != null);
        }
      }
    }

    try (var ignored = phase("tableProfileDataHydrate")) {
      setFieldsInternal(table, Fields.EMPTY_FIELDS);
    }
    // Profiles are time-series rows that no entity hook sees; the graph carries the latest one.
    RdfUpdater.updateEntity(table);
    return table.withProfile(createTableProfile.getTableProfile());
  }

  static EntityProfile systemEntityProfile(Table table, SystemProfile profile) {
    return new EntityProfile()
        .withProfileData(profile)
        .withId(UUID.randomUUID())
        .withProfileType(CreateEntityProfile.ProfileTypeEnum.SYSTEM)
        .withTimestamp(profile.getTimestamp())
        .withEntityReference(table.getEntityReference());
  }

  public void stageSystemProfiles(
      UUID tableId, UUID scanId, int batch, List<SystemProfile> profiles) {
    var scan = new TableSystemProfileScan(tableId.toString(), scanId);
    daoCollection.useTransaction(
        dao -> {
          lockProfileTable(dao, tableId);
          scan.stage(dao.entityExtensionTimeSeriesDao(), batch, profiles);
        });
  }

  public void publishSystemProfiles(UUID tableId, UUID scanId, int batchCount) {
    var scan = new TableSystemProfileScan(tableId.toString(), scanId);
    daoCollection.useTransaction(
        dao -> scan.publish(dao, lockProfileTable(dao, tableId), batchCount));
  }

  private static Table lockProfileTable(CollectionDAO dao, UUID tableId) {
    // Lock before the first consistent read so a waiting retry sees the committed receipt.
    var tables = dao.tableDAO();
    return tables.jsonToEntity(tables.findJsonByIdForUpdate(tableId, NON_DELETED), tableId);
  }

  private void validateProfilerTimestamps(CreateTableProfile createTableProfile) {
    if (createTableProfile.getTableProfile() != null) {
      RestUtil.validateTimestampMilliseconds(createTableProfile.getTableProfile().getTimestamp());
    }
    if (createTableProfile.getColumnProfile() != null) {
      createTableProfile
          .getColumnProfile()
          .forEach(
              columnProfile ->
                  RestUtil.validateTimestampMilliseconds(columnProfile.getTimestamp()));
    }
    if (createTableProfile.getSystemProfile() != null) {
      createTableProfile
          .getSystemProfile()
          .forEach(
              systemProfile ->
                  RestUtil.validateTimestampMilliseconds(systemProfile.getTimestamp()));
    }
  }

  public void deleteTableProfile(String fqn, String entityType, Long timestamp) {
    // Validate the request content
    String extension;
    if (entityType.equalsIgnoreCase(Entity.TABLE)) {
      extension = TABLE_PROFILE_EXTENSION;
    } else if (entityType.equalsIgnoreCase("column")) {
      extension = TABLE_COLUMN_PROFILE_EXTENSION;
    } else if (entityType.equalsIgnoreCase("system")) {
      extension = SYSTEM_PROFILE_EXTENSION;
    } else {
      throw new IllegalArgumentException("entityType must be table, column or system");
    }
    daoCollection.profilerDataTimeSeriesDao().deleteAtTimestamp(fqn, extension, timestamp);
    if (!SYSTEM_PROFILE_EXTENSION.equals(extension)) {
      refreshProfiledTable(
          TABLE_COLUMN_PROFILE_EXTENSION.equals(extension)
              ? FullyQualifiedName.getTableFQN(fqn)
              : fqn);
    }
  }

  /** A deleted profile may have been the latest one, which the graph then has to replace. */
  private void refreshProfiledTable(String tableFqn) {
    if (RdfUpdater.isEnabled()) {
      Optional.ofNullable(findByNameOrNull(tableFqn, NON_DELETED))
          .ifPresent(RdfUpdater::updateEntity);
    }
  }

  public ResultList<TableProfile> getTableProfiles(String fqn, Long startTs, Long endTs) {
    List<EntityProfile> entityProfiles;
    List<TableProfile> tableProfiles;
    entityProfiles =
        JsonUtils.readObjects(
            daoCollection
                .profilerDataTimeSeriesDao()
                .listBetweenTimestampsByOrder(
                    fqn, TABLE_PROFILE_EXTENSION, startTs, endTs, EntityTimeSeriesDAO.OrderBy.DESC),
            EntityProfile.class);
    tableProfiles =
        entityProfiles != null
            ? entityProfiles.stream()
                .map(
                    ep ->
                        (TableProfile)
                            EntityProfileRepository.deserializeProfileData(ep).getProfileData())
                .toList()
            : Collections.emptyList();
    return new ResultList<>(
        tableProfiles, startTs.toString(), endTs.toString(), tableProfiles.size());
  }

  public ResultList<ColumnProfile> getColumnProfiles(
      String fqn,
      Long startTs,
      Long endTs,
      Authorizer authorizer,
      SecurityContext securityContext) {
    List<EntityProfile> entityProfiles;
    List<ColumnProfile> columnProfiles;
    entityProfiles =
        JsonUtils.readObjects(
            daoCollection
                .profilerDataTimeSeriesDao()
                .listBetweenTimestampsByOrder(
                    fqn,
                    TABLE_COLUMN_PROFILE_EXTENSION,
                    startTs,
                    endTs,
                    EntityTimeSeriesDAO.OrderBy.DESC),
            EntityProfile.class);
    columnProfiles =
        entityProfiles != null
            ? entityProfiles.stream()
                .map(
                    ep ->
                        (ColumnProfile)
                            EntityProfileRepository.deserializeProfileData(ep).getProfileData())
                .toList()
            : Collections.emptyList();
    ResultList<ColumnProfile> columnProfileResultList =
        new ResultList<>(
            columnProfiles, startTs.toString(), endTs.toString(), columnProfiles.size());

    // Mask the PII data
    columnProfileResultList.setData(
        PIIMasker.getColumnProfile(
            fqn, columnProfileResultList.getData(), authorizer, securityContext));
    EntityProfileRepository.maskCategoryValues(
        FullyQualifiedName.getTableFQN(fqn),
        columnProfileResultList.getData(),
        authorizer,
        securityContext);

    return columnProfileResultList;
  }

  public ResultList<SystemProfile> getSystemProfiles(String fqn, Long startTs, Long endTs) {
    List<EntityProfile> entityProfiles;
    List<SystemProfile> systemProfiles;
    entityProfiles =
        JsonUtils.readObjects(
            daoCollection
                .profilerDataTimeSeriesDao()
                .listBetweenTimestampsByOrder(
                    fqn,
                    SYSTEM_PROFILE_EXTENSION,
                    startTs,
                    endTs,
                    EntityTimeSeriesDAO.OrderBy.DESC),
            EntityProfile.class);

    systemProfiles =
        entityProfiles != null
            ? entityProfiles.stream()
                .map(
                    ep ->
                        (SystemProfile)
                            EntityProfileRepository.deserializeProfileData(ep).getProfileData())
                .toList()
            : Collections.emptyList();
    return new ResultList<>(
        systemProfiles, startTs.toString(), endTs.toString(), systemProfiles.size());
  }

  private void setColumnProfile(
      String tableFqn,
      List<Column> columnList,
      Authorizer authorizer,
      SecurityContext securityContext) {
    List<Column> flattenedColumns = EntityUtil.getFlattenedEntityField(columnList);
    if (flattenedColumns.isEmpty()) {
      return;
    }

    Map<String, EntityProfile> latestProfilesByColumn =
        batchFetchLatestColumnProfiles(flattenedColumns);
    for (Column column : flattenedColumns) {
      ColumnProfile columnProfile = null;
      EntityProfile entityProfile =
          latestProfilesByColumn.get(FullyQualifiedName.buildHash(column.getFullyQualifiedName()));
      if (entityProfile != null) {
        columnProfile =
            (ColumnProfile)
                EntityProfileRepository.deserializeProfileData(entityProfile).getProfileData();
      }
      column.setProfile(columnProfile);
    }
    EntityProfileRepository.maskCategoryValues(
        tableFqn,
        flattenedColumns.stream().map(Column::getProfile).toList(),
        authorizer,
        securityContext);
  }

  private Map<String, EntityProfile> batchFetchLatestColumnProfiles(List<Column> columns) {
    Map<String, EntityProfile> latestProfiles = new HashMap<>();
    if (columns == null || columns.isEmpty()) {
      return latestProfiles;
    }

    List<String> columnFqns =
        columns.stream()
            .map(Column::getFullyQualifiedName)
            .filter(fqn -> !nullOrEmpty(fqn))
            .distinct()
            .toList();
    if (columnFqns.isEmpty()) {
      return latestProfiles;
    }

    List<TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.LatestExtensionRecord> records =
        daoCollection
            .profilerDataTimeSeriesDao()
            .getLatestExtensionsBatch(columnFqns, TABLE_COLUMN_PROFILE_EXTENSION);

    for (TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.LatestExtensionRecord record : records) {
      EntityProfile entityProfile = JsonUtils.readValue(record.json(), EntityProfile.class);
      if (entityProfile != null) {
        latestProfiles.put(record.entityFQNHash(), entityProfile);
      }
    }
    return latestProfiles;
  }

  public Table getLatestTableProfile(
      String fqn,
      boolean includeColumnProfile,
      Authorizer authorizer,
      SecurityContext securityContext) {
    Table table;
    try (var ignored = phase("tableProfileLatestFind")) {
      table = findByName(fqn, ALL);
    }

    EntityProfile entityProfile;
    try (var ignored = phase("tableProfileLatestLoadTableProfile")) {
      entityProfile =
          JsonUtils.readValue(
              daoCollection
                  .profilerDataTimeSeriesDao()
                  .getLatestExtension(table.getFullyQualifiedName(), TABLE_PROFILE_EXTENSION),
              EntityProfile.class);
    }

    if (entityProfile == null) {
      table.setProfile(null);
    } else {
      TableProfile tableProfile =
          (TableProfile)
              EntityProfileRepository.deserializeProfileData(entityProfile).getProfileData();
      table.setProfile(tableProfile);
    }

    if (includeColumnProfile) {
      try (var ignored = phase("tableProfileLatestLoadColumnProfiles")) {
        setColumnProfile(fqn, table.getColumns(), authorizer, securityContext);
      }
    }

    try (var ignored = phase("tableProfileLatestPopulateFieldTags")) {
      // Always populate field tags; the masking strategy decides what to do with them
      populateEntityFieldTags(entityType, table.getColumns(), table.getFullyQualifiedName(), true);
    }

    try (var ignored = phase("tableProfileLatestMaskPII")) {
      List<Column> maskedColumns =
          PIIMasker.getTableProfile(fqn, table.getColumns(), authorizer, securityContext);
      table.setColumns(maskedColumns);
    }
    return table;
  }

  public Table addCustomMetric(UUID tableId, CustomMetric customMetric) {
    // Validate the request content
    Table table = find(tableId, NON_DELETED);

    String customMetricName = customMetric.getName();
    String customMetricColumnName = customMetric.getColumnName();
    String extensionType =
        customMetricColumnName != null ? TABLE_COLUMN_EXTENSION : TABLE_EXTENSION;
    String extension = CUSTOM_METRICS_EXTENSION + extensionType + "." + customMetricName;

    // Validate the column name exists in the table
    if (customMetricColumnName != null) {
      validateColumn(table, customMetricColumnName);
    }

    CustomMetric storedCustomMetrics = getCustomMetric(table, extension);
    if (storedCustomMetrics != null) {
      storedCustomMetrics.setExpression(customMetric.getExpression());
    }

    daoCollection
        .entityExtensionDAO()
        .insert(table.getId(), extension, "customMetric", JsonUtils.pojoToJson(customMetric));
    // return the newly created/updated custom metric only
    setFieldsInternal(table, new Fields(Set.of(CUSTOM_METRICS, COLUMN_FIELD)));
    return table;
  }

  public Table deleteCustomMetric(UUID tableId, String columnName, String metricName) {
    // Validate the request content
    Table table = find(tableId, NON_DELETED);
    if (columnName != null) validateColumn(table, columnName);

    // Get unique entity extension and delete data from DB
    String extensionType = columnName != null ? TABLE_COLUMN_EXTENSION : TABLE_EXTENSION;
    String extension = CUSTOM_METRICS_EXTENSION + extensionType + "." + metricName;
    daoCollection.entityExtensionDAO().delete(tableId, extension);

    // return the newly created/updated custom metric only
    setFieldsInternal(table, new Fields(Set.of(CUSTOM_METRICS, COLUMN_FIELD)));
    return table;
  }

  // An unresolved model column can still contribute labels through the stored data model.
  private List<HeldTerm> holdUnapprovedModelTerms(Table table, DataModel dataModel) {
    final Map<String, List<TagLabel>> stored = glossaryTagsByTarget(table);
    // Unresolved annotations have no stored target that could already carry the term.
    stored.remove(null);
    final Map<String, Set<String>> held =
        ApprovedGlossaryTermGuard.heldTermHashesByTarget(
            modelTagsByTarget(table, dataModel), stored);
    List<HeldTerm> heldTerms = new ArrayList<>();
    if (!held.isEmpty()) {
      dataModel.setTags(
          takeHeld(heldTerms, table.getFullyQualifiedName(), dataModel.getTags(), held));
      for (Column modelColumn : listOrEmpty(dataModel.getColumns())) {
        final String target = modelColumnTargetFqn(table, modelColumn);
        modelColumn.setTags(takeHeld(heldTerms, target, modelColumn.getTags(), held));
      }
    }
    return heldTerms;
  }

  private static List<TagLabel> takeHeld(
      List<HeldTerm> heldTerms, String target, List<TagLabel> tags, Map<String, Set<String>> held) {
    List<TagLabel> remaining = new ArrayList<>(listOrEmpty(tags));
    final List<TagLabel> taken = ApprovedGlossaryTermGuard.takeTerms(remaining, held.get(target));
    if (target != null) {
      taken.forEach(label -> heldTerms.add(new HeldTerm(target, label)));
    }
    return tags == null && remaining.isEmpty() ? null : remaining;
  }

  // ADR:2026-12-17-a-column-update-reserves-exact-names-before-case-only-renames
  private static Optional<Column> storedColumn(Table table, Column modelColumn) {
    final List<Column> columns = listOrEmpty(table.getColumns());
    final Optional<Column> exact =
        columns.stream()
            .filter(column -> column.getName().equals(modelColumn.getName()))
            .findFirst();
    return exact.or(
        () -> {
          final List<Column> candidates =
              columns.stream()
                  .filter(column -> EntityUtil.columnNameMatch.test(column, modelColumn))
                  .limit(2)
                  .toList();
          return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
        });
  }

  private static String modelColumnTargetFqn(Table table, Column modelColumn) {
    return storedColumn(table, modelColumn).map(Column::getFullyQualifiedName).orElse(null);
  }

  // Group unresolved labels under null so the same approval check covers them in one batch.
  private static Map<String, List<TagLabel>> modelTagsByTarget(Table table, DataModel dataModel) {
    Map<String, List<TagLabel>> tagsByTarget = new HashMap<>();
    tagsByTarget.put(
        table.getFullyQualifiedName(), new ArrayList<>(listOrEmpty(dataModel.getTags())));
    for (Column modelColumn : listOrEmpty(dataModel.getColumns())) {
      final List<TagLabel> tags = listOrEmpty(modelColumn.getTags());
      if (!tags.isEmpty()) {
        final String target = modelColumnTargetFqn(table, modelColumn);
        tagsByTarget.computeIfAbsent(target, ignored -> new ArrayList<>()).addAll(tags);
      }
    }
    return tagsByTarget;
  }

  /**
   * The whole stored row, with the fields {@link #addDataModel} merges into set on it. addDataModel
   * writes the entire row back with {@code dao.update}, so it cannot start from {@code get()}: that
   * nulls every field not requested, and the write then deleted them, schemaDefinition among them.
   */
  private Table getWholeStoredTable(UUID tableId) {
    final Fields fields =
        getFields(Set.of(FIELD_OWNERS, FIELD_TAGS, COLUMN_FIELD, TABLE_CONSTRAINTS_FIELD));
    final Table table = setFieldsInternal(find(tableId, NON_DELETED, false), fields);
    setInheritedFields(table, fields);
    return table;
  }

  /**
   * addDataModel used to drop schemaDefinition while the row kept the sourceHash of the request
   * that carried it. Such a row takes the full update, so the next ingestion run writes it back.
   */
  @Override
  protected boolean hasLostSourceFields(Table stored, Table incoming) {
    return !nullOrEmpty(incoming.getSchemaDefinition())
        && nullOrEmpty(stored.getSchemaDefinition());
  }

  @Transaction
  public Table addDataModel(UUID tableId, DataModel dataModel, String updatedBy) {
    Table table = getWholeStoredTable(tableId);
    List<HeldTerm> heldTerms = holdUnapprovedModelTerms(table, dataModel);
    authorizeModelTags(table, dataModel, updatedBy);

    // Update the sql fields only if correct value is present
    if (dataModel.getRawSql() == null || dataModel.getRawSql().isBlank()) {
      if (table.getDataModel() != null
          && (table.getDataModel().getRawSql() != null
              && !table.getDataModel().getRawSql().isBlank())) {
        dataModel.setRawSql(table.getDataModel().getRawSql());
      }
    }

    if ((dataModel.getSql() == null || dataModel.getSql().isBlank())
        && table.getDataModel() != null
        && (table.getDataModel().getSql() != null && !table.getDataModel().getSql().isBlank())) {
      dataModel.setSql(table.getDataModel().getSql());
    }

    table.withDataModel(dataModel);

    // Carry forward the table owners from the model to table entity, if empty
    if (nullOrEmpty(table.getOwners())) {
      storeOwners(table, dataModel.getOwners());
    }

    List<TagLabel> mergedTableTags =
        mergeTagsWithIncomingPrecedence(table.getTags(), dataModel.getTags());
    deleteTagsPreservingCertification(table.getFullyQualifiedName());
    table.setTags(mergedTableTags);
    applyTags(table);

    List<String> updatedColumnFqns = new ArrayList<>();
    for (Column modelColumn : listOrEmpty(dataModel.getColumns())) {
      Column stored = storedColumn(table, modelColumn).orElse(null);
      if (stored == null) {
        continue;
      }
      List<TagLabel> mergedColumnTags =
          mergeTagsWithIncomingPrecedence(stored.getTags(), modelColumn.getTags());
      if (stored.getFullyQualifiedName() != null) {
        stored.setTags(mergedColumnTags);
        updatedColumnFqns.add(stored.getFullyQualifiedName());
      }
    }
    if (!updatedColumnFqns.isEmpty()) {
      daoCollection.tagUsageDAO().deleteShownTagsByTargets(updatedColumnFqns);
    }
    applyColumnTags(table.getColumns());
    dao.update(table.getId(), table.getFullyQualifiedName(), serializeForStorage(table));
    storePendingGlossaryTerms(heldTerms, updatedBy);
    // addDataModel bypasses the EntityRepository.update() path, so invalidateCachesAfterStore
    // never runs. Drop every cached variant manually so the next GET rebuilds with the freshly
    // merged tags/dataModel instead of stale pre-merge JSON. It also bypasses postUpdate, which is
    // normally what triggers the RDF snapshot write — trigger it explicitly so the tags merged
    // above (entity- and column-level) actually reach RDF.
    EntityRepository.invalidateCacheForEntity(
        entityType, table.getId(), table.getFullyQualifiedName());
    RdfUpdater.updateEntity(table);
    // Skipping postUpdate skips the search update as well: rebuild the table's document from the
    // merged row, so that its tags, owners and column tags show the model.
    searchRepository.updateEntity(table.getEntityReference());
    setFieldsInternal(table, new Fields(Set.of(FIELD_OWNERS), FIELD_OWNERS));
    setFieldsInternal(table, new Fields(Set.of(FIELD_TAGS), FIELD_TAGS));
    return table;
  }

  /**
   * Refuses a model whose tags change labels the writer may not change. The model is written outside
   * the update pipeline, so it makes the pipeline's label check here, on the tags it would merge.
   */
  private void authorizeModelTags(Table stored, DataModel model, String updatedBy) {
    Table merged = JsonUtils.deepCopy(stored, Table.class);
    merged.setTags(mergeTagsWithIncomingPrecedence(stored.getTags(), model.getTags()));
    for (Column modelColumn : listOrEmpty(model.getColumns())) {
      storedColumn(merged, modelColumn)
          .ifPresent(
              column ->
                  column.setTags(
                      mergeTagsWithIncomingPrecedence(column.getTags(), modelColumn.getTags())));
    }
    authorizeTagWrite(
        stored,
        merged,
        ChangeActor.recorded(updatedBy, ImpersonationContext.getImpersonatedBy()),
        JsonPatchUtils.StoredLabels.REPLACED);
  }

  // TableUpdater.entitySpecificUpdate keeps the stored data model when a write sends none.
  @Override
  protected Table keptByUpdater(Table original, Table updated) {
    boolean keepsModel = updated.getDataModel() == null && original.getDataModel() != null;
    return keepsModel
        ? JsonUtils.deepCopy(updated, Table.class).withDataModel(original.getDataModel())
        : updated;
  }

  @Override
  public void prepare(Table table, boolean update) {
    DatabaseUtil.validateTableSharding(table);
    var schema = (DatabaseSchema) getCachedParentOrLoad(table.getDatabaseSchema(), "", ALL);
    table
        .withDatabaseSchema(schema.getEntityReference())
        .withDatabase(schema.getDatabase())
        .withService(schema.getService())
        .withServiceType(schema.getServiceType());

    if (table.getTableSharding() != null) {
      var source = table.getTableSharding().getRepresentative();
      if (!source.getDatabaseName().equals(table.getDatabase().getName())
          || !source.getSchemaName().equals(schema.getName())) {
        throw new IllegalArgumentException(
            "Shard representative must belong to the table database and schema");
      }
    }

    // For create operations (update=false), validate constraints immediately.
    // For update operations (PATCH/PUT), constraint validation happens in updateTableConstraints()
    // where we have access to both original and updated entities to properly detect removed
    // columns.
    if (!update) {
      validateTableConstraints(table, Collections.emptySet(), Collections.emptyList());
    }
  }

  /**
   * Detect columns that exist in the original table but not in the updated table.
   * This method accepts both entities as parameters to avoid redundant DB lookups.
   *
   * <p>This also handles null entries in the updated column list (e.g. from JSON patch "remove"
   * operations): null columns are excluded via filter(Objects::nonNull), so original columns
   * at those positions are correctly identified as removed. Any remaining null entries are
   * cleaned up as a side effect.
   */
  private Set<String> detectRemovedColumns(Table origTable, Table updatedTable) {
    Set<String> removedColumnNames = new HashSet<>();

    if (origTable == null || origTable.getColumns() == null || updatedTable.getColumns() == null) {
      return removedColumnNames;
    }

    List<Column> originalColumns = origTable.getColumns();
    List<Column> updatedColumns = updatedTable.getColumns();

    // Get column names from updated table (excluding any nulls) - use lowercase for
    // case-insensitive comparison
    Set<String> updatedColumnNamesLower =
        updatedColumns.stream()
            .filter(Objects::nonNull)
            .map(col -> col.getName().toLowerCase())
            .collect(Collectors.toSet());

    // Find columns that exist in original but not in updated (these are removed)
    // Use case-insensitive comparison, but store the original column name
    for (Column originalColumn : originalColumns) {
      if (originalColumn != null
          && !updatedColumnNamesLower.contains(originalColumn.getName().toLowerCase())) {
        removedColumnNames.add(originalColumn.getName());
        LOG.debug(
            "Detected removed column '{}' (not found in updated column list)",
            originalColumn.getName());
      }
    }

    // Clean up any null columns from the updated list as a side effect
    if (updatedColumns.stream().anyMatch(Objects::isNull)) {
      List<Column> cleanedColumns =
          updatedColumns.stream().filter(Objects::nonNull).collect(Collectors.toList());
      updatedTable.setColumns(cleanedColumns);
      LOG.debug(
          "Cleaned {} null columns from table. Removed columns: {}, Remaining columns: {}",
          updatedColumns.size() - cleanedColumns.size(),
          removedColumnNames,
          cleanedColumns.size());
    }

    return removedColumnNames;
  }

  private void cleanupConstraintsForRemovedColumns(Table table, Set<String> removedColumnNames) {
    if (nullOrEmpty(table.getTableConstraints()) || removedColumnNames.isEmpty()) {
      return;
    }

    List<TableConstraint> originalConstraints = table.getTableConstraints();
    List<TableConstraint> cleanedConstraints = new ArrayList<>();

    for (TableConstraint constraint : originalConstraints) {
      TableConstraint cleanedConstraint =
          processConstraintForRemovedColumns(constraint, removedColumnNames);
      if (cleanedConstraint != null) {
        cleanedConstraints.add(cleanedConstraint);
      }
    }

    table.setTableConstraints(cleanedConstraints);
    LOG.debug(
        "Constraint cleanup completed. Original constraints: {}, Final constraints: {}",
        originalConstraints.size(),
        cleanedConstraints.size());
  }

  private TableConstraint processConstraintForRemovedColumns(
      TableConstraint constraint, Set<String> removedColumnNames) {
    if (constraint == null || nullOrEmpty(constraint.getColumns())) {
      return constraint;
    }

    // Create lowercase set of removed column names for case-insensitive comparison
    Set<String> removedColumnNamesLower =
        removedColumnNames.stream().map(String::toLowerCase).collect(Collectors.toSet());

    boolean hasRemovedColumns =
        constraint.getColumns().stream()
            .anyMatch(col -> removedColumnNamesLower.contains(col.toLowerCase()));

    if (hasRemovedColumns) {
      List<String> removedFromConstraint =
          constraint.getColumns().stream()
              .filter(col -> removedColumnNamesLower.contains(col.toLowerCase()))
              .collect(Collectors.toList());
      LOG.debug(
          "Removing {} constraint as it references removed columns: {}. Full constraint columns: {}",
          constraint.getConstraintType(),
          removedFromConstraint,
          constraint.getColumns());
      return null;
    }
    return constraint;
  }

  // Tables that refer to a removed column would keep a constraint nothing can satisfy. They are
  // found through the RELATED_TO link a foreign key leaves, soft-deleted ones included so that a
  // later restore finds nothing stale.
  private void removeConstraintsReferringTo(Table table, Set<String> removedColumns) {
    if (removedColumns.isEmpty()) {
      return;
    }
    List<EntityReference> referrers =
        findFrom(table.getId(), TABLE, Relationship.RELATED_TO, TABLE, ALL);
    for (EntityReference referrer : referrers) {
      if (!referrer.getId().equals(table.getId())) {
        dropConstraintsReferringTo(referrer.getId(), table, removedColumns);
      }
    }
  }

  private void dropConstraintsReferringTo(
      UUID referrerId, Table table, Set<String> removedColumns) {
    dropStoredConstraints(
        referrerId,
        table.getUpdatedBy(),
        constraint ->
            refersToRemovedColumn(constraint, table.getFullyQualifiedName(), removedColumns),
        "removed column(s) " + removedColumns + " of table " + table.getFullyQualifiedName());
  }

  /**
   * Issue #25491: a hard delete sweeps the table's RELATED_TO edges but not the tableConstraints
   * JSON of the tables that referred to it, leaving foreign keys dangling on a table that no
   * longer exists — and unlinking such a key later failed on the missing table, blocking every
   * write to the referring table. ADR:2026-12-12-hard-deleting-a-table-drops-the-foreign-keys-that-referred-to-it
   * The single delete runs this in its cleanup transaction; the bulk cascade runs it per chunk,
   * before the chunk's reference sweep, and skips referrers the same cascade is deleting.
   */
  private void dropConstraintsReferringToDeletedTable(
      String deletedBy, Table table, Set<UUID> referrersBeingDeleted) {
    List<EntityReference> referrers =
        findFrom(table.getId(), TABLE, Relationship.RELATED_TO, TABLE, ALL);
    for (EntityReference referrer : referrers) {
      if (!referrer.getId().equals(table.getId())
          && !referrersBeingDeleted.contains(referrer.getId())) {
        dropStoredConstraints(
            referrer.getId(),
            deletedBy,
            constraint -> refersToTable(constraint, table.getFullyQualifiedName()),
            "the deleted table " + table.getFullyQualifiedName());
      }
    }
  }

  /**
   * Drops the stored constraints of a referring table that {@code stale} rejects, through the same
   * PATCH path a user edit takes, so the relationships and the search document follow the JSON.
   */
  private void dropStoredConstraints(
      UUID referrerId, String updatedBy, Predicate<TableConstraint> stale, String reason) {
    Table original = get(null, referrerId, getFields(TABLE_CONSTRAINTS_FIELD), ALL, false);
    List<TableConstraint> stored = listOrEmpty(original.getTableConstraints());
    List<TableConstraint> kept =
        stored.stream()
            .filter(constraint -> !stale.test(constraint))
            .collect(Collectors.toCollection(ArrayList::new));
    if (kept.size() < stored.size()) {
      Table updated = JsonUtils.deepCopy(original, Table.class).withTableConstraints(kept);
      updated.setUpdatedBy(updatedBy);
      updated.setUpdatedAt(System.currentTimeMillis());
      EntityUpdater updater = getUpdater(original, updated, Operation.PATCH, null);
      updater.setPatchedFields(Set.of(TABLE_CONSTRAINTS_FIELD));
      updater.update();
      LOG.info(
          "Removed {} constraint(s) of table {} that referred to {}",
          stored.size() - kept.size(),
          original.getFullyQualifiedName(),
          reason);
    }
  }

  private static boolean refersToTable(TableConstraint constraint, String tableFqn) {
    return listOrEmpty(constraint.getReferredColumns()).stream()
        .anyMatch(column -> FullyQualifiedName.getParentFQN(column).equals(tableFqn));
  }

  private static boolean refersToRemovedColumn(
      TableConstraint constraint, String tableFqn, Set<String> removedColumns) {
    return listOrEmpty(constraint.getReferredColumns()).stream()
        .filter(column -> FullyQualifiedName.getParentFQN(column).equals(tableFqn))
        .anyMatch(
            column ->
                removedColumns.stream()
                    .anyMatch(name -> name.equalsIgnoreCase(getColumnName(column))));
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("service");
  }

  @Override
  protected List<StoredParentReference<Table>> getStoredParentReferences() {
    return STORED_PARENT_REFERENCES;
  }

  @Override
  protected ObjectNode storageJsonNode(Table table) {
    ObjectNode node = super.storageJsonNode(table);
    stripColumnTags(node.get("columns"));
    return node;
  }

  private void stripColumnTags(JsonNode columnsNode) {
    if (!(columnsNode instanceof ArrayNode columnArray)) {
      return;
    }
    for (JsonNode column : columnArray) {
      if (!(column instanceof ObjectNode columnNode)) {
        continue;
      }
      columnNode.remove("tags");
      stripColumnTags(columnNode.get("children"));
    }
  }

  @Override
  public void storeEntity(Table table, boolean update) {
    store(table, update);
    // Store ER relationships based on table constraints
    addConstraintRelationship(table, table.getTableConstraints());
  }

  @Override
  public void storeEntities(List<Table> tables) {
    storeMany(tables);
  }

  @Override
  protected List<Column> getColumnsForExtensionPersistence(Table entity) {
    return entity.getColumns();
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Table> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Table::getId).toList();
    deleteToMany(ids, Entity.TABLE, Relationship.CONTAINS, Entity.DATABASE_SCHEMA);
    deleteFromMany(ids, Entity.TABLE, Relationship.RELATED_TO, Entity.TABLE);

    List<String> columnFqns = new ArrayList<>();
    for (Table table : entities) {
      collectColumnFqns(table.getColumns(), columnFqns);
    }
    if (!columnFqns.isEmpty()) {
      daoCollection.tagUsageDAO().deleteShownTagsByTargets(columnFqns);
    }
  }

  private void collectColumnFqns(List<Column> columns, List<String> columnFqns) {
    if (columns == null || columns.isEmpty()) {
      return;
    }
    for (Column column : columns) {
      if (column.getFullyQualifiedName() != null) {
        columnFqns.add(column.getFullyQualifiedName());
      }
      if (column.getChildren() != null) {
        collectColumnFqns(column.getChildren(), columnFqns);
      }
    }
  }

  @Override
  public void storeRelationships(Table table) {
    // Add relationship from database to table
    addRelationship(
        table.getDatabaseSchema().getId(),
        table.getId(),
        DATABASE_SCHEMA,
        TABLE,
        Relationship.CONTAINS);
  }

  @Override
  protected void storeEntitySpecificRelationshipsForMany(List<Table> entities) {
    List<CollectionDAO.EntityRelationshipObject> relationships = new ArrayList<>();
    for (Table table : entities) {
      if (table.getDatabaseSchema() == null || table.getDatabaseSchema().getId() == null) {
        continue;
      }
      relationships.add(
          newRelationship(
              table.getDatabaseSchema().getId(),
              table.getId(),
              DATABASE_SCHEMA,
              TABLE,
              Relationship.CONTAINS));
    }
    // Re-add the FK/ER (RELATED_TO) edges that clearEntitySpecificRelationshipsForMany removed. The
    // single-entity store path does this via storeEntity() -> addConstraintRelationship(); the bulk
    // path (recursive CSV import, bulk create) only restored CONTAINS, so a table's foreign-key
    // relationship disappeared even though its tableConstraints JSON was preserved.
    relationships.addAll(buildConstraintRelationships(entities));
    bulkInsertRelationships(relationships);
  }

  /**
   * Build the FK RELATED_TO edges for a batch of tables, folded into the caller's bulk insert (no
   * per-foreign-key lookup or insert). A referred table that is not persisted yet (e.g. created in a
   * later bulk chunk) is skipped rather than failing the whole request.
   */
  private List<CollectionDAO.EntityRelationshipObject> buildConstraintRelationships(
      List<Table> entities) {
    Map<UUID, Set<String>> referredByTable = collectReferredTables(entities);
    if (referredByTable.isEmpty()) {
      return List.of();
    }
    Map<String, UUID> fqnToId = resolveTableIds(entities, referredByTable);
    List<CollectionDAO.EntityRelationshipObject> edges = new ArrayList<>();
    referredByTable.forEach(
        (fromId, referredFqns) ->
            referredFqns.stream()
                .map(fqnToId::get)
                .filter(Objects::nonNull)
                .forEach(
                    toId ->
                        edges.add(
                            newRelationship(fromId, toId, TABLE, TABLE, Relationship.RELATED_TO))));
    return edges;
  }

  /** Referred parent-table FQNs per table, deduplicated (a composite FK yields one entry). */
  private Map<UUID, Set<String>> collectReferredTables(List<Table> entities) {
    Map<UUID, Set<String>> referredByTable = new HashMap<>();
    for (Table table : entities) {
      Set<String> referredFqns =
          listOrEmpty(table.getTableConstraints()).stream()
              .flatMap(constraint -> listOrEmpty(constraint.getReferredColumns()).stream())
              .map(FullyQualifiedName::getParentFQN)
              .collect(Collectors.toSet());
      if (!referredFqns.isEmpty()) {
        referredByTable.put(table.getId(), referredFqns);
      }
    }
    return referredByTable;
  }

  /**
   * Resolve referred table ids from the batch first and query only the rest, since a recursive
   * import usually carries the referred table in the same batch (no need to reload its JSON).
   */
  private Map<String, UUID> resolveTableIds(
      List<Table> batch, Map<UUID, Set<String>> referredByTable) {
    Set<String> wanted =
        referredByTable.values().stream().flatMap(Set::stream).collect(Collectors.toSet());
    Map<String, UUID> fqnToId = new HashMap<>();
    batch.stream()
        .filter(table -> wanted.contains(table.getFullyQualifiedName()))
        .forEach(table -> fqnToId.put(table.getFullyQualifiedName(), table.getId()));
    List<String> missing = wanted.stream().filter(fqn -> !fqnToId.containsKey(fqn)).toList();
    if (!missing.isEmpty()) {
      findByNames(missing, ALL)
          .forEach(table -> fqnToId.put(table.getFullyQualifiedName(), table.getId()));
    }
    return fqnToId;
  }

  @Override
  public EntityUpdater getUpdater(
      Table original, Table updated, Operation operation, ChangeSource changeSource) {
    return new TableUpdater(original, updated, operation, changeSource);
  }

  @Override
  public void applyTags(Table table) {
    // Add table level tags by adding tag to table relationship
    super.applyTags(table);
    applyColumnTags(table.getColumns());
  }

  @Override
  @Transaction
  protected void applyTagsToEntities(List<Table> entities) {
    super.applyTagsToEntities(entities);

    if (entities.isEmpty()) {
      return;
    }

    Map<String, List<TagLabel>> columnTagsByTarget = new LinkedHashMap<>();
    for (Table table : entities) {
      collectColumnTags(table.getColumns(), columnTagsByTarget);
    }
    applyTagsBatch(columnTagsByTarget);
  }

  @Override
  protected EntityReference getParentReference(Table entity) {
    return entity.getDatabaseSchema();
  }

  /** Only reached on hard delete, so soft-deleted tables keep serving their satellite data. */
  @Override
  protected void entitySpecificCleanup(String deletedBy, Table table) {
    cleanupTable(deletedBy, table, Set.of());
  }

  /**
   * The bulk cascade runs this hook per chunk, before the chunk's reference sweep, so a referrer
   * the same cascade is deleting would be PATCHed right before its row is deleted. Referrers in
   * the batch are skipped: the cascade deletes them and sweeps their edges anyway.
   */
  @Override
  protected void bulkEntitySpecificCleanup(List<Table> entities, String deletedBy) {
    Set<UUID> deleting = entities.stream().map(Table::getId).collect(Collectors.toSet());
    for (Table table : entities) {
      cleanupTable(deletedBy, table, deleting);
    }
  }

  private void cleanupTable(String deletedBy, Table table, Set<UUID> referrersBeingDeleted) {
    daoCollection.entityExtensionTimeSeriesDao().deleteSystemProfileScans(table.getId().toString());
    deleteResidualTestCases(table, deletedBy);
    deleteResidualExecutableTestSuite(table, deletedBy);
    dropConstraintsReferringToDeletedTable(deletedBy, table, referrersBeingDeleted);
  }

  @Override
  protected void postRestore(Table table) {
    super.postRestore(table);
    refreshOntologyBindings(table);
  }

  private void refreshOntologyBindings(Table table) {
    PostCommitActionQueue.runOrDefer(
        () -> OntologyTermSearch.bindingsChanged(table.getEntityReference()));
  }

  /**
   * The profiler purge runs here rather than in {@link #entitySpecificCleanup}, which executes
   * inside the delete transaction: a table with a long profiling history can own millions of
   * profiler rows, and draining them inline holds every row lock for the life of the request. Two
   * ordering properties keep that safe, and they cover different failures. Running after the delete
   * has committed means a rolled-back delete can never purge a live table's history, since those
   * rows legitimately predate the attempt. Bounding the purge to profiles recorded at or before the
   * delete means it cannot touch a successor table created at the same FQN, whose profiles are all
   * recorded later -- see {@link TimeSeriesDAOs.ProfilerDataTimeSeriesDAO#deleteTableProfilerData}.
   */
  @Override
  protected void postDelete(Table table, boolean hardDelete) {
    super.postDelete(table, hardDelete);
    refreshOntologyBindings(table);
    if (hardDelete) {
      long deletedAt = System.currentTimeMillis();
      AsyncService.getInstance()
          .executeDatabaseTask(
              DatabaseOperation.PROFILER_CLEANUP,
              "profiler-purge:" + table.getFullyQualifiedName(),
              () -> deleteProfilerData(table, deletedAt));
    }
  }

  /**
   * profiler_data_time_series is keyed by FQN hash rather than by table id, so rows left behind by
   * a hard delete are silently adopted by the next table created with the same FQN. Table and
   * system profiles are stored under the table FQN; column profiles under each (possibly nested)
   * column FQN, which is why those need a descendant purge.
   */
  private void deleteProfilerData(Table table, long deletedAt) {
    String tableFqn = table.getFullyQualifiedName();
    try {
      int deleted =
          daoCollection.profilerDataTimeSeriesDao().deleteTableProfilerData(tableFqn, deletedAt);
      if (deleted > 0) {
        LOG.info("Purged {} profiler row(s) for hard-deleted table {}", deleted, tableFqn);
      }
    } catch (RuntimeException exception) {
      LOG.error(
          "Failed to purge profiler data for hard-deleted table {}. "
              + "The orphaned time-series cleanup will reclaim it unless the FQN is reused.",
          tableFqn,
          exception);
    }
  }

  /**
   * Safety net for the table hard-delete cascade. The normal flow goes
   * {@code table -> executable test suite -> test cases} via CONTAINS relationships, but if that
   * chain is broken (legacy data, an earlier partial-failure cascade, or a test case linked only
   * to a logical suite) test cases keep pointing at the deleted table through {@code entityLink}.
   * Those orphans then break listing and search indexing. Here we explicitly delete any test case
   * whose {@code entityFQN} resolves under the table being deleted, going through the standard
   * delete path so test case results, resolution status, and search docs are also cleaned up.
   */
  private void deleteResidualTestCases(Table table, String deletedBy) {
    String tableFqn = table.getFullyQualifiedName();
    String likePrefix = LikeEscape.escape(tableFqn) + Entity.SEPARATOR + "%";
    List<String> testCaseIds = daoCollection.testCaseDAO().findIdsByEntityFQN(tableFqn, likePrefix);
    if (testCaseIds.isEmpty()) {
      return;
    }
    LOG.info("Deleting {} residual test case(s) linked to table {}", testCaseIds.size(), tableFqn);
    for (String testCaseId : testCaseIds) {
      Entity.deleteEntity(deletedBy, Entity.TEST_CASE, UUID.fromString(testCaseId), true, true);
    }
  }

  private void deleteResidualExecutableTestSuite(Table table, String deletedBy) {
    List<CollectionDAO.EntityRelationshipRecord> records =
        daoCollection
            .relationshipDAO()
            .findTo(table.getId(), TABLE, Relationship.CONTAINS.ordinal(), TEST_SUITE);
    for (CollectionDAO.EntityRelationshipRecord record : records) {
      Entity.deleteEntity(deletedBy, TEST_SUITE, record.getId(), true, true);
    }
  }

  @Override
  protected String getInheritableFields() {
    return "owners,domains,retentionPeriod";
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    List<PropagationDescriptor> descriptors =
        new ArrayList<>(super.getSearchPropagationDescriptors());
    // A column entry carries what ColumnSearchIndex builds: its own tags and the glossary terms it
    // inherits from the table, and no data products. Propagating more is how table tags leaked onto
    // columns. ADR:2026-10-08-column-entries-carry-only-their-own-tags
    descriptors.add(
        new PropagationDescriptor(
                FIELD_TAGS, PropagationDescriptor.PropagationType.TAG_LABEL_LIST, null)
            .inheritedTermsOnlyFor(TABLE_COLUMN));
    descriptors.add(
        new PropagationDescriptor(
                FIELD_DATA_PRODUCTS,
                PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST,
                null)
            .skipping(TABLE_COLUMN));
    // Required so SearchRepository.requiresPropagation opens the gate on a cert-only PATCH;
    // the actual cascade onto child docs (test_case, test_case_result, test_case_resolution_status,
    // test_suite, column) is handled by SearchRepository.cascadeCertificationToChildren, not by
    // the generic descriptor-driven script.
    descriptors.add(
        new PropagationDescriptor(
            FIELD_CERTIFICATION, PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    return descriptors;
  }

  @Override
  protected void applyInheritance(Table entity, Fields fields, EntityInterface<?> parent) {
    inheritOwners(entity, fields, parent);
    inheritDomains(entity, fields, parent);
    inheritTags(entity, fields, parent);
    if (parent instanceof DatabaseSchema schema) {
      entity.withRetentionPeriod(
          entity.getRetentionPeriod() == null
              ? schema.getRetentionPeriod()
              : entity.getRetentionPeriod());
    }
  }

  @Override
  public EntityInterface<?> getParentEntity(Table entity, String fields) {
    return Entity.getEntity(entity.getDatabaseSchema(), fields, ALL);
  }

  @Override
  public void validateTags(Table entity) {
    super.validateTags(entity);
    validateColumnTags(entity.getColumns());
  }

  @Override
  public Fields getPolicyTagFields() {
    return getOnlySupportedFields("tags,columns,dataModel");
  }

  @Override
  public List<TagLabel> getAllTags(EntityInterface<?> entity) {
    return allTags((Table) entity);
  }

  /** The tags a tag condition on a table reads: its own, its columns' and its data model's. */
  public static List<TagLabel> allTags(Table table) {
    List<TagLabel> allTags = new ArrayList<>();
    EntityUtil.mergeTags(allTags, table.getTags());
    EntityUtil.mergeColumnTags(allTags, table.getColumns());
    if (table.getDataModel() != null) {
      EntityUtil.mergeTags(allTags, table.getDataModel().getTags());
      EntityUtil.mergeColumnTags(allTags, table.getDataModel().getColumns());
    }
    return allTags;
  }

  @Override
  public String exportToCsv(String name, String user, boolean recursive) throws IOException {
    return exportToCsv(name, user, recursive, null);
  }

  @Override
  public String exportToCsv(
      String name, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    // Validate table
    Table table = getByName(null, name, new Fields(allowedFields, "owners,domains,tags,columns"));
    return new TableCsv(table, user).exportCsv(listOf(table), callback);
  }

  /**
   * Export columns for a table, handling nested column structure
   */
  public void exportColumnsRecursively(Table table, CsvFile csvFile) {
    if (table.getColumns() != null && !table.getColumns().isEmpty()) {
      for (Column column : table.getColumns()) {
        addColumnRecord(csvFile, column, table.getFullyQualifiedName());
      }
    }
  }

  private void addColumnRecord(CsvFile csvFile, Column column, String tableFqn) {
    // Create a record with fields in the exact order matching headers in tableCsvDocumentation.json
    List<String> recordList = new ArrayList<>();

    // Basic entity fields
    addField(recordList, getLocalColumnName(tableFqn, column.getFullyQualifiedName())); // name
    addField(recordList, column.getDisplayName()); // displayName
    addField(recordList, column.getDescription()); // description

    // Fields that should be empty for columns
    addField(recordList, ""); // owner (empty for columns)

    // Column-specific fields that may have values
    addTagLabels(recordList, column.getTags()); // tags
    addGlossaryTerms(recordList, column.getTags()); // glossaryTerms

    // More fields that should be empty for columns
    addField(recordList, ""); // tiers (empty for columns)
    addField(recordList, ""); // certification (empty for columns)
    addField(recordList, ""); // retentionPeriod (empty for columns)
    addField(recordList, ""); // sourceUrl (empty for columns)
    addField(recordList, ""); // domain (empty for columns)
    addField(recordList, ""); // extension (empty for columns)

    // Metadata fields - IMPORTANT: These need to be in the same position for all entity types
    addField(recordList, "column"); // entityType
    addField(recordList, column.getFullyQualifiedName()); // fullyQualifiedName

    // Column data type fields - these should be added at the end
    addField(recordList, column.getDataTypeDisplay()); // column.dataTypeDisplay

    String dataTypeValue = column.getDataType() == null ? null : column.getDataType().value();
    String arrayDataTypeValue =
        column.getArrayDataType() == null ? null : column.getArrayDataType().value();

    if (ColumnDataType.ARRAY.value().equals(dataTypeValue) && arrayDataTypeValue == null) {
      throw new IllegalArgumentException(
          String.format(
              "Column %s has dataType=ARRAY but missing arrayDataType",
              column.getFullyQualifiedName()));
    }

    addField(recordList, dataTypeValue); // column.dataType
    addField(recordList, arrayDataTypeValue);
    addField(
        recordList,
        column.getDataLength() == null
            ? null
            : String.valueOf(column.getDataLength())); // column.dataLength

    // Add directly to the CSV file without using HierarchyCSVImporter
    // Since we've manually built the record in the correct order
    List<List<String>> records = csvFile.getRecords();
    if (records == null) {
      records = new ArrayList<>();
      csvFile.withRecords(records);
    }
    records.add(recordList);

    // Process child columns recursively
    if (column.getChildren() != null && !column.getChildren().isEmpty()) {
      for (Column childColumn : column.getChildren()) {
        addColumnRecord(csvFile, childColumn, tableFqn);
      }
    }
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
    Table table =
        getByName(
            null,
            name,
            new Fields(
                allowedFields, "owners,domains,tags,columns,database,service,databaseSchema"));
    return new TableCsv(table, user).importCsv(csv, dryRun, callback);
  }

  private void validateTableFQN(String fqn) {
    try {
      dao.existsByName(fqn);
    } catch (EntityNotFoundException e) {
      throw new IllegalArgumentException("Invalid table name " + fqn, e);
    }
  }

  private void validateColumnFQNs(List<JoinedWith> joinedWithList) {
    for (JoinedWith joinedWith : joinedWithList) {
      // Validate table
      String tableFQN = FullyQualifiedName.getTableFQN(joinedWith.getFullyQualifiedName());
      Table joinedWithTable = findByName(tableFQN, NON_DELETED);

      // Validate column
      ColumnUtil.validateColumnFQN(
          joinedWithTable.getColumns(), joinedWith.getFullyQualifiedName());
    }
  }

  /**
   * Updates join data in the database for an entity and a relation type. Currently, used pairs of ({@code entityFQN},
   * {@code entityRelationType}) are ({@link Table#getFullyQualifiedName()}, "table") and ({@link
   * Column#getFullyQualifiedName()}, "table.columns.column").
   *
   * <p>If for a field relation (any relation between {@code entityFQN} and a FQN from {@code joinedWithList}), after
   * combining the existing list of {@link DailyCount} with join data from {@code joinedWithList}, there are multiple
   * {@link DailyCount} with the {@link DailyCount#getDate()}, these will <bold>NOT</bold> be merged - the value of
   * {@link JoinedWith#getJoinCount()} will override the current value.
   */
  private void addJoinedWith(
      String date, String entityFQN, String entityRelationType, List<JoinedWith> joinedWithList) {
    // Use the column that comes alphabetically first as the from field and the other as to field.
    // This helps us keep the bidirectional relationship to a single row instead one row for
    // capturing relationship in each direction.
    //
    // One row like this     - fromColumn <--- joinedWith --> toColumn
    // Instead of additional - toColumn <--- joinedWith --> fromColumn
    for (JoinedWith joinedWith : joinedWithList) {
      String fromEntityFQN;
      String toEntityFQN;
      if (entityFQN.compareTo(joinedWith.getFullyQualifiedName()) < 0) {
        fromEntityFQN = entityFQN;
        toEntityFQN = joinedWith.getFullyQualifiedName();
      } else {
        fromEntityFQN = joinedWith.getFullyQualifiedName();
        toEntityFQN = entityFQN;
      }

      List<DailyCount> currentDailyCounts =
          Optional.ofNullable(
                  daoCollection
                      .fieldRelationshipDAO()
                      .find(
                          fromEntityFQN,
                          toEntityFQN,
                          entityRelationType,
                          entityRelationType,
                          Relationship.JOINED_WITH.ordinal()))
              .map(rethrowFunction(j -> JsonUtils.readObjects(j, DailyCount.class)))
              .orElse(List.of());

      DailyCount receivedDailyCount =
          new DailyCount().withCount(joinedWith.getJoinCount()).withDate(date);

      List<DailyCount> newDailyCounts =
          aggregateAndFilterDailyCounts(currentDailyCounts, receivedDailyCount);

      daoCollection
          .fieldRelationshipDAO()
          .upsert(
              fromEntityFQN,
              toEntityFQN,
              fromEntityFQN,
              toEntityFQN,
              entityRelationType,
              entityRelationType,
              Relationship.JOINED_WITH.ordinal(),
              "dailyCount",
              JsonUtils.pojoToJson(newDailyCounts));
    }
  }

  /**
   * Pure function that creates a new list of {@link DailyCount} by either adding the {@code newDailyCount} to the list
   * or, if there is already data for the date {@code newDailyCount.getDate()}, replace older count with the new one.
   * Ensures the following properties: all elements in the list have unique dates, all dates are not older than 30 days
   * from today, the list is ordered by date.
   */
  private List<DailyCount> aggregateAndFilterDailyCounts(
      List<DailyCount> currentDailyCounts, DailyCount newDailyCount) {
    Map<String, List<DailyCount>> joinCountByDay =
        Streams.concat(currentDailyCounts.stream(), Stream.of(newDailyCount))
            .collect(groupingBy(DailyCount::getDate));

    return joinCountByDay.entrySet().stream()
        .map(
            e -> {
              if (e.getKey().equals(newDailyCount.getDate())) return newDailyCount;
              else
                return new DailyCount()
                    .withDate(e.getKey())
                    .withCount(
                        e.getValue().stream()
                            .findFirst()
                            .orElseThrow(
                                () ->
                                    new IllegalStateException(
                                        "Collector.groupingBy created an empty grouping"))
                            .getCount());
            })
        .filter(inLast30Days())
        .sorted(
            ignoringComparator((dc1, dc2) -> RestUtil.compareDates(dc1.getDate(), dc2.getDate())))
        .collect(Collectors.toList());
  }

  private TableJoins getJoins(Table table) {
    String today = RestUtil.DATE_FORMAT.format(LocalDate.now());
    String todayMinus30Days = CommonUtil.getDateStringByOffset(RestUtil.DATE_FORMAT, today, -30);
    return new TableJoins()
        .withStartDate(todayMinus30Days)
        .withDayCount(30)
        .withColumnJoins(getColumnJoins(table))
        .withDirectTableJoins(getDirectTableJoins(table));
  }

  private List<JoinedWith> getDirectTableJoins(Table table) {
    // Pair<toTableFQN, List<DailyCount>>
    List<Pair<String, List<DailyCount>>> entityRelations =
        daoCollection
            .fieldRelationshipDAO()
            .listBidirectional(
                table.getFullyQualifiedName(),
                FIELD_RELATION_TABLE_TYPE,
                FIELD_RELATION_TABLE_TYPE,
                Relationship.JOINED_WITH.ordinal())
            .stream()
            .map(
                rethrowFunction(
                    er ->
                        Pair.of(
                            er.getMiddle(),
                            JsonUtils.readObjects(er.getRight(), DailyCount.class))))
            .toList();

    return entityRelations.stream()
        .map(
            er ->
                new JoinedWith()
                    .withFullyQualifiedName(er.getLeft())
                    .withJoinCount(
                        er.getRight().stream()
                            .filter(inLast30Days())
                            .mapToInt(DailyCount::getCount)
                            .sum()))
        .collect(Collectors.toList());
  }

  private List<ColumnJoin> getColumnJoins(Table table) {
    // Triple<fromRelativeColumnName, toFQN, List<DailyCount>>
    List<Triple<String, String, List<DailyCount>>> entityRelations =
        daoCollection
            .fieldRelationshipDAO()
            .listBidirectionalByPrefix(
                table.getFullyQualifiedName(),
                FIELD_RELATION_COLUMN_TYPE,
                FIELD_RELATION_COLUMN_TYPE,
                Relationship.JOINED_WITH.ordinal())
            .stream()
            .map(
                rethrowFunction(
                    er ->
                        Triple.of(
                            getColumnName(er.getLeft()),
                            er.getMiddle(),
                            JsonUtils.readObjects(er.getRight(), DailyCount.class))))
            .toList();

    return entityRelations.stream().collect(groupingBy(Triple::getLeft)).entrySet().stream()
        .map(
            e ->
                new ColumnJoin()
                    .withColumnName(e.getKey())
                    .withJoinedWith(
                        e.getValue().stream()
                            .map(
                                er ->
                                    new JoinedWith()
                                        .withFullyQualifiedName(er.getMiddle())
                                        .withJoinCount(
                                            er.getRight().stream()
                                                .filter(inLast30Days())
                                                .mapToInt(DailyCount::getCount)
                                                .sum()))
                            .toList()))
        .toList();
  }

  private Predicate<DailyCount> inLast30Days() {
    return dc -> CommonUtil.dateInRange(RestUtil.DATE_FORMAT, dc.getDate(), 0, 30);
  }

  private CustomMetric getCustomMetric(Table table, String extension) {
    return JsonUtils.readValue(
        daoCollection.entityExtensionDAO().getExtension(table.getId(), extension),
        CustomMetric.class);
  }

  /** Validates constraints that no stored row holds yet, so each must refer to an existing column. */
  public void validateTableConstraints(Table table, Set<String> columnsBeingRemoved) {
    validateTableConstraints(table, columnsBeingRemoved, Collections.emptyList());
  }

  private void validateTableConstraints(
      Table table, Set<String> columnsBeingRemoved, List<TableConstraint> storedConstraints) {
    if (!nullOrEmpty(table.getTableConstraints())) {
      Set<TableConstraint> constraintSet = new HashSet<>();
      for (TableConstraint constraint : table.getTableConstraints()) {
        if (!constraintSet.add(constraint)) {
          throw new EntitySpecViolationException(
              "Duplicate constraint found in request: " + constraint);
        }
        for (String column : constraint.getColumns()) {
          // Skip validation for columns that are being removed (case-insensitive)
          if (columnsBeingRemoved != null
              && columnsBeingRemoved.stream().anyMatch(col -> col.equalsIgnoreCase(column))) {
            continue;
          }
          validateColumn(table, column);
        }
        validateReferredColumns(table, constraint, storedConstraints);
      }
    }
  }

  // A constraint the table already stores is not rejected when the column it refers to has since
  // disappeared: that would block every later write to the table, a restore included. It is kept
  // and logged. A new or changed constraint must still refer to an existing column.
  private void validateReferredColumns(
      Table table, TableConstraint constraint, List<TableConstraint> storedConstraints) {
    boolean alreadyStored =
        storedConstraints.stream()
            .anyMatch(stored -> EntityUtil.tableConstraintMatch.test(stored, constraint));
    for (String column : listOrEmpty(constraint.getReferredColumns())) {
      try {
        validateReferredColumn(column);
      } catch (EntitySpecViolationException | IllegalArgumentException e) {
        if (!alreadyStored) {
          throw e;
        }
        LOG.warn(
            "Keeping the stored {} constraint of table {} that refers to {}: {}",
            constraint.getConstraintType(),
            table.getFullyQualifiedName(),
            column,
            e.getMessage());
      }
    }
  }

  private void validateReferredColumn(String column) {
    String toParent = FullyQualifiedName.getParentFQN(column);
    Table toTable;
    try {
      toTable = findByName(toParent, ALL);
    } catch (EntityNotFoundException e) {
      throw new EntitySpecViolationException("Table not found: " + toParent);
    }
    try {
      validateColumn(toTable, FullyQualifiedName.unquoteName(getColumnName(column)));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(e.getMessage() + " in table " + toParent, e);
    }
  }

  /** Handles entity updated from PUT and POST operation. */
  public class TableUpdater extends ColumnEntityUpdater {
    public TableUpdater(
        Table original, Table updated, Operation operation, ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
    }

    @Override
    protected boolean supportsColumnExtension() {
      return true;
    }

    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      Table origTable = original;
      Table updatedTable = updated;
      if (updatedTable.getDataModel() == null && origTable.getDataModel() != null) {
        updatedTable.withDataModel(origTable.getDataModel());
      }
      if (updatedTable.getSchemaDefinition() == null && origTable.getSchemaDefinition() != null) {
        updatedTable.withSchemaDefinition(origTable.getSchemaDefinition());
      }

      compareAndUpdate(
          "schemaDefinition",
          () ->
              recordChange(
                  "schemaDefinition",
                  original.getSchemaDefinition(),
                  updated.getSchemaDefinition()));
      compareAndUpdate(
          "columns",
          () -> {
            DatabaseUtil.validateColumns(updatedTable.getColumns());
            updateColumns(
                COLUMN_FIELD, origTable.getColumns(), updated.getColumns(), EntityUtil.columnMatch);
            updateProcessedLineage(origTable, updatedTable);
          });
      compareAndUpdate(
          "tableType",
          () -> recordChange("tableType", origTable.getTableType(), updatedTable.getTableType()));
      compareAndUpdate(
          "tableSharding",
          () ->
              recordChange(
                  "tableSharding", origTable.getTableSharding(), updatedTable.getTableSharding()));
      compareAndUpdate(
          "dataModel",
          () -> recordChange("dataModel", origTable.getDataModel(), updatedTable.getDataModel()));
      compareAndUpdate(
          TABLE_CONSTRAINTS_FIELD,
          () -> updateTableConstraints(origTable, updatedTable, operation));
      compareAndUpdate(
          "tablePartition",
          () -> {
            DatabaseUtil.validateTablePartition(
                updatedTable.getColumns(), updatedTable.getTablePartition());
            recordChange(
                "tablePartition", origTable.getTablePartition(), updatedTable.getTablePartition());
          });
      compareAndUpdate(
          "sourceUrl",
          () -> recordChange("sourceUrl", original.getSourceUrl(), updated.getSourceUrl()));
      compareAndUpdate("aliases", () -> updateAliases(origTable, updatedTable));
      compareAndUpdate(
          "retentionPeriod",
          () ->
              updateUserOnlyField(
                  "retentionPeriod",
                  original.getRetentionPeriod(),
                  updated.getRetentionPeriod(),
                  updated::setRetentionPeriod));
      compareAndUpdate(
          "compressionEnabled",
          () ->
              recordChange(
                  "compressionEnabled",
                  original.getCompressionEnabled(),
                  updated.getCompressionEnabled()));
      compareAndUpdate(
          "compressionCodec",
          () ->
              recordChange(
                  "compressionCodec",
                  original.getCompressionCodec(),
                  updated.getCompressionCodec()));
      compareAndUpdate(
          "compressionStrategy",
          () ->
              recordChange(
                  "compressionStrategy",
                  original.getCompressionStrategy(),
                  updated.getCompressionStrategy()));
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
      compareAndUpdate(
          "locationPath",
          () ->
              recordChange("locationPath", original.getLocationPath(), updated.getLocationPath()));
      compareAndUpdate(
          "processedLineage",
          () ->
              recordChange(
                  "processedLineage",
                  original.getProcessedLineage(),
                  updated.getProcessedLineage()));
    }

    private void updateProcessedLineage(Table origTable, Table updatedTable) {
      // if schema definition changes make processed lineage false
      if (origTable.getProcessedLineage().booleanValue()
          && origTable.getSchemaDefinition() != null
          && !origTable.getSchemaDefinition().equals(updatedTable.getSchemaDefinition())) {
        updatedTable.setProcessedLineage(false);
      }
    }

    private void updateAliases(Table origTable, Table updatedTable) {
      List<String> origAliases = listOrEmpty(origTable.getAliases());
      List<String> updatedAliases = listOrEmpty(updatedTable.getAliases());

      List<String> added = new ArrayList<>();
      List<String> deleted = new ArrayList<>();
      recordListChange(
          "aliases", origAliases, updatedAliases, added, deleted, EntityUtil.stringMatch);
    }

    private void updateTableConstraints(Table origTable, Table updatedTable, Operation operation) {
      // Many sources (e.g. Trino) never report constraints, so a bot PUT without any must not
      // read that absence as "delete them" and wipe user-curated ones. Constraints on columns the
      // source dropped are still cleaned up below.
      if (operation.isPut()
          && updatedByBot()
          && nullOrEmpty(updatedTable.getTableConstraints())
          && !nullOrEmpty(origTable.getTableConstraints())) {
        updatedTable.setTableConstraints(new ArrayList<>(origTable.getTableConstraints()));
      }
      // Detect columns that were removed (exist in original but not in updated).
      // This also handles null column entries produced by JSON patch operations.
      Set<String> removedColumns = detectRemovedColumns(origTable, updatedTable);

      // Clean up constraints that reference removed columns BEFORE validation
      if (!removedColumns.isEmpty()) {
        cleanupConstraintsForRemovedColumns(updatedTable, removedColumns);
      }

      // Validate constraints, skipping validation for removed columns
      validateTableConstraints(
          updatedTable, removedColumns, listOrEmpty(origTable.getTableConstraints()));
      if (operation.isPatch()
          && !nullOrEmpty(updatedTable.getTableConstraints())
          && !nullOrEmpty(origTable.getTableConstraints())) {
        List<TableConstraint> newConstraints = new ArrayList<>();
        for (TableConstraint constraint : updatedTable.getTableConstraints()) {
          TableConstraint existing =
              origTable.getTableConstraints().stream()
                  .filter(c -> EntityUtil.tableConstraintMatch.test(c, constraint))
                  .findAny()
                  .orElse(null);
          if (existing == null) {
            newConstraints.add(constraint);
          }
        }
        checkDuplicateTableConstraints(origTable, newConstraints);
      }
      List<TableConstraint> origConstraints = listOrEmpty(origTable.getTableConstraints());
      List<TableConstraint> updatedConstraints = listOrEmpty(updatedTable.getTableConstraints());
      origConstraints.sort(EntityUtil.compareTableConstraint);
      origConstraints.forEach(EntityUtil::sortConstraintPairs);

      updatedConstraints.sort(EntityUtil.compareTableConstraint);
      updatedConstraints.forEach(EntityUtil::sortConstraintPairs);

      List<TableConstraint> added = new ArrayList<>();
      List<TableConstraint> deleted = new ArrayList<>();
      recordListChange(
          TABLE_CONSTRAINTS_FIELD,
          origConstraints,
          updatedConstraints,
          added,
          deleted,
          EntityUtil.tableConstraintMatch);

      // manage table ER relationship based on table constraints
      addConstraintRelationship(origTable, added);
      deleteConstraintRelationship(origTable, deleted, referredTables(updatedConstraints));
    }

    /**
     * Reconcile stored and indexed column lineage with a column rename/delete.
     *
     * <p>Both stores mirror the persisted table, so the only diff pass that yields a delta they can
     * apply is the one baselined on it. Session consolidation replays the diff up to three more
     * times against reverted baselines: those renames name FQNs neither store holds, and — the
     * destructive case — the revert pass diffs the persisted table against the pre-session version,
     * so a column added by an earlier request in the same session reads as deleted and its lineage
     * is dropped even though the column still exists.
     */
    @Override
    protected void handleColumnLineageUpdates(
        List<String> deletedColumns, HashMap<String, String> originalUpdatedColumnFqnMap) {
      boolean hasRenames = !originalUpdatedColumnFqnMap.isEmpty();
      boolean hasDeletes = !deletedColumns.isEmpty();

      // Writes to other tables, so baseline pass only, like the lineage reconcile below. A PATCH
      // of the columns alone never reaches updateTableConstraints on that pass.
      if (isIndexBaselinePass() && hasDeletes) {
        removeConstraintsReferringTo(updated, removedColumnNames(deletedColumns));
      }
      if (isIndexBaselinePass() && (hasRenames || hasDeletes)) {
        LineageRepository lineageRepository = Entity.getLineageRepository();
        if (lineageRepository != null) {
          lineageRepository.updateColumnLineage(
              updated.getId(), originalUpdatedColumnFqnMap, deletedColumns, updated.getUpdatedBy());
        }
        List<String> deletedColumnFqns = List.copyOf(deletedColumns);
        HashMap<String, String> renamedColumnFqns = new HashMap<>(originalUpdatedColumnFqnMap);
        deferReactOperation(
            () -> flushColumnLineageSearchUpdates(deletedColumnFqns, renamedColumnFqns));
      }
    }

    // A column whose data type changed is deleted and added back under the same name: it stays.
    private Set<String> removedColumnNames(List<String> deletedColumnFqns) {
      Set<String> remaining =
          listOrEmpty(updated.getColumns()).stream()
              .filter(Objects::nonNull)
              .map(column -> column.getName().toLowerCase())
              .collect(Collectors.toSet());
      return deletedColumnFqns.stream()
          .filter(
              fqn -> updated.getFullyQualifiedName().equals(FullyQualifiedName.getParentFQN(fqn)))
          .map(FullyQualifiedName::getColumnName)
          .filter(name -> !remaining.contains(FullyQualifiedName.unquoteName(name).toLowerCase()))
          .collect(Collectors.toSet());
    }

    private void flushColumnLineageSearchUpdates(
        List<String> deletedColumnFqns, HashMap<String, String> renamedColumnFqns) {
      searchRepository
          .getSearchClient()
          .reconcileColumnsInUpstreamLineage(
              GLOBAL_SEARCH_ALIAS, renamedColumnFqns, deletedColumnFqns);
    }
  }

  private void checkDuplicateTableConstraints(
      Table origTable, List<TableConstraint> newConstraints) {
    if (!nullOrEmpty(origTable.getTableConstraints()) && !nullOrEmpty(newConstraints)) {
      Set<TableConstraint> origConstraints =
          new HashSet<>(listOrEmpty(origTable.getTableConstraints()));
      for (TableConstraint constraint : newConstraints) {
        if (!origConstraints.add(constraint)) {
          throw new EntitySpecViolationException("Table Constraint is Duplicate: " + constraint);
        }
      }
    }
  }

  private void addConstraintRelationship(Table table, List<TableConstraint> constraints) {
    if (!nullOrEmpty(constraints)) {
      for (TableConstraint constraint : constraints) {
        if (!nullOrEmpty(constraint.getReferredColumns())) {
          for (String column : constraint.getReferredColumns()) {
            String toParent = FullyQualifiedName.getParentFQN(column);
            try {
              EntityReference toTable = Entity.getEntityReferenceByName(TABLE, toParent, ALL);
              addRelationship(
                  table.getId(), toTable.getId(), TABLE, TABLE, Relationship.RELATED_TO);
            } catch (EntityNotFoundException e) {
              throw EntityNotFoundException.byName(
                  String.format(
                      "Failed to add table constraint due to missing table %s", toParent));
            }
          }
        }
      }
    }
  }

  // Tables the constraints refer to. A constraint replaced by one that still refers to the same
  // table, such as a foreign key whose column pairing was corrected, keeps the link to it.
  private static Set<String> referredTables(List<TableConstraint> constraints) {
    Set<String> tables = new HashSet<>();
    for (TableConstraint constraint : listOrEmpty(constraints)) {
      for (String column : listOrEmpty(constraint.getReferredColumns())) {
        tables.add(FullyQualifiedName.getParentFQN(column));
      }
    }
    return tables;
  }

  private void deleteConstraintRelationship(
      Table table, List<TableConstraint> constraints, Set<String> stillReferredTables) {
    if (!nullOrEmpty(constraints)) {
      for (TableConstraint constraint : constraints) {
        if (!nullOrEmpty(constraint.getReferredColumns())) {
          for (String column : constraint.getReferredColumns()) {
            String toParent = FullyQualifiedName.getParentFQN(column);
            if (stillReferredTables.contains(toParent)) {
              continue;
            }
            try {
              EntityReference toTable = Entity.getEntityReferenceByName(TABLE, toParent, ALL);
              deleteRelationship(
                  table.getId(), TABLE, toTable.getId(), TABLE, Relationship.RELATED_TO);
              searchRepository.deleteRelationshipFromSearch(table.getId(), toTable.getId());
            } catch (EntityNotFoundException e) {
              // The referred table was hard-deleted and its delete swept the edge already: there
              // is nothing left to unlink, and failing here would block every later write to this
              // table (issue #25491).
              LOG.warn(
                  "Skipping the unlink of a {} constraint of table {}: table {} no longer exists",
                  constraint.getConstraintType(),
                  table.getFullyQualifiedName(),
                  toParent);
            }
          }
        }
      }
    }
  }

  public static class TableCsv extends EntityCsv<Table> {
    public static final CsvDocumentation DOCUMENTATION = getCsvDocumentation(TABLE, false);
    public static final List<CsvHeader> HEADERS = DOCUMENTATION.getHeaders();

    private final Table table;

    TableCsv(Table table, String user) {
      super(TABLE, HEADERS, user);
      this.table = table;
    }

    @Override
    protected void createEntity(CSVPrinter printer, List<CSVRecord> csvRecords) throws IOException {
      // Headers: column.fullyQualifiedName, column.displayName, column.description,
      // column.dataTypeDisplay,column.dataType, column.arrayDataType,
      // column.dataLength,
      // column.tags, column.glossaryTerms
      Table originalEntity = JsonUtils.deepCopy(table, Table.class);
      while (recordIndex < csvRecords.size()) {
        CSVRecord csvRecord = getNextRecord(printer, csvRecords);
        if (csvRecord != null) {
          updateColumnsFromCsv(printer, csvRecord);
        }
      }

      // Validate the whole table once, after every row is applied, rather than re-walking all of
      // its
      // columns on each row — which made a large import quadratic in the number of columns.
      String violations = ValidatorUtil.validate(table);
      if (violations != null) {
        importFailure(printer, violations, csvRecords.get(csvRecords.size() - 1));
        return;
      }

      if (processRecord) {
        patchColumns(originalEntity, printer, csvRecords, table);
      }
    }

    private void patchColumns(
        Table originalTable, CSVPrinter resultsPrinter, List<CSVRecord> records, Table entity)
        throws IOException {
      EntityRepository<Table> repository =
          (EntityRepository<Table>) Entity.getEntityRepository(TABLE);
      String result = ENTITY_UPDATED;
      if (Boolean.FALSE.equals(importResult.getDryRun())) { // If not dry run, create the entity
        try {
          JsonPatch jsonPatch = JsonUtils.getJsonPatch(originalTable, table);
          if (!jsonPatch.toJsonArray().isEmpty()) {
            UUID pendingChangeRequestId =
                repository
                    .patch(null, table.getId(), importedBy, jsonPatch)
                    .pendingChangeRequestId();
            if (pendingChangeRequestId != null) {
              result = pendingApprovalDetail(pendingChangeRequestId);
            }
          }
        } catch (Exception ex) {
          for (int i = 1; i < records.size(); i++) {
            importFailure(resultsPrinter, ex.getMessage(), records.get(i));
            importResult.setStatus(ApiStatus.FAILURE);
          }
          return;
        }
      } else { // Dry run don't create the entity
        repository.setFullyQualifiedName(entity);
        repository.findByNameOrNull(entity.getFullyQualifiedName(), NON_DELETED);
        // Track the dryRun created entities, as they may be referred by other entities
        // being
        // created
        // during import
        dryRunCreatedEntities.put(entity.getFullyQualifiedName(), entity);
        if (wouldBeHeld(repository, originalTable, table)) {
          result = ENTITY_PENDING_APPROVAL;
        }
      }

      // The columns are written as one patch; when it is held, every row reports the pending
      // change request instead of an update.
      boolean pending = !ENTITY_UPDATED.equals(result);
      for (int i = 1; i < records.size(); i++) {
        importSuccess(resultsPrinter, records.get(i), result);
        if (pending) {
          countPendingApproval();
        }
      }
    }

    public void updateColumnsFromCsv(CSVPrinter printer, CSVRecord csvRecord) throws IOException {
      String columnFqn = csvRecord.get(0);
      Column column = findColumn(table.getColumns(), columnFqn);
      boolean columnExists = column != null;
      if (!columnExists) {
        // Create Column, if not found
        column =
            new Column()
                .withName(getLocalColumnName(table.getFullyQualifiedName(), columnFqn))
                .withFullyQualifiedName(
                    table.getFullyQualifiedName() + Entity.SEPARATOR + columnFqn);
      }
      column.withDisplayName(
          CsvEntityDiff.preserveEmptyAsExisting(column.getDisplayName(), csvRecord.get(1)));
      column.withDescription(
          CsvEntityDiff.preserveEmptyAsExisting(column.getDescription(), csvRecord.get(2)));
      column.withDataTypeDisplay(
          CsvEntityDiff.preserveEmptyAsExisting(column.getDataTypeDisplay(), csvRecord.get(3)));
      column.withDataType(
          nullOrEmpty(csvRecord.get(4)) ? null : ColumnDataType.fromValue(csvRecord.get(4)));
      column.withArrayDataType(
          nullOrEmpty(csvRecord.get(5)) ? null : ColumnDataType.fromValue(csvRecord.get(5)));
      column.withDataLength(
          nullOrEmpty(csvRecord.get(6)) ? null : Integer.parseInt(csvRecord.get(6)));
      List<TagLabel> tagLabels =
          getTagLabels(
              printer,
              csvRecord,
              List.of(
                  Pair.of(7, TagLabel.TagSource.CLASSIFICATION),
                  Pair.of(8, TagLabel.TagSource.GLOSSARY)));
      column.withTags(CsvEntityDiff.resolveTags(column.getTags(), tagLabels));

      // If Column Does not Exist add it to the table
      if (!columnExists) {
        String[] splitColumnName = FullyQualifiedName.split(columnFqn);
        // Parent Column
        if (splitColumnName.length == 1) {
          List<Column> tableColumns =
              table.getColumns() == null ? new ArrayList<>() : table.getColumns();
          column.withOrdinalPosition(CsvEntityDiff.nextOrdinalPosition(tableColumns));
          tableColumns.add(column);
          table.withColumns(tableColumns);
        } else {
          String parentColumnFqn =
              String.join(
                  Entity.SEPARATOR, Arrays.copyOf(splitColumnName, splitColumnName.length - 1));
          Column parentColumn = findColumn(table.getColumns(), parentColumnFqn);
          if (parentColumn == null) {
            importFailure(
                printer,
                "Parent Column not found. Check the order of the columns in the CSV file.",
                csvRecord);
            // Without the parent there is nowhere to attach the column; going on would dereference
            // a null parent below.
            return;
          }

          // Update Name And Ordinal position in the parent column
          column.withName(splitColumnName[splitColumnName.length - 1]);
          List<Column> children =
              nullOrEmpty(parentColumn.getChildren())
                  ? new ArrayList<>()
                  : parentColumn.getChildren();
          column.withOrdinalPosition(CsvEntityDiff.nextOrdinalPosition(children));
          children.add(column);
          parentColumn.withChildren(children);
        }
      }
    }

    @Override
    protected void addRecord(CsvFile csvFile, Table entity) {
      // Headers: column.fullyQualifiedName, column.displayName, column.description,
      // column.dataTypeDisplay,column.dataType, column.arrayDataType,
      // column.dataLength,
      // column.tags, column.glossaryTerms
      for (int i = 0; i < listOrEmpty(entity.getColumns()).size(); i++) {
        addRecord(csvFile, new ArrayList<>(), table.getColumns().get(i));
      }
    }

    private void addRecord(CsvFile csvFile, List<String> recordList, Column column) {
      addField(
          recordList,
          getLocalColumnName(table.getFullyQualifiedName(), column.getFullyQualifiedName()));
      addField(recordList, column.getDisplayName());
      addField(recordList, column.getDescription());
      addField(recordList, column.getDataTypeDisplay());
      addField(recordList, column.getDataType() == null ? null : column.getDataType().value());
      addField(
          recordList, column.getArrayDataType() == null ? null : column.getArrayDataType().value());
      addField(
          recordList,
          column.getDataLength() == null ? null : String.valueOf(column.getDataLength()));
      addTagLabels(recordList, column.getTags());
      addGlossaryTerms(recordList, column.getTags());
      addRecord(csvFile, recordList);
      listOrEmpty(column.getChildren()).forEach(c -> addRecord(csvFile, new ArrayList<>(), c));
    }

    private Column findColumn(List<Column> columns, String columnFqn) {
      for (Column c : listOrEmpty(columns)) {
        String tableFqn = table.getFullyQualifiedName();
        Column column =
            getLocalColumnName(tableFqn, c.getFullyQualifiedName()).equals(columnFqn)
                ? c
                : findColumn(c.getChildren(), columnFqn);

        if (column != null) {
          return column;
        }
      }
      return null;
    }
  }

  public ResultList<Column> getTableColumns(
      UUID tableId,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return getTableColumns(
        tableId,
        limit,
        offset,
        fieldsParam,
        include,
        null,
        "asc",
        null,
        authorizer,
        securityContext);
  }

  public ResultList<Column> getTableColumns(
      UUID tableId,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return getTableColumns(
        tableId,
        limit,
        offset,
        fieldsParam,
        include,
        sortBy,
        "asc",
        null,
        authorizer,
        securityContext);
  }

  public ResultList<Column> getTableColumns(
      UUID tableId,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return getTableColumns(
        tableId,
        limit,
        offset,
        fieldsParam,
        include,
        sortBy,
        sortOrder,
        null,
        authorizer,
        securityContext);
  }

  public ResultList<Column> getTableColumns(
      UUID tableId,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    Table table = find(tableId, include);
    return getTableColumnsInternal(
        table,
        limit,
        offset,
        fieldsParam,
        include,
        sortBy,
        sortOrder,
        piiOwners,
        authorizer,
        securityContext);
  }

  public ResultList<Column> getTableColumnsByFQN(
      String fqn,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return getTableColumnsByFQN(
        fqn, limit, offset, fieldsParam, include, null, "asc", null, authorizer, securityContext);
  }

  public ResultList<Column> getTableColumnsByFQN(
      String fqn,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return getTableColumnsByFQN(
        fqn, limit, offset, fieldsParam, include, sortBy, "asc", null, authorizer, securityContext);
  }

  public ResultList<Column> getTableColumnsByFQN(
      String fqn,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return getTableColumnsByFQN(
        fqn,
        limit,
        offset,
        fieldsParam,
        include,
        sortBy,
        sortOrder,
        null,
        authorizer,
        securityContext);
  }

  public ResultList<Column> getTableColumnsByFQN(
      String fqn,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    Table table = findByName(fqn, include);
    return getTableColumnsInternal(
        table,
        limit,
        offset,
        fieldsParam,
        include,
        sortBy,
        sortOrder,
        piiOwners,
        authorizer,
        securityContext);
  }

  private ResultList<Column> getTableColumnsInternal(
      Table table,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    boolean isColumnSpecificSort = ColumnSortOrder.isColumnSpecific(sortBy);
    if (isColumnSpecificSort && !nullOrEmpty(table.getColumns())) {
      Map<String, Double> profileValues =
          profileSortValues(table, sortBy, piiOwners, authorizer, securityContext);
      table.getColumns().sort(ColumnSortOrder.comparator(sortBy, sortOrder, profileValues));
    }
    ResultList<FieldInterface> page =
        new ChildFieldPageReader(this, ChildFieldResolver.specFor(Entity.TABLE))
            .read(
                table,
                limit,
                offset,
                fieldsParam,
                isColumnSpecificSort ? null : sortBy,
                sortOrder,
                (parent, columns, requestedFields) ->
                    enrichColumnPage(
                        table, columns, requestedFields, piiOwners, authorizer, securityContext));
    return toColumnResultList(page);
  }

  /** A table column page carries custom metrics, custom-property extensions and a masked profile. */
  private List<FieldInterface> enrichColumnPage(
      Table table,
      List<FieldInterface> page,
      String fieldsParam,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    List<Column> columns = page.stream().map(Column.class::cast).collect(Collectors.toList());
    if (fieldsParam == null || !fieldsParam.contains("extension")) {
      metadataLoader.stripColumnReferences(columns);
    }
    if (fieldsParam == null) {
      return page;
    }
    if (fieldsParam.contains("customMetrics")) {
      metadataLoader.loadColumnMetrics(table.getId(), columns);
    }
    if (fieldsParam.contains("extension")) {
      metadataLoader.loadColumnExtensions(table.getId(), columns);
    }
    if (fieldsParam.contains("profile")) {
      columns =
          addMaskedProfile(table, columns, fieldsParam, piiOwners, authorizer, securityContext);
    }
    return new ArrayList<>(columns);
  }

  /**
   * Profile data is masked per column, and masking reads a column's tags, so a profile request that
   * did not also ask for tags has to hydrate them here before masking can decide anything.
   */
  private List<Column> addMaskedProfile(
      Table table,
      List<Column> columns,
      String fieldsParam,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    setColumnProfile(table.getFullyQualifiedName(), columns, authorizer, securityContext);
    if (!fieldsParam.contains("tags")) {
      populateEntityFieldTags(entityType, columns, table.getFullyQualifiedName(), true);
    }
    return piiOwners != null
        ? PIIMasker.getTableProfile(piiOwners, columns, authorizer, securityContext)
        : PIIMasker.getTableProfile(
            table.getFullyQualifiedName(), columns, authorizer, securityContext);
  }

  /**
   * Each top-level column's value for a profile-metric sort, by FQN, read from its latest profile
   * after this caller's PII masking: a masked column sorts as one with no profile, so its position
   * reveals nothing. Works on copies, so neither the profiles nor the tags masking hydrates reach
   * the response.
   */
  private Map<String, Double> profileSortValues(
      Table table,
      String sortBy,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    Map<String, Double> values = new HashMap<>();
    if (ColumnSortOrder.isProfileMetric(sortBy) && !nullOrEmpty(table.getColumns())) {
      List<Column> copies = JsonUtils.deepCopyList(table.getColumns(), Column.class);
      addMaskedProfile(table, copies, "profile", piiOwners, authorizer, securityContext)
          .forEach(
              column -> {
                Double value = ColumnSortOrder.profileMetric(sortBy, column.getProfile());
                if (value != null) {
                  values.put(column.getFullyQualifiedName(), value);
                }
              });
    }
    return values;
  }

  /** Narrows a generic child page back to the Column-typed result this API has always returned. */
  private ResultList<Column> toColumnResultList(ResultList<FieldInterface> page) {
    ResultList<Column> result = new ResultList<>();
    result.setData(page.getData().stream().map(Column.class::cast).toList());
    result.setPaging(page.getPaging());
    return result;
  }

  public Column enrichSingleColumnFields(
      Table table,
      Column column,
      String fieldsParam,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    if (fieldsParam == null) {
      return column;
    }
    List<Column> singleton = new ArrayList<>(List.of(column));
    if (fieldsParam.contains("tags")) {
      populateEntityFieldTags(entityType, singleton, table.getFullyQualifiedName(), true);
    }
    if (fieldsParam.contains("customMetrics")) {
      metadataLoader.loadColumnMetrics(table.getId(), singleton);
    }
    if (fieldsParam.contains("extension")) {
      metadataLoader.loadColumnExtensions(table.getId(), singleton);
    } else {
      metadataLoader.stripColumnReferences(singleton);
    }
    if (fieldsParam.contains("profile")) {
      setColumnProfile(table.getFullyQualifiedName(), singleton, authorizer, securityContext);
      maskSingleColumnProfile(table, column, singleton, piiOwners, authorizer, securityContext);
    }
    return column;
  }

  /**
   * Masking walks only the columns it is handed: a nested child alone cannot carry the
   * {@code PII.Sensitive} tag an ancestor column above it holds, so the ancestors are resolved out
   * of the table's columns and their tags hydrated for the decision.
   */
  private void maskSingleColumnProfile(
      Table table,
      Column column,
      List<Column> singleton,
      List<EntityReference> piiOwners,
      Authorizer authorizer,
      SecurityContext securityContext) {
    List<Column> ancestors = columnAncestors(table, column);
    // Hydrating the ancestors flattens to the child's own subtree, so no second pass is needed;
    // with none resolved, only the column itself has to be hydrated before the masker decides.
    populateEntityFieldTags(
        entityType,
        nullOrEmpty(ancestors) ? singleton : ancestors,
        table.getFullyQualifiedName(),
        true);
    if (piiOwners != null) {
      PIIMasker.getSingleColumnProfile(piiOwners, ancestors, column, authorizer, securityContext);
    } else {
      PIIMasker.getSingleColumnProfile(
          table.getFullyQualifiedName(), ancestors, column, authorizer, securityContext);
    }
  }

  /** The columns a nested child hangs beneath, resolved out of the table's columns. */
  private List<Column> columnAncestors(Table table, Column column) {
    String tableFqn = FullyQualifiedName.getTableFQN(column.getFullyQualifiedName());
    if (tableFqn.equals(column.getFullyQualifiedName())) {
      return List.of();
    }
    List<Column> columnChain =
        ColumnUtil.resolveColumnChainByPath(
            table.getColumns(), column.getFullyQualifiedName().substring(tableFqn.length() + 1));
    if (columnChain.size() > 1 && columnChain.getLast() == column) {
      return new ArrayList<>(columnChain.subList(0, columnChain.size() - 1));
    }
    // A single-element resolution names the column itself (no chain above it); anything whose leaf
    // is not the requested column matched a different node, and both leave no ancestor context.
    return List.of();
  }

  private static void validateTableColumns(List<Column> columns) {
    if (columns == null) return;

    for (Column column : columns) {
      if (column.getDataType() == ColumnDataType.VARCHAR) {
        if (column.getDataLength() == null || column.getDataLength() <= 0) {
          throw new IllegalArgumentException(
              "Data length is mandatory for VARCHAR columns: " + column.getName());
        }
      }
      if (column.getChildren() != null) {
        validateTableColumns(column.getChildren());
      }
    }
  }

  private Map<UUID, TableProfilerConfig> batchFetchTableProfilerConfigs(List<Table> tables) {
    Map<UUID, TableProfilerConfig> configMap = new HashMap<>();
    if (tables == null || tables.isEmpty()) {
      return configMap;
    }

    List<CollectionDAO.ExtensionRecordWithId> records =
        daoCollection
            .entityExtensionDAO()
            .getExtensionBatch(entityListToStrings(tables), TABLE_PROFILER_CONFIG_EXTENSION);

    for (CollectionDAO.ExtensionRecordWithId record : records) {
      try {
        TableProfilerConfig config =
            JsonUtils.readValue(record.extensionJson(), TableProfilerConfig.class);
        configMap.put(record.id(), config);
      } catch (Exception e) {
        configMap.put(record.id(), null);
      }
    }

    for (Table table : tables) {
      if (!configMap.containsKey(table.getId())) {
        configMap.put(table.getId(), null);
      }
    }

    return configMap;
  }

  private Map<UUID, List<PipelineObservability>> batchFetchPipelineObservability(
      List<Table> tables) {
    Map<UUID, List<PipelineObservability>> observabilityMap = new HashMap<>();
    if (tables == null || tables.isEmpty()) {
      return observabilityMap;
    }

    // Batch fetch all pipeline observability extensions for the tables
    List<CollectionDAO.ExtensionRecordWithId> records =
        daoCollection
            .entityExtensionDAO()
            .getExtensionBatch(entityListToStrings(tables), TABLE_PIPELINE_OBSERVABILITY_EXTENSION);

    // Group records by table ID and collect all pipeline observability data
    Map<UUID, List<CollectionDAO.ExtensionRecordWithId>> recordsByTableId = new HashMap<>();
    for (CollectionDAO.ExtensionRecordWithId record : records) {
      recordsByTableId.computeIfAbsent(record.id(), k -> new ArrayList<>()).add(record);
    }

    // Convert extension records to PipelineObservability objects for each table
    for (Map.Entry<UUID, List<CollectionDAO.ExtensionRecordWithId>> entry :
        recordsByTableId.entrySet()) {
      UUID tableId = entry.getKey();
      List<PipelineObservability> tableObservabilityList = new ArrayList<>();

      for (CollectionDAO.ExtensionRecordWithId record : entry.getValue()) {
        try {
          PipelineObservability observability =
              JsonUtils.readValue(record.extensionJson(), PipelineObservability.class);

          if (observability.getPipeline() != null) {
            try {
              Pipeline pipeline =
                  Entity.getEntity(
                      Entity.PIPELINE,
                      observability.getPipeline().getId(),
                      "",
                      Include.NON_DELETED);

              if (observability.getServiceType() == null
                  && pipeline != null
                  && pipeline.getServiceType() != null) {
                observability.setServiceType(pipeline.getServiceType());
              }
            } catch (Exception e) {
              LOG.debug(
                  "Skipping pipeline observability for deleted or inaccessible pipeline {} on table {}: {}",
                  observability.getPipeline().getFullyQualifiedName(),
                  tableId,
                  e.getMessage());
              continue;
            }
          }

          tableObservabilityList.add(observability);
        } catch (Exception e) {
          LOG.warn(
              "Failed to parse pipeline observability for table {}: {}", tableId, e.getMessage());
        }
      }

      observabilityMap.put(
          tableId, tableObservabilityList.isEmpty() ? null : tableObservabilityList);
    }

    // Ensure all tables have an entry in the map
    for (Table table : tables) {
      if (!observabilityMap.containsKey(table.getId())) {
        observabilityMap.put(table.getId(), null);
      }
    }

    return observabilityMap;
  }

  private Map<UUID, EntityReference> batchFetchTestSuites(List<Table> tables) {
    Map<UUID, EntityReference> testSuiteMap = new HashMap<>();
    if (tables == null || tables.isEmpty()) {
      return testSuiteMap;
    }

    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findToBatch(entityListToStrings(tables), Relationship.CONTAINS.ordinal(), TEST_SUITE);

    // ALL, like getTestSuite: a recursive soft delete flips a table's basic suite before it
    // re-indexes the table.
    for (CollectionDAO.EntityRelationshipObject relRecord : records) {
      UUID tableId = UUID.fromString(relRecord.getFromId());
      try {
        testSuiteMap.put(
            tableId, getEntityReferenceById(TEST_SUITE, UUID.fromString(relRecord.getToId()), ALL));
      } catch (EntityNotFoundException e) {
        LOG.debug("Skipping missing test suite {} of table {}", relRecord.getToId(), tableId);
      }
    }

    return testSuiteMap;
  }

  private Map<UUID, TableJoins> batchFetchJoins(List<Table> tables) {
    Map<UUID, TableJoins> joinsMap = new HashMap<>();
    if (tables == null || tables.isEmpty()) {
      return joinsMap;
    }

    for (Table table : tables) {
      joinsMap.put(table.getId(), getJoins(table));
    }

    return joinsMap;
  }

  public ResultList<Column> searchTableColumnsById(
      UUID id,
      String query,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return searchTableColumnsById(
        id,
        query,
        limit,
        offset,
        fieldsParam,
        include,
        "name",
        "asc",
        null,
        authorizer,
        securityContext);
  }

  public ResultList<Column> searchTableColumnsById(
      UUID id,
      String query,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      ColumnFilter columnFilter,
      Authorizer authorizer,
      SecurityContext securityContext) {
    Table table = get(null, id, getFields(fieldsParam), include, false);
    return searchTableColumnsInternal(
        table,
        query,
        limit,
        offset,
        fieldsParam,
        sortBy,
        sortOrder,
        columnFilter,
        authorizer,
        securityContext);
  }

  public ResultList<Column> searchTableColumnsByFQN(
      String fqn,
      String query,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return searchTableColumnsByFQN(
        fqn,
        query,
        limit,
        offset,
        fieldsParam,
        include,
        "name",
        "asc",
        null,
        authorizer,
        securityContext);
  }

  public ResultList<Column> searchTableColumnsByFQN(
      String fqn,
      String query,
      int limit,
      int offset,
      String fieldsParam,
      Include include,
      String sortBy,
      String sortOrder,
      ColumnFilter columnFilter,
      Authorizer authorizer,
      SecurityContext securityContext) {
    Table table = getByName(null, fqn, getFields(fieldsParam), include, false);
    return searchTableColumnsInternal(
        table,
        query,
        limit,
        offset,
        fieldsParam,
        sortBy,
        sortOrder,
        columnFilter,
        authorizer,
        securityContext);
  }

  private ResultList<Column> searchTableColumnsInternal(
      Table table,
      String query,
      int limit,
      int offset,
      String fieldsParam,
      String sortBy,
      String sortOrder,
      ColumnFilter columnFilter,
      Authorizer authorizer,
      SecurityContext securityContext) {
    if (nullOrEmpty(table.getColumns())) {
      return new ResultList<>(List.of(), null, null, 0);
    }
    // Copy so pruning and field population never mutate the loaded entity's column tree.
    List<Column> allColumns = JsonUtils.deepCopyList(table.getColumns(), Column.class);

    String searchTerm = nullOrEmpty(query) ? null : query.toLowerCase().trim();
    boolean hasTagFilter = columnFilter != null && columnFilter.hasTagFilter();
    Map<String, List<TagLabel>> tagsByHash =
        hasTagFilter ? resolveColumnTagsForFilter(table) : Map.of();

    // Masking can rename columns, so track matches by identity until the full subtrees are masked.
    Map<Column, List<Column>> matchingChildren = new IdentityHashMap<>();
    List<Column> matchingTree =
        findMatchingColumns(allColumns, searchTerm, columnFilter, tagsByHash, matchingChildren);
    Map<String, Double> profileValues =
        profileSortValues(table, sortBy, null, authorizer, securityContext);
    matchingTree.sort(ColumnSortOrder.comparator(sortBy, sortOrder, profileValues));

    int total = matchingTree.size();
    int startIndex = Math.min(offset, total);
    int endIndex = Math.min(offset + limit, total);
    List<Column> paginatedRoots =
        startIndex < total
            ? new ArrayList<>(matchingTree.subList(startIndex, endIndex))
            : List.of();

    Fields fields = getFields(fieldsParam);
    if (fields.contains("customMetrics") || fields.contains("*")) {
      metadataLoader.loadColumnMetrics(table.getId(), flattenTableColumns(paginatedRoots));
    }
    boolean includeProfile = fieldsParam != null && fieldsParam.contains("profile");
    if (includeProfile) {
      addMaskedProfile(table, paginatedRoots, "profile", null, authorizer, securityContext);
    }
    matchingChildren.forEach(Column::setChildren);

    List<Column> paginatedColumns = flattenTableColumns(paginatedRoots);
    if (!includeProfile && (fields.contains("tags") || fields.contains("*"))) {
      populateEntityFieldTags(entityType, paginatedColumns, table.getFullyQualifiedName(), true);
    }
    if (fields.contains("extension")) {
      metadataLoader.loadColumnExtensions(table.getId(), paginatedColumns);
    } else {
      metadataLoader.stripColumnReferences(paginatedColumns);
    }

    String before = offset > 0 ? String.valueOf(Math.max(0, offset - limit)) : null;
    String after = endIndex < total ? String.valueOf(endIndex) : null;
    return new ResultList<>(paginatedRoots, before, after, total);
  }

  /**
   * Record matching paths without removing descendants that may carry PII tags. Keep each match
   * at its real depth with its ancestors so pagination still operates on matching roots.
   */
  private List<Column> findMatchingColumns(
      List<Column> columns,
      String searchTerm,
      ColumnFilter columnFilter,
      Map<String, List<TagLabel>> tagsByHash,
      Map<Column, List<Column>> matchingChildren) {
    List<Column> matches = new ArrayList<>();
    for (Column column : columns) {
      List<Column> children =
          nullOrEmpty(column.getChildren())
              ? new ArrayList<>()
              : findMatchingColumns(
                  column.getChildren(), searchTerm, columnFilter, tagsByHash, matchingChildren);
      if (columnMatchesSearch(column, searchTerm, columnFilter, tagsByHash)
          || !children.isEmpty()) {
        matchingChildren.put(column, children);
        matches.add(column);
      }
    }
    return matches;
  }

  private boolean columnMatchesSearch(
      Column column,
      String searchTerm,
      ColumnFilter columnFilter,
      Map<String, List<TagLabel>> tagsByHash) {
    boolean matchesQuery = searchTerm == null || columnNameMatches(column, searchTerm);
    boolean matchesTags =
        columnFilter == null
            || !columnFilter.hasTagFilter()
            || columnMatchesTagFilter(column, columnFilter, tagsByHash);
    boolean matchesDescription =
        columnFilter == null
            || columnFilter.hasDescription() == null
            || columnFilter.hasDescription() == hasDescription(column);
    return matchesQuery && matchesTags && matchesDescription;
  }

  // Blank counts as missing: a description of only whitespace documents nothing.
  // ADR:2026-12-10-column-search-filters-on-the-description-with-a-three-way-hasdescription
  private static boolean hasDescription(Column column) {
    return !nullOrEmpty(column.getDescription()) && !column.getDescription().isBlank();
  }

  private boolean columnNameMatches(Column column, String searchTerm) {
    boolean nameMatches =
        column.getName() != null && column.getName().toLowerCase().contains(searchTerm);
    boolean displayNameMatches =
        column.getDisplayName() != null
            && column.getDisplayName().toLowerCase().contains(searchTerm);
    return nameMatches || displayNameMatches;
  }

  // The UI mirrors this order to find a deep-linked column's page (getColumnPageForFqn); change
  // both together. ADR:2026-11-24-column-deep-link-page-mirrors-server-column-sort
  /**
   * Column-level filters. {@code tagFQNs}, {@code glossaryTermFQNs} and {@code hasDescription}
   * mirror the independent column filters in the UI. Values within each tag group are OR-ed; the
   * filters are AND-ed when several are present (matching AntD's cross-column filter semantics). A
   * null {@code hasDescription} does not filter on the description.
   */
  public record ColumnFilter(
      Set<String> tagFQNs, Set<String> glossaryTermFQNs, Boolean hasDescription) {
    public boolean hasTagFilter() {
      return !nullOrEmpty(tagFQNs) || !nullOrEmpty(glossaryTermFQNs);
    }
  }

  /**
   * Resolve column tags the same way the column list responses (and therefore the UI filter
   * dropdown) see them: direct tag_usage rows enriched with glossary-derived tags. The raw DAO is
   * used instead of {@link #getTagsByPrefix} so certification-classification tags are not stripped,
   * keeping the filter consistent with the tags shown on each column.
   */
  private Map<String, List<TagLabel>> resolveColumnTagsForFilter(Table table) {
    Map<String, List<TagLabel>> directTagsByHash =
        daoCollection.tagUsageDAO().getTagsByPrefix(table.getFullyQualifiedName(), ".%", true);
    if (nullOrEmpty(directTagsByHash)) {
      return Map.of();
    }
    List<TagLabel> allDirectTags =
        directTagsByHash.values().stream().flatMap(List::stream).collect(Collectors.toList());
    Map<String, List<TagLabel>> derivedTagsMap;
    try {
      derivedTagsMap = batchFetchDerivedTags(allDirectTags);
    } catch (Exception ex) {
      LOG.warn("Failed to fetch derived tags for column tag filter; matching direct tags only", ex);
      derivedTagsMap = Map.of();
    }
    Map<String, List<TagLabel>> effectiveTagsByHash = new HashMap<>();
    for (Map.Entry<String, List<TagLabel>> entry : directTagsByHash.entrySet()) {
      effectiveTagsByHash.put(
          entry.getKey(), addDerivedTagsWithPreFetched(entry.getValue(), derivedTagsMap));
    }
    return effectiveTagsByHash;
  }

  private boolean columnMatchesTagFilter(
      Column column, ColumnFilter columnFilter, Map<String, List<TagLabel>> tagsByHash) {
    List<TagLabel> tags =
        tagsByHash.get(FullyQualifiedName.buildHash(column.getFullyQualifiedName()));
    Set<String> columnTagFQNs =
        nullOrEmpty(tags)
            ? Set.of()
            : tags.stream().map(TagLabel::getTagFQN).collect(Collectors.toSet());
    return matchesTagGroup(columnTagFQNs, columnFilter.tagFQNs())
        && matchesTagGroup(columnTagFQNs, columnFilter.glossaryTermFQNs());
  }

  private boolean matchesTagGroup(Set<String> columnTagFQNs, Set<String> filterGroup) {
    return nullOrEmpty(filterGroup) || filterGroup.stream().anyMatch(columnTagFQNs::contains);
  }

  private List<Column> flattenTableColumns(List<Column> columns) {
    List<Column> flattened = new ArrayList<>();
    for (Column column : columns) {
      flattened.add(column);
      if (column.getChildren() != null && !column.getChildren().isEmpty()) {
        flattened.addAll(flattenTableColumns(column.getChildren()));
      }
    }
    return flattened;
  }

  private void indexPipelineStatus(Table table, PipelineObservability observability)
      throws IOException {
    if (observability.getPipeline() == null
        || observability.getPipeline().getFullyQualifiedName() == null) {
      return;
    }

    String pipelineFqn = observability.getPipeline().getFullyQualifiedName();
    String pipelineId =
        observability.getPipeline().getId() != null
            ? observability.getPipeline().getId().toString()
            : "";
    String pipelineName = observability.getPipeline().getName();

    Map<String, Object> doc = new HashMap<>();
    doc.put("pipelineId", pipelineId);
    doc.put("pipelineFqn", pipelineFqn);
    doc.put("pipelineName", pipelineName);
    doc.put("serviceType", table.getServiceType());
    doc.put("serviceName", table.getService() != null ? table.getService().getName() : "");
    doc.put("tableId", table.getId().toString());
    doc.put("tableFqn", table.getFullyQualifiedName());

    if (observability.getLastRunStatus() != null) {
      doc.put("executionStatus", observability.getLastRunStatus().value());
    }

    doc.put(
        "timestamp",
        observability.getLastRunTime() != null
            ? observability.getLastRunTime()
            : System.currentTimeMillis());

    if (observability.getStartTime() != null) {
      doc.put("startTime", observability.getStartTime());
    }

    if (observability.getEndTime() != null) {
      doc.put("endTime", observability.getEndTime());

      // Calculate runtime in milliseconds (endTime - startTime)
      if (observability.getStartTime() != null) {
        Long runtime = observability.getEndTime() - observability.getStartTime();
        doc.put("runtime", runtime);
      }
    }

    if (observability.getScheduleInterval() != null) {
      doc.put("scheduleInterval", observability.getScheduleInterval());
    }

    doc.put("deleted", false);
    doc.put("entityType", "pipelineStatus");
    // The run index is searched under the pipeline's access rules, so the document carries the
    // pipeline's access fields; one whose pipeline does not resolve is not written.
    doc.putAll(
        PipelineExecutionIndex.accessFields(
            PipelineExecutionIndex.withAccessFields(observability.getPipeline())));

    String docId = pipelineFqn + "_" + table.getId().toString();
    String docJson = JsonUtils.pojoToJson(doc);

    // Use getIndexOrAliasName to get the correct index name with prefix
    List<String> indexNames =
        searchRepository.writeIndexesFor(
            searchRepository.getIndexOrAliasName("pipeline_status_search_index"));
    for (String indexName : indexNames) {
      searchRepository.getSearchClient().createEntity(indexName, docId, docJson);
    }

    LOG.debug(
        "Indexed pipeline status for table {} and pipeline {} to {} with doc ID {}",
        table.getFullyQualifiedName(),
        pipelineFqn,
        indexNames,
        docId);
  }
}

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

package org.openmetadata.csv;

import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.ENTITY_TYPE_SEPARATOR;
import static org.openmetadata.csv.CsvUtil.FIELD_SEPARATOR;
import static org.openmetadata.csv.CsvUtil.INTERNAL_ARRAY_SEPARATOR;
import static org.openmetadata.csv.CsvUtil.fieldToColumns;
import static org.openmetadata.csv.CsvUtil.fieldToEntities;
import static org.openmetadata.csv.CsvUtil.fieldToExtensionStrings;
import static org.openmetadata.csv.CsvUtil.fieldToInternalArray;
import static org.openmetadata.csv.CsvUtil.recordToString;
import static org.openmetadata.service.Entity.DATABASE;
import static org.openmetadata.service.Entity.DATABASE_SCHEMA;
import static org.openmetadata.service.Entity.STORED_PROCEDURE;
import static org.openmetadata.service.Entity.TABLE;
import static org.openmetadata.service.events.ChangeEventHandler.copyChangeEvent;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkDisabledTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusive;
import static org.openmetadata.service.util.EntityUtil.findColumnWithChildren;
import static org.openmetadata.service.util.EntityUtil.getLocalColumnName;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVFormat.Builder;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.core.ConnectionException;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.StoredProcedureCode;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.StoredProcedure;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.StoredProcedureLanguage;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvErrorType;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.type.customProperties.TableConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.TypeRegistry;
import org.openmetadata.service.csv.CsvJobCancelledException;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry;
import org.openmetadata.service.governance.approval.StagedChange;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.ServiceAssetsCsv;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.PolicyDeniedException;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil.PatchResponse;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.openmetadata.service.util.ValidatorUtil;

/**
 * EntityCsv provides export and import capabilities for an entity. Each entity must implement the
 * abstract methods to provide entity specific processing functionality to export an entity to a CSV
 * record, and import an entity from a CSV record.
 */
@Slf4j
public abstract class EntityCsv<T extends EntityInterface<?>> {
  public static final String FIELD_ERROR_MSG = "#%s: Field %d error - %s";
  public static final String IMPORT_STATUS_HEADER = "status";
  public static final String IMPORT_STATUS_DETAILS = "details";
  public static final String IMPORT_SUCCESS = "success";
  public static final String IMPORT_FAILED = "failure";
  public static final String IMPORT_SKIPPED = "skipped";
  public static final String ENTITY_CREATED = "Entity created";
  public static final String ENTITY_UPDATED = "Entity updated";
  public static final String ENTITY_UNCHANGED = "Entity unchanged";
  public static final String ENTITY_PENDING_APPROVAL = "Pending approval";
  private static final String NAME_PATTERN_VALIDATION_PREFIX = "name must match ";
  private static final String EMAIL_FORMAT_VALIDATION = "email must be a well-formed email address";
  private static final BigDecimal LONG_MIN = BigDecimal.valueOf(Long.MIN_VALUE);
  private static final BigDecimal LONG_MAX = BigDecimal.valueOf(Long.MAX_VALUE);

  // Additional fields for export/import with multiple entity types
  public static final String FIELD_ENTITY_TYPE = "entityType";
  public static final String FIELD_FULLY_QUALIFIED_NAME = "fullyQualifiedName";

  public static final int DEFAULT_BATCH_SIZE = 100;
  private static final int MAX_LOOKUP_CACHE_SIZE = 1000;
  private static final Set<String> CACHEABLE_REFERENCE_TYPES =
      Set.of(
          Entity.USER,
          Entity.TEAM,
          Entity.TAG,
          Entity.DOMAIN,
          Entity.CLASSIFICATION,
          Entity.GLOSSARY_TERM,
          Entity.ROLE,
          Entity.POLICY,
          Entity.TEST_DEFINITION);

  // Glossary terms are imported and exported through GlossaryCsv, so they share its documentation.
  private static final Map<String, String> CSV_DOCUMENTATION_TYPES =
      Map.of(Entity.GLOSSARY_TERM, Entity.GLOSSARY);

  private final String entityType;
  private final List<CsvHeader> csvHeaders;
  private final List<String> expectedHeaders;
  protected final CsvImportResult importResult = new CsvImportResult();
  protected boolean processRecord; // When set to false record processing is discontinued
  private CsvImportProgressCallback importCallback;
  protected final Map<String, T> dryRunCreatedEntities = new HashMap<>();
  protected final String importedBy;
  // Whether a hook workflow gates each entity type, resolved once per import rather than per row.
  private final Map<String, Boolean> gatedEntityTypes = new HashMap<>();
  protected int recordIndex = 0;
  protected String rowEntityType = null;
  private final Set<Long> countedFailureRecords = new HashSet<>();

  // Queue for batching entity creates/updates - processed after each batch of CSV records
  protected final List<PendingEntityOperation> pendingEntityOperations = new ArrayList<>();
  // Track FQNs of entities in pendingEntityOperations for O(1) lookup
  protected final Set<String> pendingEntityFQNs = new HashSet<>();

  /** Holder for pending entity create/update operations */
  protected static class PendingEntityOperation {
    EntityInterface<?> entity;
    EntityInterface<?> originalEntity;
    CSVRecord csvRecord;
    String entityType;
    boolean isCreate;

    PendingEntityOperation(
        EntityInterface<?> entity,
        EntityInterface<?> originalEntity,
        CSVRecord csvRecord,
        String entityType,
        boolean isCreate) {
      this.entity = entity;
      this.originalEntity = originalEntity;
      this.csvRecord = csvRecord;
      this.entityType = entityType;
      this.isCreate = isCreate;
    }
  }

  // Queue for batching OpenSearch updates - processed after each batch of CSV records
  protected final List<EntityInterface<?>> pendingSearchIndexUpdates = new ArrayList<>();
  // Queue for batching change event inserts - processed after each batch of CSV records
  protected final List<String> pendingChangeEvents = new ArrayList<>();
  // Track CSV results to write after batch operations complete
  protected final Map<CSVRecord, String> pendingCsvResults = new LinkedHashMap<>();
  // When records are reordered for grouped execution, buffer formatted rows by original record
  // number so importResultsCsv is always emitted in original file order.
  private final TreeMap<Long, OrderedResultRow> orderedResultRows = new TreeMap<>();
  private boolean reorderingActive = false;

  // Bounded per-import lookup caches (hits and misses) to eliminate repeated DB lookups for shared
  // metadata references (owners, tags, glossary terms, domains, parent schemas) across large CSVs.
  private final Map<String, Optional<EntityReference>> referenceLookupCache =
      newBoundedCache(MAX_LOOKUP_CACHE_SIZE);
  private final Map<String, Optional<EntityInterface<?>>> entityLookupCache =
      newBoundedCache(MAX_LOOKUP_CACHE_SIZE);
  private final Map<String, DatabaseSchema> schemaLookupCache =
      newBoundedCache(MAX_LOOKUP_CACHE_SIZE);
  // Preloaded tables for the active batch, keyed by FQN; cleared at every batch flush.
  private final Map<String, Table> batchPreloadedTables = new HashMap<>();

  /** Cache for tables being modified during column imports - enables batching column updates */
  protected final Map<String, TableUpdateContext> pendingTableUpdates = new HashMap<>();

  /** Context for batched table column updates */
  protected static class TableUpdateContext {
    Table originalTable;
    Table updatedTable;
    List<CSVRecord> csvRecords = new ArrayList<>();
    // The PATCH the rows were authorized as before this batch wrote their table's own row, if it
    // did
    JsonPatch authorizedPatch;
    boolean refused;

    TableUpdateContext(Table original, Table updated) {
      this.originalTable = original;
      this.updatedTable = updated;
    }
  }

  private record OrderedResultRow(String status, String details, CSVRecord record) {}

  private static <K, V> Map<K, V> newBoundedCache(final int maxSize) {
    return Caffeine.newBuilder().maximumSize(maxSize).<K, V>build().asMap();
  }

  protected EntityCsv(String entityType, List<CsvHeader> csvHeaders, String importedBy) {
    this.entityType = entityType;
    this.csvHeaders = csvHeaders;
    this.expectedHeaders = CsvUtil.getHeaders(csvHeaders);
    this.importedBy = importedBy;
  }

  /** Import entities from a CSV file */
  public final CsvImportResult importCsv(String csv, boolean dryRun) throws IOException {
    return importCsv(csv, dryRun, null);
  }

  /** Import entities from a CSV file with progress callback */
  public final CsvImportResult importCsv(
      String csv, boolean dryRun, CsvImportProgressCallback callback) throws IOException {
    importResult.withDryRun(dryRun);
    List<CSVRecord> records = parse(csv);
    return importCsvRecords(records, dryRun, callback);
  }

  private CsvImportResult importCsvRecords(
      final List<CSVRecord> rawRecords,
      final boolean dryRun,
      final CsvImportProgressCallback callback)
      throws IOException {
    importResult.withDryRun(dryRun);
    importCallback = callback;
    final StringWriter writer = new StringWriter();
    final CSVPrinter resultsPrinter = getResultsCsv(csvHeaders, writer);
    if (resultsPrinter != null
        && !nullOrEmpty(rawRecords)
        && runImportLoop(rawRecords, resultsPrinter, callback)) {
      flushOrderedResultRows(resultsPrinter);
      setFinalStatus();
      importResult.withImportResultsCsv(writer.toString());
    }
    return importResult;
  }

  /** Imports every row; returns false when the header is invalid and no row was imported. */
  private boolean runImportLoop(
      final List<CSVRecord> rawRecords,
      final CSVPrinter resultsPrinter,
      final CsvImportProgressCallback callback)
      throws IOException {
    final boolean headersValid = validateHeaders(rawRecords.get(recordIndex++));
    if (headersValid) {
      final CsvRecordOrderer orderer = new CsvRecordOrderer(csvHeaders);
      reorderingActive = orderer.supportsHierarchyOrdering() && rawRecords.size() > 2;
      final List<CSVRecord> records = reorderingActive ? orderer.order(rawRecords) : rawRecords;
      final CsvBatchBoundary boundary = new CsvBatchBoundary(orderer, DEFAULT_BATCH_SIZE);
      final int totalRows = records.size() - 1;
      int batchNumber = 0;
      int rowsInBatch = 0;

      try {
        while (recordIndex < records.size()) {
          if (rowsInBatch == 0 && orderer.supportsHierarchyOrdering()) {
            preloadTablesForBatch(records, recordIndex, boundary);
          }
          processRecord(resultsPrinter, records);
          rowsInBatch++;

          if (boundary.endsBatch(records, recordIndex, rowsInBatch)) {
            flushBatch(resultsPrinter);
            batchNumber++;
            notifyProgress(callback, Math.min(recordIndex - 1, totalRows), totalRows, batchNumber);
            checkCancelled(callback);
            rowsInBatch = 0;
          }
        }

        flushBatch(resultsPrinter);
      } catch (RuntimeException | IOException e) {
        flushWrittenOnStop(e);
        throw e;
      }
    }
    return headersValid;
  }

  /**
   * An import stopped mid-batch (the database lost, or a row the importer cannot pin on itself)
   * has already written the entities an early dependency flush wrote. Their search documents and
   * change events are queued, and the queues hold only written entities, so they still go out.
   */
  private void flushWrittenOnStop(Exception stop) {
    try {
      flushPendingSearchIndexUpdates();
    } catch (RuntimeException e) {
      stop.addSuppressed(e);
    }
    try {
      flushPendingChangeEvents();
    } catch (RuntimeException e) {
      stop.addSuppressed(e);
    }
  }

  /** Runs after a batch is flushed, so a cancel never leaves stored rows unindexed. */
  private static void checkCancelled(final CsvImportProgressCallback callback) {
    if (callback != null) {
      callback.checkpoint();
    }
  }

  private void flushBatch(final CSVPrinter resultsPrinter) throws IOException {
    flushPendingEntityOperations();
    flushPendingTableUpdates(resultsPrinter);
    flushPendingCsvResults(resultsPrinter);
    flushPendingSearchIndexUpdates();
    flushPendingChangeEvents();
    batchPreloadedTables.clear();
  }

  private void notifyProgress(
      final CsvImportProgressCallback callback,
      final int rowsProcessed,
      final int totalRows,
      final int batchNumber) {
    if (callback != null) {
      final String message =
          String.format(
              "Processed %d of %d rows (batch %d)", rowsProcessed, totalRows, batchNumber);
      callback.onProgress(rowsProcessed, totalRows, batchNumber, message);
    }
  }

  private void preloadTablesForBatch(
      final List<CSVRecord> records, final int startIndex, final CsvBatchBoundary boundary) {
    final List<String> tableFqns = collectBatchColumnTableFqns(records, startIndex, boundary);
    if (!tableFqns.isEmpty()) {
      try {
        final TableRepository tableRepo = (TableRepository) Entity.getEntityRepository(TABLE);
        if (tableRepo != null && tableRepo.getPatchFields() != null) {
          final List<Table> loaded =
              tableRepo.getByNames(
                  null, tableFqns, tableRepo.getPatchFields(), Include.NON_DELETED);
          if (loaded != null) {
            for (Table table : loaded) {
              if (table != null && !nullOrEmpty(table.getFullyQualifiedName())) {
                batchPreloadedTables.put(table.getFullyQualifiedName(), table);
              }
            }
          }
        }
      } catch (RuntimeException e) {
        LOG.debug(
            "Bulk table preload skipped for batch of {} tables: {}",
            tableFqns.size(),
            e.getMessage());
      }
    }
  }

  private List<String> collectBatchColumnTableFqns(
      final List<CSVRecord> records, final int startIndex, final CsvBatchBoundary boundary) {
    final Set<String> distinct = new LinkedHashSet<>();
    int cursor = startIndex;
    int count = 0;
    while (cursor < records.size()) {
      final String tableFqn = boundary.tableOf(records.get(cursor));
      if (tableFqn != null
          && !pendingEntityFQNs.contains(tableFqn)
          && !pendingTableUpdates.containsKey(tableFqn)
          && !batchPreloadedTables.containsKey(tableFqn)) {
        distinct.add(tableFqn);
      }
      cursor++;
      count++;
      if (boundary.endsBatch(records, cursor, count)) {
        break;
      }
    }
    return new ArrayList<>(distinct);
  }

  private void flushOrderedResultRows(final CSVPrinter printer) throws IOException {
    if (!orderedResultRows.isEmpty()) {
      for (OrderedResultRow row : orderedResultRows.values()) {
        final List<String> recordList = listOf(row.status(), row.details());
        recordList.addAll(row.record().toList());
        printer.printRecord(recordList);
      }
      orderedResultRows.clear();
    }
  }

  /** Implement this method to a CSV record and turn it into an entity */
  protected abstract void createEntity(CSVPrinter resultsPrinter, List<CSVRecord> csvRecords)
      throws IOException;

  /** Additional entity-specific checks before the shared row-target check and preparation. */
  protected void authorizeRow(T original, T entity) {}

  public final String exportCsv(T entity) throws IOException {
    CsvFile csvFile = new CsvFile().withHeaders(csvHeaders);
    addRecord(csvFile, entity);
    return CsvUtil.formatCsv(csvFile);
  }

  public final String exportCsv(List<T> entities) throws IOException {
    return exportCsv(entities, null);
  }

  public final String exportCsv(List<T> entities, CsvExportProgressCallback callback)
      throws IOException {
    CsvFile csvFile = new CsvFile().withHeaders(csvHeaders);
    int total = entities.size();
    int exported = 0;
    int batchNumber = 0;

    for (T entity : entities) {
      if (callback != null) {
        callback.checkpoint();
      }
      addRecord(csvFile, entity);
      exported++;

      // Send progress notification after each batch
      if (exported % DEFAULT_BATCH_SIZE == 0 || exported == total) {
        batchNumber++;
        if (callback != null) {
          String message =
              String.format("Exported %d of %d entities (batch %d)", exported, total, batchNumber);
          callback.onProgress(exported, total, message);
        }
      }
    }
    return CsvUtil.formatCsv(csvFile);
  }

  public static CsvDocumentation getCsvDocumentation(String entityType, boolean recursive) {
    String effectiveEntityType = documentationType(entityType, recursive);
    LOG.info("Initializing CSV documentation for entity {}", effectiveEntityType);

    String path =
        String.format(
            ".*json/data/%s/%sCsvDocumentation\\.json$",
            Pattern.quote(effectiveEntityType), Pattern.quote(effectiveEntityType));
    try {
      List<String> jsonDataFiles = EntityUtil.getJsonDataResources(path);
      if (jsonDataFiles.isEmpty()) {
        throw EntityNotFoundException.byMessage(
            String.format("No CSV documentation exists for entity type %s", entityType));
      }
      String json =
          CommonUtil.getResourceAsStream(
              EntityRepository.class.getClassLoader(), jsonDataFiles.get(0));
      return JsonUtils.readValue(json, CsvDocumentation.class);
    } catch (IOException | JsonParsingException e) {
      throw new IllegalStateException(
          String.format(
              "Failed to load CSV documentation for entity %s from path %s",
              effectiveEntityType, path),
          e);
    }
  }

  // The services that list their assets share one layout, recursive or not.
  private static String documentationType(String entityType, boolean recursive) {
    String documentationType;
    if (ServiceAssetsCsv.hasAssetCsv(entityType)) {
      documentationType = ServiceAssetsCsv.DOCUMENTATION_TYPE;
    } else if (recursive) {
      documentationType = "entity";
    } else {
      documentationType = CSV_DOCUMENTATION_TYPES.getOrDefault(entityType, entityType);
    }
    return documentationType;
  }

  /** Implement this method to export an entity into a list of fields to create a CSV record */
  protected abstract void addRecord(CsvFile csvFile, T entity);

  /** Implement this method to export an entity into a list of fields to create a CSV record */
  public void addRecord(CsvFile csvFile, List<String> recordList) {
    List<List<String>> list = csvFile.getRecords();
    list.add(recordList);
    csvFile.withRecords(list);
  }

  /** Owner field is in entityType:entityName format */
  public List<EntityReference> getOwners(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      Function<Integer, String> invalidMessageCreator) {
    if (!processRecord) {
      return null;
    }
    String ownersRecord = csvRecord.get(fieldNumber);
    if (nullOrEmpty(ownersRecord)) {
      return null;
    }
    List<String> owners = listOrEmpty(CsvUtil.fieldToStrings(ownersRecord));
    List<EntityReference> refs = new ArrayList<>();
    for (String owner : owners) {
      List<String> ownerTypes = listOrEmpty(fieldToEntities(owner));
      if (ownerTypes.size() != 2) {
        deferredFailure(csvRecord, invalidMessageCreator.apply(fieldNumber));
        return Collections.emptyList();
      }
      EntityReference ownerRef =
          getEntityReference(printer, csvRecord, fieldNumber, ownerTypes.get(0), ownerTypes.get(1));
      if (ownerRef != null) {
        refs.add(ownerRef);
      }
    }
    return refs.isEmpty() ? null : refs;
  }

  public List<EntityReference> getOwners(CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) {
    return getOwners(printer, csvRecord, fieldNumber, EntityCsv::invalidOwner);
  }

  public List<EntityReference> getReviewers(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) {
    return getOwners(printer, csvRecord, fieldNumber, EntityCsv::invalidReviewer);
  }

  public List<EntityReference> getDomains(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) {
    if (!processRecord) {
      return null;
    }
    String domainsRecord = csvRecord.get(fieldNumber);
    if (nullOrEmpty(domainsRecord)) {
      return null;
    }
    List<String> domains = listOrEmpty(CsvUtil.fieldToStrings(domainsRecord));
    List<EntityReference> refs = new ArrayList<>();
    for (String domain : domains) {
      EntityReference domainRef =
          getEntityReference(printer, csvRecord, fieldNumber, Entity.DOMAIN, domain);
      if (domainRef != null) {
        refs.add(domainRef);
      }
    }
    return refs;
  }

  /**
   * An empty domain column clears direct domains (unchanged behavior) but must not wipe the
   * entity's inherited domains: they are never exported to the CSV, and rules such as "Data Product
   * Domain Validation" need them to evaluate the entity's effective domain. So on an empty column
   * only the inherited references from the already-loaded entity are carried over; they are dropped
   * again after rule evaluation (see {@link #dropInheritedDomains}), so they are never persisted as
   * a direct domain.
   */
  public List<EntityReference> getDomains(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      List<EntityReference> existingDomains) {
    List<EntityReference> result = null;
    if (processRecord) {
      List<EntityReference> parsedFromCsv = getDomains(printer, csvRecord, fieldNumber);
      result = parsedFromCsv;
      if (parsedFromCsv == null) {
        List<EntityReference> inheritedDomains =
            listOrEmpty(existingDomains).stream()
                .filter(domain -> Boolean.TRUE.equals(domain.getInherited()))
                .toList();
        result = inheritedDomains.isEmpty() ? null : inheritedDomains;
      }
    }
    return result;
  }

  /**
   * Inherited domains are supplied to an updated entity only so platform rules evaluate against its
   * effective domain. The import persistence path stores whatever domains the entity carries as
   * direct relationships, so the inherited ones must be removed once the rules have run; the entity
   * keeps re-inheriting from its parent on read.
   */
  private void dropInheritedDomains(EntityInterface<?> entity) {
    List<EntityReference> domains = entity.getDomains();
    if (!nullOrEmpty(domains)) {
      List<EntityReference> directDomains = new ArrayList<>();
      for (EntityReference domain : domains) {
        if (!Boolean.TRUE.equals(domain.getInherited())) {
          directDomains.add(domain);
        }
      }
      entity.setDomains(directDomains.isEmpty() ? null : directDomains);
    }
  }

  /** Owner field is in entityName format */
  public EntityReference getOwnerAsUser(CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) {
    if (!processRecord) {
      return null;
    }
    String owner = csvRecord.get(fieldNumber);
    if (nullOrEmpty(owner)) {
      return null;
    }
    return getEntityReference(printer, csvRecord, fieldNumber, Entity.USER, owner);
  }

  protected final Boolean getBoolean(CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) {
    String field = csvRecord.get(fieldNumber);
    if (nullOrEmpty(field)) {
      return null;
    }
    if (field.equals(Boolean.TRUE.toString())) {
      return true;
    }
    if (field.equals(Boolean.FALSE.toString())) {
      return false;
    }
    deferredFailure(csvRecord, invalidBoolean(fieldNumber, field));
    return false;
  }

  protected final EntityReference getEntityReference(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber, String entityType) {
    if (!processRecord) {
      return null;
    }
    String fqn = csvRecord.get(fieldNumber);
    return getEntityReference(printer, csvRecord, fieldNumber, entityType, fqn);
  }

  protected EntityInterface<?> getEntityByName(String entityType, String fqn) {
    EntityInterface<?> entity =
        entityType.equals(this.entityType) ? dryRunCreatedEntities.get(fqn) : null;
    if (entity == null) {
      if (isCacheableLookup(entityType)) {
        final String cacheKey = entityType + ":" + fqn;
        Optional<EntityInterface<?>> cached = entityLookupCache.get(cacheKey);
        if (cached == null) {
          EntityRepository<?> entityRepository = Entity.getEntityRepository(entityType);
          cached = Optional.ofNullable(entityRepository.findByNameOrNull(fqn, Include.NON_DELETED));
          entityLookupCache.put(cacheKey, cached);
        }
        entity = cached.orElse(null);
      } else {
        EntityRepository<?> entityRepository = Entity.getEntityRepository(entityType);
        entity = entityRepository.findByNameOrNull(fqn, Include.NON_DELETED);
      }
    }
    return entity;
  }

  protected EntityReference getEntityReferenceByName(String entityType, String fqn) {
    EntityInterface<?> entity =
        entityType.equals(this.entityType) ? dryRunCreatedEntities.get(fqn) : null;
    final EntityReference resolved;
    if (entity != null) {
      resolved = entity.getEntityReference();
    } else if (isCacheableLookup(entityType)) {
      resolved = resolveCachedEntityReference(entityType, fqn);
    } else {
      resolved = Entity.getEntityReferenceByName(entityType, fqn, Include.NON_DELETED);
    }
    return resolved;
  }

  private boolean isCacheableLookup(final String targetType) {
    return !targetType.equals(this.entityType) && CACHEABLE_REFERENCE_TYPES.contains(targetType);
  }

  private EntityReference resolveCachedEntityReference(final String targetType, final String fqn) {
    final String cacheKey = targetType + ":" + fqn;
    Optional<EntityReference> cached = referenceLookupCache.get(cacheKey);
    if (cached == null) {
      try {
        cached = Optional.of(Entity.getEntityReferenceByName(targetType, fqn, Include.NON_DELETED));
      } catch (EntityNotFoundException ex) {
        referenceLookupCache.put(cacheKey, Optional.empty());
        throw ex;
      }
      referenceLookupCache.put(cacheKey, cached);
    }
    if (cached.isEmpty()) {
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(targetType, fqn));
    }
    return cached.get();
  }

  protected final EntityReference getEntityReference(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber, String entityType, String fqn) {
    if (nullOrEmpty(fqn)) {
      return null;
    }
    try {
      return getEntityReferenceByName(entityType, fqn);
    } catch (EntityNotFoundException ex) {
      deferredFailure(csvRecord, entityNotFound(fieldNumber, entityType, fqn));
      return null;
    }
  }

  protected final List<EntityReference> getEntityReferences(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber, String entityType) {
    if (!processRecord) {
      return null;
    }
    String fqns = csvRecord.get(fieldNumber);
    if (nullOrEmpty(fqns)) {
      return null;
    }
    List<String> fqnList = listOrEmpty(CsvUtil.fieldToStrings(fqns));
    List<EntityReference> refs = new ArrayList<>();
    for (String fqn : fqnList) {
      EntityReference ref = getEntityReference(printer, csvRecord, fieldNumber, entityType, fqn);
      if (!processRecord) {
        return null;
      }
      if (ref != null) {
        refs.add(ref);
      }
    }
    refs.sort(Comparator.comparing(EntityReference::getName));
    return refs.isEmpty() ? null : refs;
  }

  protected final List<EntityReference> getEntityReferencesForGlossaryTerms(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber) {
    if (!processRecord) {
      return null;
    }
    String fqns = csvRecord.get(fieldNumber);
    if (nullOrEmpty(fqns)) {
      return null;
    }
    List<String> fqnList = listOrEmpty(CsvUtil.fieldToStrings(fqns));
    List<EntityReference> refs = new ArrayList<>();
    for (String fqn : fqnList) {
      EntityInterface<?> entity = getEntityByName(Entity.GLOSSARY_TERM, fqn);
      if (entity == null) {
        deferredFailure(csvRecord, entityNotFound(fieldNumber, Entity.GLOSSARY_TERM, fqn));
        return null;
      }

      // Validate that the glossary term has APPROVED status
      org.openmetadata.schema.entity.data.GlossaryTerm term =
          (org.openmetadata.schema.entity.data.GlossaryTerm) entity;
      if (term.getEntityStatus() != org.openmetadata.schema.type.EntityStatus.APPROVED) {
        LOG.error(
            "[VALIDATION] VALIDATION FAILED! Term '{}' status is {} not APPROVED",
            fqn,
            term.getEntityStatus());
        deferredFailure(
            csvRecord,
            invalidField(
                fieldNumber,
                String.format(
                    "Glossary term '%s' must have APPROVED status to be linked. Current status: %s",
                    fqn, term.getEntityStatus())));
        return null;
      }
      refs.add(entity.getEntityReference());
    }
    refs.sort(Comparator.comparing(EntityReference::getName));
    return refs.isEmpty() ? null : refs;
  }

  protected final List<TagLabel> getTagLabels(
      CSVPrinter printer,
      CSVRecord csvRecord,
      List<Pair<Integer, TagSource>> fieldNumbersWithSource) {
    if (!processRecord) {
      return null;
    }
    List<TagLabel> tagLabels = new ArrayList<>();
    for (Pair<Integer, TagSource> pair : fieldNumbersWithSource) {
      int fieldNumbers = pair.getLeft();
      TagSource source = pair.getRight();
      List<EntityReference> refs =
          source == TagSource.CLASSIFICATION
              ? getEntityReferences(printer, csvRecord, fieldNumbers, Entity.TAG)
              : getEntityReferencesForGlossaryTerms(printer, csvRecord, fieldNumbers);
      if (processRecord && !nullOrEmpty(refs)) {
        for (EntityReference ref : refs) {
          tagLabels.add(new TagLabel().withSource(source).withTagFQN(ref.getFullyQualifiedName()));
        }
      }
    }

    // Validate tag mutual exclusivity for dry run to match actual import validation
    if (Boolean.TRUE.equals(importResult.getDryRun()) && !nullOrEmpty(tagLabels)) {
      try {
        List<TagLabel> derivedTags = addDerivedTags(tagLabels);
        checkMutuallyExclusive(derivedTags);
        checkDisabledTags(derivedTags);
      } catch (IllegalArgumentException ex) {
        deferredFailure(csvRecord, ex.getMessage());
        return null;
      }
    }

    return tagLabels;
  }

  protected AssetCertification getCertificationLabels(String certificationTag) {
    if (nullOrEmpty(certificationTag)) {
      return null;
    }
    TagLabel certificationLabel =
        new TagLabel().withTagFQN(certificationTag).withSource(TagLabel.TagSource.CLASSIFICATION);

    return new AssetCertification()
        .withTagLabel(certificationLabel)
        .withAppliedDate(System.currentTimeMillis())
        .withExpiryDate(System.currentTimeMillis());
  }

  public Map<String, Object> getExtension(CSVPrinter printer, CSVRecord csvRecord, int fieldNumber)
      throws IOException {
    String extensionString = csvRecord.get(fieldNumber);
    if (nullOrEmpty(extensionString)) {
      return null;
    }

    Map<String, Object> extensionMap = new HashMap<>();

    for (String extensions : fieldToExtensionStrings(extensionString)) {
      // Split on the first occurrence of ENTITY_TYPE_SEPARATOR to get key-value pair
      int separatorIndex = extensions.indexOf(ENTITY_TYPE_SEPARATOR);

      if (separatorIndex == -1) {
        deferredFailure(csvRecord, invalidExtension(fieldNumber, extensions, "null"));
        return null;
      }

      String key = extensions.substring(0, separatorIndex);
      String value = extensions.substring(separatorIndex + 1);

      if (key.isEmpty()) {
        deferredFailure(csvRecord, invalidExtension(fieldNumber, key, value));
        return null;
      }
      if (value.isEmpty()) {
        continue;
      }
      extensionMap.put(key, value);
    }

    validateExtension(printer, fieldNumber, csvRecord, extensionMap);
    return extensionMap;
  }

  private String currentEntityType() {
    return rowEntityType != null ? rowEntityType : entityType;
  }

  private void validateExtension(
      CSVPrinter printer, int fieldNumber, CSVRecord csvRecord, Map<String, Object> extensionMap)
      throws IOException {
    String effectiveEntityType = currentEntityType();
    for (Map.Entry<String, Object> entry : extensionMap.entrySet()) {
      String fieldName = entry.getKey();
      Object fieldValue = entry.getValue();

      Schema jsonSchema = TypeRegistry.instance().getSchema(effectiveEntityType, fieldName);
      if (jsonSchema == null) {
        deferredFailure(csvRecord, invalidCustomPropertyKey(fieldNumber, fieldName));
        return;
      }
      String customPropertyType =
          TypeRegistry.getCustomPropertyType(effectiveEntityType, fieldName);
      String propertyConfig = TypeRegistry.getCustomPropertyConfig(effectiveEntityType, fieldName);

      switch (customPropertyType) {
        case "entityReference", "entityReferenceList" -> {
          boolean isList = "entityReferenceList".equals(customPropertyType);
          fieldValue =
              parseEntityReferences(printer, csvRecord, fieldNumber, fieldValue.toString(), isList);
        }
        case "date-cp", "dateTime-cp", "time-cp" -> fieldValue =
            parseFormattedDateTimeField(
                printer,
                csvRecord,
                fieldNumber,
                fieldName,
                fieldValue.toString(),
                customPropertyType,
                propertyConfig);
        case "enum" -> fieldValue =
            parseEnumType(
                printer,
                csvRecord,
                fieldNumber,
                fieldName,
                customPropertyType,
                fieldValue,
                propertyConfig);
        case "timeInterval" -> fieldValue =
            parseTimeInterval(printer, csvRecord, fieldNumber, fieldName, fieldValue);
        case "number" -> fieldValue =
            parseNumberField(csvRecord, fieldNumber, fieldName, customPropertyType, fieldValue);
        case "integer", "timestamp" -> fieldValue =
            parseLongField(
                printer, csvRecord, fieldNumber, fieldName, customPropertyType, fieldValue);
        case "table-cp" -> fieldValue =
            parseTableType(printer, csvRecord, fieldNumber, fieldName, fieldValue, propertyConfig);
        case "hyperlink-cp" -> fieldValue =
            parseHyperlink(csvRecord, fieldNumber, fieldName, fieldValue.toString());

        default -> {}
      }
      // Validate the field against the JSON schema
      validateAndUpdateExtension(
          printer,
          csvRecord,
          fieldNumber,
          fieldName,
          fieldValue,
          customPropertyType,
          extensionMap,
          jsonSchema);
    }
  }

  private Object parseEntityReferences(
      CSVPrinter printer, CSVRecord csvRecord, int fieldNumber, String fieldValue, boolean isList) {
    List<EntityReference> entityReferences = new ArrayList<>();

    List<String> entityRefStrings =
        isList
            ? listOrEmpty(fieldToInternalArray(fieldValue))
            : Collections.singletonList(fieldValue);

    for (String entityRefStr : entityRefStrings) {
      List<String> entityRefTypeAndValue = listOrEmpty(fieldToEntities(entityRefStr));

      if (entityRefTypeAndValue.size() == 2) {
        EntityReference entityRef =
            getEntityReference(
                printer,
                csvRecord,
                fieldNumber,
                entityRefTypeAndValue.get(0),
                entityRefTypeAndValue.get(1));
        Optional.ofNullable(entityRef)
            .map(EntityCsv::storedReference)
            .ifPresent(entityReferences::add);
      }
    }

    return isList ? entityReferences : entityReferences.isEmpty() ? null : entityReferences.get(0);
  }

  /**
   * The import resolves each reference on the server, so a value keeps only what identifies the
   * target; the target's own fields (e.g. its description) are not copied into the holder.
   */
  private static EntityReference storedReference(EntityReference resolved) {
    return new EntityReference()
        .withId(resolved.getId())
        .withType(resolved.getType())
        .withName(resolved.getName())
        .withFullyQualifiedName(resolved.getFullyQualifiedName());
  }

  protected String parseFormattedDateTimeField(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      String fieldValue,
      String fieldType,
      String propertyConfig) {
    try {
      DateTimeFormatter formatter = DateTimeFormatter.ofPattern(propertyConfig, Locale.ENGLISH);

      return switch (fieldType) {
        case "date-cp" -> {
          TemporalAccessor date = formatter.parse(fieldValue);
          yield formatter.format(date);
        }
        case "dateTime-cp" -> {
          LocalDateTime dateTime = LocalDateTime.parse(fieldValue, formatter);
          yield dateTime.format(formatter);
        }
        case "time-cp" -> {
          LocalTime time = LocalTime.parse(fieldValue, formatter);
          yield time.format(formatter);
        }
        default -> throw new IllegalStateException("Unexpected value: " + fieldType);
      };
    } catch (DateTimeParseException e) {
      deferredFailure(
          csvRecord,
          invalidCustomPropertyFieldFormat(fieldNumber, fieldName, fieldType, propertyConfig));
      return null;
    }
  }

  private Map<String, Long> parseTimeInterval(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      Object fieldValue) {
    List<String> timestampValues = fieldToEntities(fieldValue.toString());
    Map<String, Long> timestampMap = new HashMap<>();
    if (timestampValues.size() == 2) {
      try {
        timestampMap.put("start", Long.parseLong(timestampValues.get(0)));
        timestampMap.put("end", Long.parseLong(timestampValues.get(1)));
      } catch (NumberFormatException e) {
        deferredFailure(
            csvRecord,
            invalidCustomPropertyValue(
                fieldNumber, fieldName, "timeInterval", fieldValue.toString()));
        return null;
      }
    } else {
      deferredFailure(
          csvRecord,
          invalidCustomPropertyFieldFormat(fieldNumber, fieldName, "timeInterval", "start:end"));
      return null;
    }
    return timestampMap;
  }

  private Object parseNumberField(
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      String customPropertyType,
      Object fieldValue) {
    String rawValue = fieldValue.toString();
    Number parsed = null;
    try {
      // BigDecimal validates standard decimal syntax so Double.parseDouble cannot accept NaN,
      // Infinity, hex floats, whitespace, or Java type suffixes like "1.5d".
      BigDecimal decimal = new BigDecimal(rawValue);
      parsed = toNumericValue(rawValue, decimal);
    } catch (NumberFormatException e) {
      LOG.debug("Failed to parse '{}' as {}: {}", rawValue, customPropertyType, e.getMessage());
    }
    if (parsed == null) {
      deferredFailure(
          csvRecord,
          invalidCustomPropertyValue(fieldNumber, fieldName, customPropertyType, rawValue));
    }
    return parsed;
  }

  private static Number toNumericValue(String rawValue, BigDecimal decimal) {
    Number parsed = null;
    boolean isIntegerLiteral =
        rawValue.indexOf('.') < 0 && rawValue.indexOf('e') < 0 && rawValue.indexOf('E') < 0;
    if (isIntegerLiteral && decimal.compareTo(LONG_MIN) >= 0 && decimal.compareTo(LONG_MAX) <= 0) {
      long value = decimal.longValueExact();
      if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
        parsed = (int) value;
      } else {
        parsed = value;
      }
    } else {
      double value = Double.parseDouble(rawValue);
      if (Double.isFinite(value)) {
        parsed = value;
      }
    }
    return parsed;
  }

  private Object parseLongField(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      String customPropertyType,
      Object fieldValue) {
    try {
      return Long.parseLong(fieldValue.toString());
    } catch (NumberFormatException e) {
      deferredFailure(
          csvRecord,
          invalidCustomPropertyValue(
              fieldNumber, fieldName, customPropertyType, fieldValue.toString()));
      return null;
    }
  }

  private Object parseTableType(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      Object fieldValue,
      String propertyConfig)
      throws IOException {
    List<String> tableValues = listOrEmpty(fieldToInternalArray(fieldValue.toString()));
    List<Map<String, String>> rows = new ArrayList<>();
    TableConfig tableConfig =
        JsonUtils.treeToValue(JsonUtils.readTree(propertyConfig), TableConfig.class);

    for (String row : tableValues) {
      List<String> columns = listOrEmpty(fieldToColumns(row));
      Map<String, String> rowMap = new LinkedHashMap<>();
      Iterator<String> columnIterator = tableConfig.getColumns().iterator();
      Iterator<String> valueIterator = columns.iterator();

      if (columns.size() > tableConfig.getColumns().size()) {
        deferredFailure(
            csvRecord,
            invalidCustomPropertyValue(
                fieldNumber,
                fieldName,
                "table",
                "Column count should be less than or equal to " + tableConfig.getColumns().size()));
        return null;
      }

      while (columnIterator.hasNext() && valueIterator.hasNext()) {
        rowMap.put(columnIterator.next(), valueIterator.next());
      }

      rows.add(rowMap);
    }

    Map<String, Object> tableJson = new LinkedHashMap<>();
    tableJson.put("rows", rows);
    tableJson.put("columns", tableConfig.getColumns());
    return tableJson;
  }

  private Object parseEnumType(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      String customPropertyType,
      Object fieldValue,
      String propertyConfig) {
    List<String> enumKeys = listOrEmpty(fieldToInternalArray(fieldValue.toString()));
    try {
      EntityRepository.validateEnumKeys(fieldName, JsonUtils.valueToTree(enumKeys), propertyConfig);
    } catch (Exception e) {
      deferredFailure(
          csvRecord,
          invalidCustomPropertyValue(fieldNumber, fieldName, customPropertyType, e.getMessage()));
    }
    return enumKeys.isEmpty() ? null : enumKeys;
  }

  /**
   * A hyperlink is its URL, then optionally {@code |} and its display text
   * (ADR:2026-12-04-a-csv-writes-a-hyperlink-as-its-url-then-its-display-text). A URL cannot hold
   * a raw {@code |}, so the first one ends it, and the display text may contain more. The URL must
   * use http or https, as the API requires.
   */
  private Map<String, String> parseHyperlink(
      CSVRecord csvRecord, int fieldNumber, String fieldName, String fieldValue) {
    int separator = fieldValue.indexOf(INTERNAL_ARRAY_SEPARATOR);
    String url = (separator < 0 ? fieldValue : fieldValue.substring(0, separator)).trim();
    String displayText = separator < 0 ? "" : fieldValue.substring(separator + 1);
    Map<String, String> hyperlink = null;
    try {
      if (url.isEmpty()) {
        throw new IllegalArgumentException("a hyperlink needs a URL");
      }
      EntityRepository.validateHyperlinkUrl(JsonUtils.valueToTree(Map.of("url", url)), fieldName);
      hyperlink = new LinkedHashMap<>();
      hyperlink.put("url", url);
      if (!displayText.isBlank()) {
        hyperlink.put("displayText", displayText);
      }
    } catch (IllegalArgumentException e) {
      deferredFailure(
          csvRecord,
          invalidCustomPropertyValue(
              fieldNumber, fieldName, "hyperlink-cp", fieldValue + " (" + e.getMessage() + ")"));
    }
    return hyperlink;
  }

  private void validateAndUpdateExtension(
      CSVPrinter printer,
      CSVRecord csvRecord,
      int fieldNumber,
      String fieldName,
      Object fieldValue,
      String customPropertyType,
      Map<String, Object> extensionMap,
      Schema jsonSchema) {
    if (fieldValue != null) {
      JsonNode jsonNodeValue = JsonUtils.convertValue(fieldValue, JsonNode.class);

      List<Error> validationMessages = jsonSchema.validate(jsonNodeValue);
      if (!validationMessages.isEmpty()) {
        deferredFailure(
            csvRecord,
            invalidCustomPropertyValue(
                fieldNumber, fieldName, customPropertyType, validationMessages.toString()));
      } else {
        extensionMap.put(fieldName, fieldValue);
      }
    }
  }

  public static String[] getResultHeaders(List<CsvHeader> csvHeaders) {
    List<String> importResultsCsvHeader = listOf(IMPORT_STATUS_HEADER, IMPORT_STATUS_DETAILS);
    importResultsCsvHeader.addAll(CsvUtil.getHeaders(csvHeaders));
    return importResultsCsvHeader.toArray(new String[0]);
  }

  // Create a CSVPrinter to capture the import results
  private CSVPrinter getResultsCsv(List<CsvHeader> csvHeaders, StringWriter writer) {
    CSVFormat format =
        Builder.create(CSVFormat.DEFAULT).setHeader(getResultHeaders(csvHeaders)).build();
    try {
      return new CSVPrinter(writer, format);
    } catch (IOException e) {
      documentFailure(failed(e.getMessage(), CsvErrorType.UNKNOWN));
    }
    return null;
  }

  public List<CSVRecord> parse(String csv) {
    Reader in = new StringReader(csv);
    try {
      return restoreFormulas(CSVFormat.DEFAULT.parse(in).getRecords());
    } catch (IOException e) {
      documentParserFailure(e);
    } catch (UncheckedIOException e) {
      // Commons CSV wraps lexer errors met while iterating records (e.g. a stray character after
      // a closing quote) in UncheckedIOException.
      documentParserFailure(e.getCause());
    }
    return null;
  }

  // Returns null on a parser failure, like parse(String), so importCsv(records) aborts cleanly.
  public List<CSVRecord> parse(String csv, boolean recursive) {
    List<CSVRecord> records = null;
    try {
      final CSVFormat format =
          Builder.create(CSVFormat.DEFAULT).setQuote('"').setIgnoreEmptyLines(true).build();
      final List<CSVRecord> parsed = format.parse(new StringReader(csv)).getRecords();
      if (parsed.isEmpty() || !needsRecursiveNormalization(parsed)) {
        records = parsed;
      } else {
        records = normalizeRecursiveRecords(parsed);
      }
    } catch (IOException e) {
      documentParserFailure(e);
    } catch (UncheckedIOException e) {
      documentParserFailure(e.getCause());
    }
    return records;
  }

  private boolean needsRecursiveNormalization(final List<CSVRecord> parsed) {
    boolean needsNormalization = false;
    for (int index = 1; index < parsed.size() && !needsNormalization; index++) {
      final CSVRecord record = parsed.get(index);
      if (record.size() != csvHeaders.size()) {
        needsNormalization = true;
      } else {
        for (int col = 0; col < record.size() && !needsNormalization; col++) {
          final String value = record.get(col);
          if (!value.equals(CsvUtil.restoreFormula(value))) {
            needsNormalization = true;
          }
        }
      }
    }
    return needsNormalization;
  }

  private List<CSVRecord> normalizeRecursiveRecords(final List<CSVRecord> parsed)
      throws IOException {
    final List<String> headers = parsed.getFirst().toList();
    final List<List<String>> fixedRows = new ArrayList<>(parsed.size());
    fixedRows.add(headers);
    for (int index = 1; index < parsed.size(); index++) {
      final CSVRecord record = parsed.get(index);
      final List<String> fixedRow = new ArrayList<>(csvHeaders.size());
      for (String value : record) {
        fixedRow.add(CsvUtil.restoreFormula(value));
      }
      fixedRows.add(padOrTrimColumns(fixedRow));
    }
    return convertToCSVRecords(fixedRows, headers);
  }

  private void documentParserFailure(IOException exception) {
    documentFailure(
        failed(CsvParseErrorMessage.describe(exception.getMessage()), CsvErrorType.PARSER_FAILURE));
  }

  // CSVRecord is immutable, so records with escaped formula cells are re-printed and re-parsed.
  private static List<CSVRecord> restoreFormulas(List<CSVRecord> records) throws IOException {
    boolean anyEscaped =
        records.stream()
            .flatMap(CSVRecord::stream)
            .anyMatch(value -> !value.equals(CsvUtil.restoreFormula(value)));
    if (!anyEscaped) {
      return records;
    }
    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      for (CSVRecord csvRecord : records) {
        printer.printRecord(csvRecord.stream().map(CsvUtil::restoreFormula).toList());
      }
    }
    return CSVFormat.DEFAULT.parse(new StringReader(writer.toString())).getRecords();
  }

  private List<CSVRecord> convertToCSVRecords(List<List<String>> fixedRows, List<String> headers)
      throws IOException {
    StringWriter stringWriter = new StringWriter();

    CSVPrinter csvPrinter =
        new CSVPrinter(stringWriter, CSVFormat.DEFAULT.withHeader(headers.toArray(new String[0])));

    // Write updated records
    for (List<String> row : fixedRows) {
      csvPrinter.printRecord(row);
    }
    csvPrinter.flush();

    // Parse CSV again with headers
    Reader in = new StringReader(stringWriter.toString());
    CSVParser parser = CSVFormat.DEFAULT.withFirstRecordAsHeader().parse(in);
    return new ArrayList<>(parser.getRecords());
  }

  private List<String> padOrTrimColumns(List<String> row) {
    List<String> fixedRow = new ArrayList<>(row);

    // If row has fewer columns than expected, add empty columns
    while (fixedRow.size() < csvHeaders.size()) {
      fixedRow.add("");
    }

    // If row has more columns than expected, trim extra ones
    while (fixedRow.size() > csvHeaders.size()) {
      fixedRow.remove(fixedRow.size() - 1);
    }
    return fixedRow;
  }

  private boolean validateHeaders(CSVRecord csvRecord) {
    if (expectedHeaders.equals(csvRecord.toList())) {
      return true;
    }
    importResult.withNumberOfRowsProcessed(1);
    importResult.withNumberOfRowsFailed(1);
    documentFailure(invalidHeader(recordToString(expectedHeaders), recordToString(csvRecord)));
    return false;
  }

  /**
   * Processes one row. A row that throws fails on its own and the import goes on: one bad value in
   * a large file must not abort every other row. Cancellation and a lost database connection still
   * stop the import.
   */
  private void processRecord(CSVPrinter resultsPrinter, List<CSVRecord> csvRecords)
      throws IOException {
    processRecord = true;
    int rowIndex = recordIndex;
    try {
      createEntity(resultsPrinter, csvRecords);
    } catch (CsvJobCancelledException | ConnectionException e) {
      throw e;
    } catch (RuntimeException e) {
      // An importer that takes several rows in one call (TableCsv) fails its own rows; what still
      // escapes such a call cannot be pinned on one row, so it fails the import as before.
      if (recordIndex > rowIndex + 1) {
        throw e;
      }
      LOG.debug("CSV row {} failed", rowIndex, e);
      recordIndex = Math.max(recordIndex, rowIndex + 1);
      importResult.withNumberOfRowsProcessed(recordIndex - 1);
      deferredFailure(csvRecords.get(rowIndex), failed(failureMessage(e), CsvErrorType.UNKNOWN));
    }
  }

  public final CSVRecord getNextRecord(
      CSVPrinter resultsPrinter, List<CsvHeader> csvHeaders, List<CSVRecord> csvRecords)
      throws IOException {
    CSVRecord csvRecord = csvRecords.get(recordIndex++);
    // Counted per row read, so an importer that reads every row in one call (e.g. test cases)
    // sees the running count.
    importResult.withNumberOfRowsProcessed(recordIndex - 1);
    // Every row must have total fields corresponding to the number of headers
    if (csvHeaders.size() != csvRecord.size()) {
      deferredFailure(csvRecord, invalidFieldCount(expectedHeaders.size(), csvRecord.size()));
      return null;
    }

    // Check if required values are present
    List<String> errors = new ArrayList<>();
    for (int i = 0; i < csvHeaders.size(); i++) {
      String field = csvRecord.get(i);
      boolean fieldRequired = Boolean.TRUE.equals(csvHeaders.get(i).getRequired());
      if (fieldRequired && nullOrEmpty(field)) {
        errors.add(fieldRequired(i));
      }
    }

    if (!errors.isEmpty()) {
      importFailure(resultsPrinter, String.join(FIELD_SEPARATOR, errors), csvRecord);
      return null;
    }
    return csvRecord;
  }

  public final CSVRecord getNextRecord(CSVPrinter resultsPrinter, List<CSVRecord> csvRecords)
      throws IOException {
    return getNextRecord(resultsPrinter, csvHeaders, csvRecords);
  }

  @Transaction
  protected void createEntity(CSVPrinter resultsPrinter, CSVRecord csvRecord, T entity)
      throws IOException {
    entity.setId(UUID.randomUUID());
    entity.setUpdatedBy(importedBy);
    entity.setUpdatedAt(System.currentTimeMillis());
    EntityRepository<T> repository = (EntityRepository<T>) Entity.getEntityRepository(entityType);
    Response.Status responseStatus;
    String violations = ValidatorUtil.validate(entity);
    if (violations != null) {
      // JSON schema based validation failed for the entity
      importFailure(resultsPrinter, violations, csvRecord);
      return;
    }
    try {
      // Set FQN first so findMatchForImport can search by FQN
      repository.setFullyQualifiedName(entity);
      // In case of updating entity, prepareInternal as update=True
      T original = repository.findMatchForImport(entity);
      authorizeRow(original, entity);
      boolean isUpdate = original != null;
      authorizeRow(entityType, original, entity);
      if (rejectBlankedUpdate(resultsPrinter, csvRecord, original, entity)) {
        return;
      }

      // Validate entity against platform rules (for BOTH dry run and actual import)
      if (isUpdate) {
        RuleEngine.getInstance().evaluateUpdate(original, entity);
        repository.applyEntityStatusRulesForImport(original, entity, importedBy);
      } else {
        RuleEngine.getInstance().evaluate(entity);
      }
      dropInheritedDomains(entity);

      if (Boolean.FALSE.equals(importResult.getDryRun())) { // If not dry run, create the entity
        if (isUpdate) {
          entity.setId(original.getId());
        } else {
          entity.setId(UUID.randomUUID());
        }

        // Track the entity for immediate lookup by subsequent CSV rows in the same batch BEFORE
        // prepareInternal
        dryRunCreatedEntities.put(entity.getFullyQualifiedName(), entity);
        try {
          repository.prepareInternal(entity, isUpdate);
        } catch (EntityNotFoundException ex) {
          // If entity is not found, checking if we have pending operations
          if (!pendingEntityOperations.isEmpty()) {
            flushPendingEntityOperations();
            repository.prepareInternal(entity, isUpdate);
          } else {
            throw ex;
          }
        }
        if (stagedForApproval(csvRecord, entityType, original, entity)) {
          return;
        }
        // Queue for batch processing instead of immediate persist
        pendingEntityOperations.add(
            new PendingEntityOperation(entity, original, csvRecord, entityType, !isUpdate));
        pendingEntityFQNs.add(entity.getFullyQualifiedName());
        responseStatus = isUpdate ? Response.Status.OK : Response.Status.CREATED;
      } else { // Dry run don't create the entity
        if (stagedForApproval(csvRecord, entityType, original, entity)) {
          return;
        }
        responseStatus = isUpdate ? Response.Status.OK : Response.Status.CREATED;
        // Track the dryRun created entities, as they may be referred by other entities being
        // created
        // during import
        dryRunCreatedEntities.put(entity.getFullyQualifiedName(), entity);
      }
    } catch (Exception ex) {
      failRow(csvRecord, failureMessage(ex));
      return;
    }

    if (Response.Status.CREATED.equals(responseStatus)) {
      recordCreated(entity);
      pendingCsvResults.put(csvRecord, ENTITY_CREATED);
      // For dry run, count as passed immediately since no batch operations occur
      // For actual import, will be counted after successful batch operations
      if (Boolean.TRUE.equals(importResult.getDryRun())) {
        importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      }
    } else {
      pendingCsvResults.put(csvRecord, ENTITY_UPDATED);
      // For dry run, count as passed immediately since no batch operations occur
      // For actual import, will be counted after successful batch operations
      if (Boolean.TRUE.equals(importResult.getDryRun())) {
        importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      }
    }
  }

  @Transaction
  protected void createEntity(
      CSVPrinter resultsPrinter, CSVRecord csvRecord, EntityInterface<?> entity, String type)
      throws IOException {
    createEntity(resultsPrinter, csvRecord, entity, type, false);
  }

  @Transaction
  protected void createEntity(
      CSVPrinter resultsPrinter,
      CSVRecord csvRecord,
      EntityInterface<?> entity,
      String type,
      boolean unchanged)
      throws IOException {

    entity.setId(UUID.randomUUID());
    entity.setUpdatedBy(importedBy);
    entity.setUpdatedAt(System.currentTimeMillis());

    EntityRepository<EntityInterface<?>> repository =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(type);

    String violations = ValidatorUtil.validate(entity);
    if (violations != null) {
      importFailure(resultsPrinter, violations, csvRecord);
      return;
    }

    if (unchanged && !checksRowWrites()) {
      pendingCsvResults.put(csvRecord, ENTITY_UPDATED);
      importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      return;
    }

    Response.Status responseStatus;
    boolean skippedUnchanged = false;
    try {
      // Set FQN first so findMatchForImport can search by FQN
      repository.setFullyQualifiedName(entity);
      // In case of updating entity, prepareInternal as update=True
      T original = (T) repository.findMatchForImport(entity);
      authorizeRow(original, (T) entity);
      boolean isUpdate = original != null;
      authorizeRow(type, original, entity);
      if (rejectBlankedUpdate(resultsPrinter, csvRecord, original, entity)) {
        return;
      }

      // Validate entity against platform rules (for BOTH dry run and actual import)
      if (isUpdate) {
        RuleEngine.getInstance().evaluateUpdate(original, entity);
        repository.applyEntityStatusRulesForImport(original, entity, importedBy);
      } else {
        RuleEngine.getInstance().evaluate(entity);
      }
      dropInheritedDomains(entity);

      if (unchanged && isUpdate) {
        skippedUnchanged = true;
        responseStatus = Response.Status.OK;
      } else if (Boolean.FALSE.equals(importResult.getDryRun())) {
        if (isUpdate) {
          entity.setId(original.getId());
        } else {
          entity.setId(UUID.randomUUID());
        }

        // Track the entity for immediate lookup by subsequent CSV rows in the same batch BEFORE
        // prepareInternal
        dryRunCreatedEntities.put(entity.getFullyQualifiedName(), (T) entity);
        try {
          repository.prepareInternal(entity, isUpdate);
        } catch (EntityNotFoundException ex) {
          // If entity is not found, checking if we have pending operations
          if (!pendingEntityOperations.isEmpty()) {
            flushPendingEntityOperations();
            repository.prepareInternal(entity, isUpdate);
          } else {
            throw ex;
          }
        }
        if (stagedForApproval(csvRecord, type, original, entity)) {
          return;
        }
        // Queue for batch processing instead of immediate persist
        pendingEntityOperations.add(
            new PendingEntityOperation(entity, original, csvRecord, type, !isUpdate));
        pendingEntityFQNs.add(entity.getFullyQualifiedName());
        responseStatus = isUpdate ? Response.Status.OK : Response.Status.CREATED;
      } else {
        if (stagedForApproval(csvRecord, type, original, entity)) {
          return;
        }
        responseStatus = isUpdate ? Response.Status.OK : Response.Status.CREATED;
        dryRunCreatedEntities.put(entity.getFullyQualifiedName(), (T) entity);
      }
    } catch (Exception ex) {
      failRow(csvRecord, failureMessage(ex));
      return;
    }

    if (Response.Status.CREATED.equals(responseStatus)) {
      recordCreated(entity);
      pendingCsvResults.put(csvRecord, ENTITY_CREATED);
      // For dry run, count as passed immediately since no batch operations occur
      // For actual import, will be counted after successful batch operations
      if (Boolean.TRUE.equals(importResult.getDryRun())) {
        importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      }
    } else {
      pendingCsvResults.put(csvRecord, ENTITY_UPDATED);
      // For dry run or skipped unchanged rows, count as passed immediately since no batch ops run
      if (Boolean.TRUE.equals(importResult.getDryRun()) || skippedUnchanged) {
        importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      }
    }
  }

  private void createChangeEventAndUpdateInES(PutResponse<T> response, String importedBy) {
    if (!response.getChangeType().equals(EventType.ENTITY_NO_CHANGE)) {
      ChangeEvent changeEvent =
          ChangeEvents.createChangeEventForEntity(
              importedBy, response.getChangeType(), response.getEntity());
      Object entity = changeEvent.getEntity();
      changeEvent = copyChangeEvent(changeEvent);
      changeEvent.setEntity(JsonUtils.pojoToMaskedJson(entity));
      pendingChangeEvents.add(JsonUtils.pojoToJson(changeEvent));
      pendingSearchIndexUpdates.add(response.getEntity());
    }
  }

  private void createChangeEventForUserAndUpdateInES(PutResponse<T> response, String importedBy) {
    if (!response.getChangeType().equals(EventType.ENTITY_NO_CHANGE)) {
      T entity = response.getEntity();
      EntityInterface<?> entityForEvent = entity;
      if (entity instanceof User user) {
        entityForEvent =
            new User()
                .withId(user.getId())
                .withName(user.getName())
                .withFullyQualifiedName(user.getFullyQualifiedName())
                .withDisplayName(user.getDisplayName())
                .withDescription(user.getDescription())
                .withEmail(user.getEmail())
                .withVersion(user.getVersion())
                .withUpdatedAt(user.getUpdatedAt())
                .withUpdatedBy(user.getUpdatedBy())
                .withHref(user.getHref())
                .withTimezone(user.getTimezone())
                .withIsBot(user.getIsBot())
                .withIsAdmin(user.getIsAdmin())
                .withTeams(user.getTeams())
                .withRoles(user.getRoles())
                .withOwns(user.getOwns())
                .withFollows(user.getFollows())
                .withDeleted(user.getDeleted())
                .withDomains(user.getDomains())
                .withPersonas(user.getPersonas())
                .withDefaultPersona(user.getDefaultPersona());
      }
      ChangeEvent changeEvent =
          ChangeEvents.createChangeEventForEntity(
              importedBy, response.getChangeType(), entityForEvent);
      Object eventEntity = changeEvent.getEntity();
      changeEvent = copyChangeEvent(changeEvent);
      changeEvent.setEntity(JsonUtils.pojoToMaskedJson(eventEntity));
      pendingChangeEvents.add(JsonUtils.pojoToJson(changeEvent));
      pendingSearchIndexUpdates.add(response.getEntity());
    }
  }

  /**
   * Queues the change event of a write the importer made with {@code patch}. The REST layer records
   * one from its response, which an import does not have, so without this a CSV edit reaches no
   * audit log, alert or activity feed. A write held for approval records nothing until it applies.
   */
  protected void recordPatchEvent(PatchResponse<? extends EntityInterface<?>> response) {
    EventType changeType = response.changeType();
    if (response.pendingChangeRequestId() == null
        && changeType != null
        && changeType != EventType.ENTITY_NO_CHANGE) {
      createChangeEventForBatchedEntity(response.entity(), changeType);
    }
  }

  private void createChangeEventForBatchedEntity(EntityInterface<?> entity, EventType eventType) {
    ChangeEvent changeEvent =
        ChangeEvents.createChangeEventForEntity(importedBy, eventType, entity);
    Object eventEntity = changeEvent.getEntity();
    changeEvent = copyChangeEvent(changeEvent);
    changeEvent.setEntity(JsonUtils.pojoToMaskedJson(eventEntity));
    pendingChangeEvents.add(JsonUtils.pojoToJson(changeEvent));
  }

  /** Flush pending search index updates using bulk API */
  protected void flushPendingSearchIndexUpdates() {
    if (pendingSearchIndexUpdates.isEmpty()) {
      return;
    }
    try {
      Entity.getSearchRepository().updateEntitiesBulk(pendingSearchIndexUpdates);
      LOG.info("Bulk indexed {} entities in search", pendingSearchIndexUpdates.size());
    } catch (Exception e) {
      LOG.error("Error bulk indexing entities in search, will retry individually", e);
    } finally {
      pendingSearchIndexUpdates.clear();
    }
  }

  /** Flush pending change events using batch insert */
  protected void flushPendingChangeEvents() {
    if (pendingChangeEvents.isEmpty()) {
      return;
    }
    List<String> eventsToInsert = new ArrayList<>(pendingChangeEvents);
    pendingChangeEvents.clear();
    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.CSV_CHANGE_EVENT,
            entityType + ":" + eventsToInsert.size(),
            () -> {
              try {
                Entity.getCollectionDAO().changeEventDAO().insertBatch(eventsToInsert);
                LOG.info("Batch inserted {} change events", eventsToInsert.size());
              } catch (Exception e) {
                LOG.error("Error batch inserting change events", e);
              }
            });
  }

  // Entities this import created, as their child rows see them: the parent may not be stored yet
  // (writes are batched, and a dry run stores nothing), so the same record serves both runs.
  // Entities this import created, by canonical FQN; the row entity itself, not a copy
  private final Map<String, EntityInterface<?>> createdByImport = new HashMap<>();
  // A created entity as its child rows see it, built once for each one that has child rows
  private final Map<String, EntityInterface<?>> createdParentViews = new HashMap<>();
  private Boolean checksRowWrites;

  /**
   * Whether rows are authorized one by one. The authorizer lets an admin through without evaluating
   * any policy, so an admin's import skips the per-row work too.
   */
  protected boolean checksRowWrites() {
    if (checksRowWrites == null) {
      checksRowWrites = !importerIsAdmin();
    }
    return checksRowWrites;
  }

  private boolean importerIsAdmin() {
    try {
      return SubjectContext.getSubjectContext(importedBy).isAdmin();
    } catch (EntityNotFoundException e) {
      return false; // the authorizer refuses the first row
    }
  }

  /**
   * The import endpoint authorizes only its root, but a row can name any entity by FQN, so each row
   * is authorized as its own write: EDIT_ALL on an existing entity, as a PUT is, CREATE for a new one.
   */
  protected void authorizeRow(String type, EntityInterface<?> original, EntityInterface<?> entity) {
    if (!checksRowWrites()) {
      return;
    }
    if (original != null) {
      authorize(
          new OperationContext(type, MetadataOperation.EDIT_ALL),
          new ResourceContext<>(type, original.getId(), null, Include.ALL));
      return;
    }
    authorize(new OperationContext(type, MetadataOperation.CREATE), createContext(type, entity));
  }

  /**
   * Authorizes the importer for any one of the requests, as AuthorizationLogic.ANY does: every
   * request is checked, and an explicit deny on any of them refuses the row.
   */
  protected void authorizeRowForAny(Supplier<List<AuthRequest>> requests) {
    if (!checksRowWrites()) {
      return;
    }
    boolean allowed = false;
    PolicyDeniedException denied = null;
    RuntimeException refused = new IllegalStateException("No write to authorize the row against");
    for (AuthRequest request : requests.get()) {
      try {
        authorize(request.operationContext(), request.resourceContext());
        allowed = true;
      } catch (PolicyDeniedException e) {
        denied = e;
      } catch (AuthorizationException e) {
        refused = e;
      }
    }
    if (denied != null) {
      throw denied;
    }
    if (!allowed) {
      throw refused;
    }
  }

  /** Records a row's new entity once the row has succeeded, so its child rows find it. */
  protected void recordCreated(EntityInterface<?> entity) {
    if (checksRowWrites()) {
      createdByImport.put(createdKey(entity.getFullyQualifiedName()), entity);
    }
  }

  /** Only successful preceding rows can supply an unpersisted authorization destination. */
  protected final EntityInterface<?> getCreatedEntity(String fqn) {
    return createdByImport.get(createdKey(fqn));
  }

  // Column rows are written as one PATCH of their table, so they are checked as that PATCH. A table
  // this import created was authorized with its columns; another type with the same FQN was not.
  private void authorizeColumnPatch(TableUpdateContext context, Supplier<JsonPatch> patch) {
    String tableFqn = createdKey(context.updatedTable.getFullyQualifiedName());
    if (checksRowWrites() && !(createdByImport.get(tableFqn) instanceof Table)) {
      JsonPatch changes = patch.get();
      // Rows that change nothing send no PATCH, but are still the importer's write to the table:
      // EDIT_ALL, as for any row that changes nothing, so an unchanged row tells a caller nothing
      // about a column they cannot edit
      // (ADR:2026-11-02-a-csv-import-authorizes-each-row-as-its-own-write).
      OperationContext operation =
          changes.toJsonArray().isEmpty()
              ? new OperationContext(TABLE, MetadataOperation.EDIT_ALL)
              : new OperationContext(TABLE, changes);
      authorize(
          operation,
          new ResourceContext<>(TABLE, context.originalTable.getId(), null, Include.ALL));
    }
  }

  protected final void authorize(OperationContext operation, ResourceContextInterface resource) {
    importAuthorizer()
        .authorizeActor(
            ChangeActor.recorded(importedBy, ImpersonationContext.getImpersonatedBy()),
            operation,
            resource);
  }

  private Authorizer importAuthorizer() {
    Authorizer authorizer = Entity.getAuthorizer();
    if (authorizer == null) {
      throw new IllegalStateException(
          "No authorizer is registered to check the import by " + importedBy);
    }
    return authorizer;
  }

  private CreateResourceContext<?> createContext(String type, EntityInterface<?> entity) {
    List<EntityInterface<?>> parents = parentsCreatedHere(entity);
    return parents.isEmpty()
        ? new CreateResourceContext<>(type, entity)
        : new CreateResourceContext<>(type, entity, parents);
  }

  // Parents this import created; a stored parent is left to CreateResourceContext, as on REST
  private List<EntityInterface<?>> parentsCreatedHere(EntityInterface<?> entity) {
    if (entity instanceof Team team) {
      return teamParents(team);
    }
    EntityInterface<?> parent = createdParent(createdKey(parentFqn(entity)));
    return parent == null ? List.of() : List.of(parent);
  }

  // Teams name their parents rather than nesting under them in the FQN, and REST checks all of them
  private List<EntityInterface<?>> teamParents(Team team) {
    List<EntityReference> refs = listOrEmpty(team.getParents());
    List<EntityInterface<?>> parents = new ArrayList<>();
    if (refs.stream().anyMatch(ref -> createdByImport.containsKey(teamKey(ref)))) {
      for (EntityReference ref : refs) {
        EntityInterface<?> parent = createdParent(teamKey(ref));
        parents.add(parent != null ? parent : Entity.getEntity(ref, "owners,domains", Include.ALL));
      }
    }
    return parents;
  }

  private EntityInterface<?> createdParent(String key) {
    EntityInterface<?> view = key == null ? null : createdParentViews.get(key);
    EntityInterface<?> created = key == null ? null : createdByImport.get(key);
    if (view == null && created != null) {
      createdParentViews.put(key, created); // ends a cycle of team parents
      view = asParent(created);
      createdParentViews.put(key, view);
    }
    return view;
  }

  // A created entity as a child row sees it: its own owners, or its parent's where the type
  // inherits
  // owners (e.g. a schema, not a database), and its parents' domains too
  private EntityInterface<?> asParent(EntityInterface<?> created) {
    String type = Entity.getEntityTypeFromObject(created);
    CreateResourceContext<?> context = createContext(type, created);
    EntityInterface<?> parent =
        JsonUtils.readValue(JsonUtils.pojoToJson(created), created.getClass());
    if (nullOrEmpty(parent.getOwners()) && Entity.getEntityRepository(type).inheritsOwners()) {
      parent.setOwners(context.getOwners());
    }
    parent.setDomains(context.getDomains());
    return parent;
  }

  private String teamKey(EntityReference ref) {
    return createdKey(FullyQualifiedName.quoteName(ref.getName()));
  }

  // A dry run stands in for a parent it has not stored with a stub named by the parent's whole FQN,
  // so its children quote that FQN as one part (e.g. "svc.db".schema). A dry run writes nothing, so
  // it matches without quotes; a real run matches each FQN in one spelling.
  private String createdKey(String fqn) {
    return Boolean.TRUE.equals(importResult.getDryRun()) && fqn != null
        ? fqn.replace("\"", "")
        : canonicalFqn(fqn);
  }

  // One spelling per FQN, so "svc"."db" and svc.db match while svc."a.b" and svc.a.b do not
  private static String canonicalFqn(String fqn) {
    return fqn == null ? null : FullyQualifiedName.build(FullyQualifiedName.split(fqn));
  }

  private static String parentFqn(EntityInterface<?> entity) {
    String fqn = entity.getFullyQualifiedName();
    return fqn == null ? null : FullyQualifiedName.getParentFQN(fqn);
  }

  /** Write pending CSV results to output */
  /**
   * A row that changes a field gated by an approval workflow is submitted as a change request (or,
   * on a dry run, reported as needing approval) instead of being written. Returns true when the row
   * was handled that way. The original is re-read with every field so the change request records
   * the true published values it was based on.
   */
  private boolean stagedForApproval(
      CSVRecord csvRecord, String type, EntityInterface original, EntityInterface entity) {
    Optional<StagedChange> staged = admission(type, original, entity);
    staged.ifPresent(change -> recordPendingApproval(csvRecord, change));
    return staged.isPresent();
  }

  private boolean isGated(String type) {
    return gatedEntityTypes.computeIfAbsent(
        type, t -> !GovernanceApprovalRegistry.gatingRules(t).isEmpty());
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private Optional<StagedChange> admission(
      final String type, final EntityInterface original, final EntityInterface entity) {
    Optional<StagedChange> staged = Optional.empty();
    final EntityRepository repository = Entity.getEntityRepository(type);
    final ChangeActor actor =
        ChangeActor.recorded(importedBy, ImpersonationContext.getImpersonatedBy());
    if (original != null && isGated(type)) {
      final EntityInterface hydrated =
          repository.get(null, original.getId(), repository.getFields("*"), Include.ALL, false);
      // A row entity carries a fresh id until the write aligns it; compare it as the same asset.
      entity.setId(original.getId());
      staged = repository.admit(hydrated, entity, actor, Edit.importRow());
    } else if (original != null && Boolean.TRUE.equals(importResult.getDryRun())) {
      // A dry run stores nothing, so the domain check the batched write makes runs here.
      repository.authorizeImportedDomains(List.of(original), List.of(entity), actor);
    }
    return staged;
  }

  private void recordPendingApproval(CSVRecord csvRecord, StagedChange change) {
    String detail =
        Boolean.TRUE.equals(importResult.getDryRun())
            ? ENTITY_PENDING_APPROVAL
            : pendingApprovalDetail(ChangeRequestService.submit(change).getId());
    pendingCsvResults.put(csvRecord, detail);
    importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
    countPendingApproval();
  }

  // Pending rows are successful submissions; they also count as passed (see csvImportResult).
  protected void countPendingApproval() {
    importResult.withNumberOfRowsPendingApproval(
        Objects.requireNonNullElse(importResult.getNumberOfRowsPendingApproval(), 0) + 1);
  }

  protected static String pendingApprovalDetail(UUID changeRequestId) {
    return "%s: change request %s".formatted(ENTITY_PENDING_APPROVAL, changeRequestId);
  }

  /** A row failure's message; some exceptions (a bare NullPointerException) carry none. */
  protected static String failureMessage(Throwable e) {
    return e.getMessage() == null ? e.toString() : e.getMessage();
  }

  protected void flushPendingCsvResults(CSVPrinter printer) throws IOException {
    for (Map.Entry<CSVRecord, String> entry : pendingCsvResults.entrySet()) {
      CSVRecord csvRecord = entry.getKey();
      // A failure recorded without a message still fails its row alone, never the import.
      String result = Objects.requireNonNullElse(entry.getValue(), "Failed without a message");

      if (ENTITY_CREATED.equals(result)
          || ENTITY_UPDATED.equals(result)
          || result.startsWith(ENTITY_PENDING_APPROVAL)) {
        writeSuccessResult(printer, csvRecord, result);
      } else {
        // It's an error message
        writeFailureResult(printer, result, csvRecord);
      }
    }
    pendingCsvResults.clear();
  }

  /** Write success result without updating processed count (used during flush) */
  private void writeSuccessResult(CSVPrinter printer, CSVRecord inputRecord, String successDetails)
      throws IOException {
    emitResultRow(printer, IMPORT_SUCCESS, successDetails, inputRecord);
  }

  /** Write failure result without updating processed count (used during flush) */
  private void writeFailureResult(CSVPrinter printer, String failedReason, CSVRecord inputRecord)
      throws IOException {
    emitResultRow(printer, IMPORT_FAILED, failedReason, inputRecord);
  }

  private void emitResultRow(
      final CSVPrinter printer,
      final String status,
      final String details,
      final CSVRecord inputRecord)
      throws IOException {
    if (reorderingActive) {
      orderedResultRows.put(
          inputRecord.getRecordNumber(), new OrderedResultRow(status, details, inputRecord));
    } else {
      final List<String> recordList = listOf(status, details);
      recordList.addAll(inputRecord.toList());
      printer.printRecord(recordList);
    }
  }

  /** Flush pending entity operations using batch DB operations */
  @SuppressWarnings("unchecked")
  protected void flushPendingEntityOperations() {
    if (pendingEntityOperations.isEmpty()) {
      return;
    }
    authorizeColumnPatchesOfUpdatedTables();

    // The importer is the writer (updatedBy); impersonatedBy names only a bot importing for them.
    String impersonatedBy = ImpersonationContext.getImpersonatedBy();

    // Group by entity type for batch processing
    Map<String, List<PendingEntityOperation>> byType = new HashMap<>();
    for (PendingEntityOperation op : pendingEntityOperations) {
      byType.computeIfAbsent(op.entityType, k -> new ArrayList<>()).add(op);
    }

    for (Map.Entry<String, List<PendingEntityOperation>> entry : byType.entrySet()) {
      String type = entry.getKey();
      List<PendingEntityOperation> ops = entry.getValue();
      EntityRepository<EntityInterface<?>> repository =
          (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(type);

      // Separate creates and updates
      List<EntityInterface<?>> toCreate = new ArrayList<>();
      List<EntityInterface<?>> toUpdate = new ArrayList<>();
      List<EntityInterface<?>> originals = new ArrayList<>();

      for (PendingEntityOperation op : ops) {
        if (op.isCreate) {
          toCreate.add(op.entity);
        } else {
          // Verify we have the original entity for update
          if (op.originalEntity != null) {
            toUpdate.add(op.entity);
            originals.add(op.originalEntity);
          } else {
            // Should not happen if createEntity logic is correct, but fallback safely
            LOG.warn(
                "Missing original entity for update operation: {}",
                op.entity.getFullyQualifiedName());
            // Treat as potential create or individual fallback?
            // Safest is to let it fail or try individual update fallback
          }
        }
      }

      try {
        // Batch create
        if (!toCreate.isEmpty()) {
          List<EntityInterface<?>> created =
              repository.createManyEntitiesForImport(toCreate, impersonatedBy);
          for (EntityInterface<?> entity : created) {
            createChangeEventForBatchedEntity(entity, EventType.ENTITY_CREATED);
            pendingSearchIndexUpdates.add(entity);
          }
          // Count all queued creates as passed (each PendingEntityOperation = 1 CSV row)
          importResult.withNumberOfRowsPassed(
              importResult.getNumberOfRowsPassed() + toCreate.size());
        }

        // Batch update
        if (!toUpdate.isEmpty()) {
          List<EntityInterface<?>> updated =
              repository.updateManyEntitiesForImport(
                  originals, toUpdate, importedBy, impersonatedBy);
          for (EntityInterface<?> entity : updated) {
            createChangeEventForBatchedEntity(entity, EventType.ENTITY_UPDATED);
            pendingSearchIndexUpdates.add(entity);
          }
          // Count all queued updates as passed (each PendingEntityOperation = 1 CSV row)
          importResult.withNumberOfRowsPassed(
              importResult.getNumberOfRowsPassed() + toUpdate.size());
        }
      } catch (Exception e) {
        LOG.error("Error in batch DB operation for {}, falling back to individual ops", type, e);
        // Fallback to individual operations
        for (PendingEntityOperation op : ops) {
          try {
            PutResponse<EntityInterface<?>> response =
                repository.createOrUpdate(null, op.entity, importedBy);
            pendingSearchIndexUpdates.add(response.getEntity());
            // Count successful individual operations as passed
            importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
          } catch (Exception ex) {
            LOG.error("Failed to persist entity {}", op.entity.getFullyQualifiedName(), ex);
            // Update the CSV result to reflect the failure
            pendingCsvResults.put(op.csvRecord, failureMessage(ex));
            // Count failures
            importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
          }
        }
      }
    }

    if (byType.containsKey(DATABASE_SCHEMA)) {
      schemaLookupCache.clear();
    }
    pendingEntityOperations.clear();
    pendingEntityFQNs.clear();
  }

  /**
   * Fields to load on an entity the import may write back: its repository's patch fields plus
   * {@code extraFields}. An import stores the row as loaded, so a field left out here is cleared on
   * write.
   */
  protected static String fieldsForWriteBack(final String entityType, final String... extraFields) {
    final Set<String> fields =
        new LinkedHashSet<>(Entity.getEntityRepository(entityType).getPatchFields().getFieldList());
    fields.addAll(Arrays.asList(extraFields));
    return String.join(",", fields);
  }

  protected final List<EntityInterface<?>> queuedEntities(String entityType) {
    return pendingEntityOperations.stream()
        .filter(op -> entityType.equals(op.entityType))
        .<EntityInterface<?>>map(op -> op.entity)
        .toList();
  }

  protected boolean hasPendingEntity(String entityType, String fqn) {
    return pendingEntityOperations.stream()
        .anyMatch(
            op ->
                op.entityType.equals(entityType) && op.entity.getFullyQualifiedName().equals(fqn));
  }

  @SuppressWarnings("unchecked")
  protected <E extends EntityInterface<?>> E getEntityWithDependencyResolution(
      String entityType, String fqn, String fields, Include include) {
    try {
      return Entity.getEntityByName(entityType, fqn, fields, include);
    } catch (EntityNotFoundException ex) {
      if (!importResult.getDryRun() && hasPendingEntity(entityType, fqn)) {
        LOG.info("Found pending {} {}, flushing all pending entities", entityType, fqn);
        flushPendingEntityOperations(); // Only flush when specific entity is pending
        // Retry after flush
        return Entity.getEntityByName(entityType, fqn, fields, include);
      }
      // Re-throw the original exception so callers can handle appropriately
      throw ex;
    }
  }

  @Transaction
  protected void createUserEntity(CSVPrinter resultsPrinter, CSVRecord csvRecord, T entity)
      throws IOException {
    createUserEntity(resultsPrinter, csvRecord, entity, false);
  }

  @Transaction
  protected void createUserEntity(
      CSVPrinter resultsPrinter, CSVRecord csvRecord, T entity, boolean unchanged)
      throws IOException {
    entity.setId(UUID.randomUUID());
    entity.setUpdatedBy(importedBy);
    entity.setUpdatedAt(System.currentTimeMillis());
    EntityRepository<T> repository = (EntityRepository<T>) Entity.getEntityRepository(entityType);
    Response.Status responseStatus;

    List<String> violationList = new ArrayList<>();

    String violations = ValidatorUtil.validate(entity);
    if (violations != null && !violations.isEmpty()) {
      violationList.addAll(
          Arrays.asList(violations.substring(1, violations.length() - 1).split(", ")));
    }

    String userNameEmailViolation = "";

    if (shouldValidateUserNameWithEmailPrefix(violationList)) {
      userNameEmailViolation = ValidatorUtil.validateUserNameWithEmailPrefix(csvRecord);
    }

    if (!userNameEmailViolation.isEmpty()) {
      violationList.add(userNameEmailViolation);
    }

    if (!violationList.isEmpty()) {
      // JSON schema based validation failed for the entity
      importFailure(resultsPrinter, violationList.toString(), csvRecord);
      return;
    }

    if (unchanged) {
      importSuccess(resultsPrinter, csvRecord, ENTITY_UPDATED);
      return;
    }

    if (Boolean.FALSE.equals(importResult.getDryRun())) { // If not dry run, create the entity
      CsvSearchBatch searchBatch = CsvSearchBatch.open(entityType);
      boolean queuedForSearch = false;
      try {
        // In case of updating entity , prepareInternal as update=True
        boolean update = repository.isUpdateForImport(entity);
        repository.prepareInternal(entity, update);
        PutResponse<T> response =
            searchBatch.execute(
                entity,
                () -> repository.createOrUpdate(null, entity, importedBy),
                PutResponse::getEntity);
        if (response.getPendingChangeRequestId() != null) {
          countPendingApproval();
          importSuccess(
              resultsPrinter,
              csvRecord,
              pendingApprovalDetail(response.getPendingChangeRequestId()));
          return;
        }
        responseStatus = response.getStatus();
        createChangeEventForUserAndUpdateInES(response, importedBy);
        queuedForSearch = !EventType.ENTITY_NO_CHANGE.equals(response.getChangeType());
      } catch (Exception ex) {
        pendingCsvResults.put(csvRecord, failureMessage(ex));
        importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
        importResult.setStatus(ApiStatus.FAILURE);
        return;
      } finally {
        List<EntityInterface<?>> deferred = searchBatch.close();
        if (!queuedForSearch) {
          pendingSearchIndexUpdates.addAll(deferred);
        }
      }
    } else { // Dry run don't create the entity
      repository.setFullyQualifiedName(entity);
      boolean exists = repository.isUpdateForImport(entity);
      T original = exists ? repository.findMatchForImport(entity) : null;
      if (admission(entityType, original, entity).isPresent()) {
        countPendingApproval();
        importSuccess(resultsPrinter, csvRecord, ENTITY_PENDING_APPROVAL);
        return;
      }
      responseStatus = exists ? Response.Status.OK : Response.Status.CREATED;
      // Track the dryRun created entities, as they may be referred by other entities being created
      // during import
      dryRunCreatedEntities.put(entity.getFullyQualifiedName(), entity);
    }

    if (Response.Status.CREATED.equals(responseStatus)) {
      importSuccess(resultsPrinter, csvRecord, ENTITY_CREATED);
    } else {
      importSuccess(resultsPrinter, csvRecord, ENTITY_UPDATED);
    }
  }

  private static boolean shouldValidateUserNameWithEmailPrefix(List<String> violationList) {
    return violationList.stream()
        .noneMatch(
            violation ->
                violation.startsWith(NAME_PATTERN_VALIDATION_PREFIX)
                    || EMAIL_FORMAT_VALIDATION.equals(violation));
  }

  protected void createSchemaEntity(CSVPrinter printer, CSVRecord csvRecord, String entityFQN)
      throws IOException {
    // If FQN is not provided, construct it from database FQN and schema name
    if (entityFQN == null) {
      throw new IllegalArgumentException(
          "Schema import requires fullyQualifiedName to determine the schema it belongs to");
    }
    String dbFQN = FullyQualifiedName.getParentFQN(entityFQN);

    Database database;
    try {
      database =
          Entity.getEntityByNameWithExcludedFields(
              DATABASE, dbFQN, "owners,tags,domains,extension", Include.NON_DELETED);
    } catch (EntityNotFoundException ex) {
      LOG.warn("Database not found: {}. Handling based on dryRun mode.", dbFQN);
      if (importResult.getDryRun()) {
        // Dry run mode: Simulate a schema for validation without persisting it
        database = new Database().withName(dbFQN).withService(null).withId(UUID.randomUUID());
      } else {
        throw new IllegalArgumentException("Database not found: " + dbFQN);
      }
    }

    DatabaseSchema schema;
    String schemaFqn = FullyQualifiedName.add(dbFQN, csvRecord.get(0));
    boolean schemaExisted = false;
    try {
      schema =
          Entity.getEntityByName(
              DATABASE_SCHEMA,
              schemaFqn,
              fieldsForWriteBack(DATABASE_SCHEMA, "database", "service"),
              Include.NON_DELETED);
      schemaExisted = true;
    } catch (Exception ex) {
      LOG.warn("Database Schema not found: {}, it will be created with Import.", schemaFqn);
      schema =
          new DatabaseSchema()
              .withDatabase(database.getEntityReference())
              .withService(database.getService());
    }
    final CsvEntityDiff.Baseline before = schemaExisted ? CsvEntityDiff.capture(schema) : null;

    // Headers: name, displayName, description, owner, tags, glossaryTerms, tiers retentionPeriod,
    // sourceUrl, domain
    List<TagLabel> tagLabels =
        getTagLabels(
            printer,
            csvRecord,
            List.of(
                Pair.of(4, TagSource.CLASSIFICATION),
                Pair.of(5, TagSource.GLOSSARY),
                Pair.of(6, TagSource.CLASSIFICATION)));
    AssetCertification certification = getCertificationLabels(csvRecord.get(7));

    schema
        .withId(UUID.randomUUID())
        .withName(csvRecord.get(0))
        .withDisplayName(csvRecord.get(1))
        .withFullyQualifiedName(schemaFqn)
        .withDescription(csvRecord.get(2))
        .withOwners(getOwners(printer, csvRecord, 3))
        .withTags(tagLabels)
        .withCertification(certification)
        .withRetentionPeriod(csvRecord.get(8))
        .withSourceUrl(csvRecord.get(9))
        .withDomains(getDomains(printer, csvRecord, 10, schema.getDomains()))
        .withExtension(getExtension(printer, csvRecord, 11))
        .withUpdatedAt(System.currentTimeMillis())
        .withUpdatedBy(importedBy);
    if (processRecord) {
      final boolean unchanged = before != null && before.matches(schema);
      createEntity(printer, csvRecord, schema, DATABASE_SCHEMA, unchanged);
    }
  }

  private DatabaseSchema resolveParentSchema(final String schemaFQN) {
    DatabaseSchema schema = schemaLookupCache.get(schemaFQN);
    if (schema == null) {
      if (Boolean.TRUE.equals(importResult.getDryRun())) {
        try {
          schema =
              Entity.getEntityByName(
                  DATABASE_SCHEMA,
                  schemaFQN,
                  "name,displayName,service,database",
                  Include.NON_DELETED);
        } catch (EntityNotFoundException ex) {
          schema =
              new DatabaseSchema()
                  .withName(schemaFQN)
                  .withDatabase(null)
                  .withService(null)
                  .withId(UUID.randomUUID());
        }
      } else {
        try {
          schema =
              getEntityWithDependencyResolution(
                  DATABASE_SCHEMA,
                  schemaFQN,
                  "name,displayName,service,database",
                  Include.NON_DELETED);
        } catch (EntityNotFoundException ex) {
          throw new IllegalArgumentException("Schema not found: " + schemaFQN);
        }
      }
      schemaLookupCache.put(schemaFQN, schema);
    }
    return schema;
  }

  protected void createTableEntity(CSVPrinter printer, CSVRecord csvRecord, String entityFQN)
      throws IOException {
    if (entityFQN == null) {
      throw new IllegalArgumentException(
          "Table import requires fullyQualifiedName to determine the schema it belongs to");
    }

    String schemaFQN = FullyQualifiedName.getParentFQN(entityFQN);
    DatabaseSchema schema = resolveParentSchema(schemaFQN);

    String tableFqn = FullyQualifiedName.add(schemaFQN, csvRecord.get(0));
    Table table;
    boolean tableExisted = false;
    final Table preloadedTable = batchPreloadedTables.get(tableFqn);

    if (preloadedTable != null) {
      table = JsonUtils.deepCopy(preloadedTable, Table.class);
      tableExisted = true;
    } else if (Boolean.TRUE.equals(importResult.getDryRun())) {
      try {
        table =
            Entity.getEntityByNameWithExcludedFields(
                TABLE, tableFqn, "owners,tags,extension", Include.NON_DELETED);
        tableExisted = true;
      } catch (EntityNotFoundException ex) {
        table =
            new Table()
                .withName(csvRecord.get(0))
                .withFullyQualifiedName(tableFqn)
                .withService(schema.getService())
                .withDatabase(schema.getDatabase())
                .withDatabaseSchema(schema.getEntityReference())
                .withColumns(new ArrayList<>())
                .withId(UUID.randomUUID());
      }
    } else {
      // Load columns too so updating a table row preserves column tags when column rows are skipped
      // or absent; tableConstraints/tablePartition are also carried through.
      try {
        table =
            getEntityWithDependencyResolution(
                TABLE, tableFqn, fieldsForWriteBack(TABLE), Include.NON_DELETED);
        tableExisted = true;
      } catch (EntityNotFoundException ex) {
        LOG.warn("Table not found: {}, it will be created with Import.", tableFqn);
        table =
            new Table()
                .withId(UUID.randomUUID())
                .withName(csvRecord.get(0))
                .withFullyQualifiedName(tableFqn)
                .withService(schema.getService())
                .withDatabase(schema.getDatabase())
                .withColumns(new ArrayList<>())
                .withDatabaseSchema(schema.getEntityReference());
      }
    }
    final CsvEntityDiff.Baseline before =
        tableExisted && (preloadedTable != null || Boolean.FALSE.equals(importResult.getDryRun()))
            ? CsvEntityDiff.capture(table)
            : null;

    // Extract and process tag labels
    List<TagLabel> tagLabels =
        getTagLabels(
            printer,
            csvRecord,
            List.of(
                Pair.of(4, TagSource.CLASSIFICATION),
                Pair.of(5, TagSource.GLOSSARY),
                Pair.of(6, TagSource.CLASSIFICATION)));
    AssetCertification certification = getCertificationLabels(csvRecord.get(7));

    // Populate table attributes
    table
        .withDisplayName(csvRecord.get(1))
        .withDescription(csvRecord.get(2))
        .withOwners(getOwners(printer, csvRecord, 3))
        .withTags(tagLabels)
        .withCertification(certification)
        .withRetentionPeriod(csvRecord.get(8))
        .withSourceUrl(csvRecord.get(9))
        .withDomains(getDomains(printer, csvRecord, 10, table.getDomains()))
        .withExtension(getExtension(printer, csvRecord, 11))
        .withUpdatedAt(System.currentTimeMillis())
        .withUpdatedBy(importedBy);
    if (processRecord) {
      final boolean unchanged = before != null && before.matches(table);
      createEntity(printer, csvRecord, table, TABLE, unchanged);
    }
  }

  protected void createStoredProcedureEntity(
      CSVPrinter printer, CSVRecord csvRecord, String entityFQN) throws IOException {
    // Implementation for creating a stored procedure entity from CSV
    // Similar to createTableEntity but for stored procedures

    String schemaFQN;
    String spName = csvRecord.get(0);

    if (entityFQN != null) {
      // Extract schema FQN from SP FQN
      schemaFQN = FullyQualifiedName.getParentFQN(entityFQN);
    } else {
      throw new IllegalArgumentException(
          "Stored procedure import requires fullyQualifiedName to determine the schema it belongs to");
    }

    // Fetch Schema Entity with dependency resolution
    DatabaseSchema schema;
    if (importResult.getDryRun()) {
      // Dry run mode: Try lookup first, simulate if not found
      try {
        schema =
            Entity.getEntityByName(
                DATABASE_SCHEMA,
                schemaFQN,
                "name,displayName,service,database",
                Include.NON_DELETED);
      } catch (EntityNotFoundException ex) {
        // Simulate a schema for validation without persisting it
        schema =
            new DatabaseSchema()
                .withName(schemaFQN)
                .withDatabase(null)
                .withService(null)
                .withId(UUID.randomUUID());
      }
    } else {
      // Dry Run = false, True Run: Use dependency resolution helper
      try {
        schema =
            getEntityWithDependencyResolution(
                DATABASE_SCHEMA,
                schemaFQN,
                "name,displayName,service,database",
                Include.NON_DELETED);
      } catch (EntityNotFoundException ex) {
        throw new IllegalArgumentException("Schema not found: " + schemaFQN);
      }
    }

    StoredProcedure sp;
    if (importResult.getDryRun()) {
      // Dry run mode: Try lookup first, simulate if not found
      try {
        sp =
            Entity.getEntityByName(
                STORED_PROCEDURE,
                entityFQN,
                "name,displayName,fullyQualifiedName,domains",
                Include.NON_DELETED);
      } catch (Exception ex) {
        // Simulate a stored procedure for validation without persisting it
        sp =
            new StoredProcedure()
                .withName(spName)
                .withService(schema.getService())
                .withDatabase(schema.getDatabase())
                .withDatabaseSchema(schema.getEntityReference())
                .withId(UUID.randomUUID());
      }
    } else {
      // Dry Run = false, True Run: Use dependency resolution helper
      try {
        sp =
            getEntityWithDependencyResolution(
                STORED_PROCEDURE,
                entityFQN,
                "name,displayName,fullyQualifiedName,domains",
                Include.NON_DELETED);
      } catch (Exception ex) {
        LOG.warn("Stored procedure not found: {}, it will be created with Import.", entityFQN);
        sp =
            new StoredProcedure()
                .withName(spName)
                .withService(schema.getService())
                .withDatabase(schema.getDatabase())
                .withDatabaseSchema(schema.getEntityReference());
      }
    }

    List<TagLabel> tagLabels =
        getTagLabels(
            printer,
            csvRecord,
            List.of(
                Pair.of(4, TagSource.CLASSIFICATION),
                Pair.of(5, TagSource.GLOSSARY),
                Pair.of(6, TagSource.CLASSIFICATION)));
    AssetCertification certification = getCertificationLabels(csvRecord.get(7));
    String languageStr = csvRecord.get(19);
    StoredProcedureLanguage language = null;

    if (languageStr != null && !languageStr.isEmpty()) {
      try {
        language = StoredProcedureLanguage.fromValue(languageStr);
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException("Invalid storedProcedure.language: " + languageStr);
      }
    }

    StoredProcedureCode storedProcedureCode =
        new StoredProcedureCode().withCode(csvRecord.get(18)).withLanguage(language);

    sp.withDisplayName(csvRecord.get(1))
        .withDescription(csvRecord.get(2))
        .withOwners(getOwners(printer, csvRecord, 3))
        .withTags(tagLabels)
        .withCertification(certification)
        .withSourceUrl(csvRecord.get(9))
        .withDomains(getDomains(printer, csvRecord, 10, sp.getDomains()))
        .withStoredProcedureCode(storedProcedureCode)
        .withExtension(getExtension(printer, csvRecord, 11));

    if (processRecord) {
      // Only create the stored procedure if the schema actually exists
      createEntity(printer, csvRecord, sp, STORED_PROCEDURE);
    }
  }

  // Whether this batch has queued the creation of the table named fqn.
  private boolean isQueuedCreate(String fqn) {
    return pendingEntityOperations.stream()
        .anyMatch(
            op ->
                op.isCreate
                    && TABLE.equals(op.entityType)
                    && fqn.equals(op.entity.getFullyQualifiedName()));
  }

  protected void createColumnEntity(CSVPrinter printer, CSVRecord csvRecord, String entityFQN) {
    String tableFQN = entityFQN == null ? null : FullyQualifiedName.getTableFQN(entityFQN);
    // A table this batch creates (not yet persisted) takes its columns with it. A table it only
    // updates does not: its column rows are one PATCH after the update, like any other column
    // edit, so they keep their change events.
    Table createdTable =
        tableFQN != null
                && pendingEntityFQNs.contains(tableFQN)
                && isQueuedCreate(tableFQN)
                && dryRunCreatedEntities.get(tableFQN) instanceof Table table
            ? table
            : null;
    if (tableFQN == null) {
      LOG.error("Column entry is missing table reference in fullyQualifiedName");
    } else if (createdTable != null) {
      updateColumnsFromCsvRecursive(createdTable, csvRecord, printer);
      // Counted as passed now: it is persisted with the table
      if (processRecord) {
        pendingCsvResults.put(csvRecord, ENTITY_UPDATED);
        importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      }
    } else {
      queueColumnPatch(printer, csvRecord, tableFQN);
    }
  }

  /** Adds a column row to its table's PATCH, loading the table on the batch's first such row. */
  private void queueColumnPatch(CSVPrinter printer, CSVRecord csvRecord, String tableFQN) {
    String schemaFQN = FullyQualifiedName.getParentFQN(tableFQN);
    TableUpdateContext tableContext = pendingTableUpdates.get(tableFQN);

    if (tableContext == null) {
      tableContext = loadTableContextForColumns(tableFQN, schemaFQN);
      pendingTableUpdates.put(tableFQN, tableContext);
    }

    // Update the column in the cached table
    updateColumnsFromCsvRecursive(tableContext.updatedTable, csvRecord, printer);

    if (processRecord) {
      // Track the CSV record for this column
      tableContext.csvRecords.add(csvRecord);
      // Queue result for later - actual success/failure determined after batch patch
      pendingCsvResults.put(csvRecord, ENTITY_UPDATED);
      importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
    }
  }

  private TableUpdateContext loadTableContextForColumns(
      final String tableFQN, final String schemaFQN) {
    Table table = batchPreloadedTables.remove(tableFQN);
    if (table == null) {
      table = fetchTableForColumns(tableFQN, schemaFQN);
    }
    final Table originalEntity = JsonUtils.deepCopy(table, Table.class);
    return new TableUpdateContext(originalEntity, table);
  }

  private Table fetchTableForColumns(final String tableFQN, final String schemaFQN) {
    Table table;
    if (Boolean.TRUE.equals(importResult.getDryRun())) {
      try {
        table =
            Entity.getEntityByName(
                TABLE,
                tableFQN,
                "name,displayName,fullyQualifiedName,columns,tags",
                Include.NON_DELETED);
      } catch (EntityNotFoundException ex) {
        final DatabaseSchema schema = resolveParentSchema(schemaFQN);
        table =
            new Table()
                .withId(UUID.randomUUID())
                .withName(FullyQualifiedName.split(tableFQN)[3])
                .withFullyQualifiedName(tableFQN)
                .withService(schema.getService())
                .withDatabase(schema.getDatabase())
                .withColumns(new ArrayList<>())
                .withDatabaseSchema(schema.getEntityReference());
      }
    } else {
      try {
        table =
            getEntityWithDependencyResolution(
                TABLE,
                tableFQN,
                "name,displayName,fullyQualifiedName,columns,tags",
                Include.NON_DELETED);
      } catch (EntityNotFoundException ex) {
        final DatabaseSchema schema = resolveParentSchema(schemaFQN);
        table =
            new Table()
                .withId(UUID.randomUUID())
                .withName(FullyQualifiedName.split(tableFQN)[3])
                .withFullyQualifiedName(tableFQN)
                .withService(schema.getService())
                .withDatabase(schema.getDatabase())
                .withColumns(new ArrayList<>())
                .withDatabaseSchema(schema.getEntityReference());
      }
    }
    return table;
  }

  /**
   * Authorizes the queued column rows of the tables this flush is about to update, while those
   * tables are still as stored: a column row is checked against its table as the import found it,
   * as its dry run checks it, not as its own file's table row left it
   * (ADR:2026-12-10-a-csv-column-row-is-its-tables-patch-unless-its-batch-creates-the-table).
   */
  private void authorizeColumnPatchesOfUpdatedTables() {
    Set<String> updatedTables = new HashSet<>();
    for (PendingEntityOperation op : pendingEntityOperations) {
      if (!op.isCreate && TABLE.equals(op.entityType)) {
        updatedTables.add(op.entity.getFullyQualifiedName());
      }
    }
    for (TableUpdateContext context : pendingTableUpdates.values()) {
      if (!context.csvRecords.isEmpty()
          && !context.refused
          && updatedTables.contains(context.updatedTable.getFullyQualifiedName())) {
        JsonPatch patch = JsonUtils.getJsonPatch(context.originalTable, context.updatedTable);
        try {
          authorizeColumnPatch(context, () -> patch);
          context.authorizedPatch = patch;
        } catch (Exception ex) {
          failTableRows(context, failureMessage(ex));
          context.refused = true;
        }
      }
    }
  }

  /** Flush all pending table updates - applies batched column changes with a single patch per table */
  protected void flushPendingTableUpdates(CSVPrinter printer) {
    if (pendingTableUpdates.isEmpty()) {
      return;
    }

    TableRepository tableRepo = (TableRepository) Entity.getEntityRepository(TABLE);
    if (Boolean.FALSE.equals(importResult.getDryRun())) {
      flushTablePatchesWithDeferredSearch(tableRepo);
    } else {
      flushTableUpdatesDryRun(tableRepo);
    }
    pendingTableUpdates.clear();
  }

  private void flushTablePatchesWithDeferredSearch(final TableRepository tableRepo) {
    final CsvSearchBatch searchBatch = CsvSearchBatch.open(TABLE);
    try {
      for (Map.Entry<String, TableUpdateContext> entry : pendingTableUpdates.entrySet()) {
        final TableUpdateContext context = entry.getValue();
        final String tableFQN = entry.getKey();
        if (!context.csvRecords.isEmpty() && !context.refused) {
          applyTablePatch(tableRepo, searchBatch, tableFQN, context);
        }
      }
    } finally {
      pendingSearchIndexUpdates.addAll(searchBatch.close());
    }
  }

  private void applyTablePatch(
      final TableRepository tableRepo,
      final CsvSearchBatch searchBatch,
      final String tableFQN,
      final TableUpdateContext context) {
    try {
      final JsonPatch jsonPatch =
          JsonUtils.getJsonPatch(context.originalTable, context.updatedTable);
      // Column rows equal to the stored columns send no PATCH, but are authorized all the same.
      if (!isAuthorized(context, jsonPatch)) {
        authorizeColumnPatch(context, () -> jsonPatch);
      }
      if (!jsonPatch.toJsonArray().isEmpty()) {
        final PatchResponse<Table> response =
            searchBatch.execute(
                context.updatedTable,
                () -> tableRepo.patch(null, context.updatedTable.getId(), importedBy, jsonPatch),
                PatchResponse::entity);
        final UUID pendingChangeRequestId = response.pendingChangeRequestId();
        if (pendingChangeRequestId != null) {
          markPendingApproval(context.csvRecords, pendingApprovalDetail(pendingChangeRequestId));
        }
        recordPatchEvent(response);
        LOG.info(
            "Batch patched table {} with {} column updates", tableFQN, context.csvRecords.size());
      }
    } catch (Exception ex) {
      LOG.error("Failed to batch patch table {}", tableFQN, ex);
      failTableRows(context, failureMessage(ex));
    }
  }

  private static boolean isAuthorized(TableUpdateContext context, JsonPatch patch) {
    return context.authorizedPatch != null
        && context.authorizedPatch.toJsonArray().equals(patch.toJsonArray());
  }

  private void flushTableUpdatesDryRun(final TableRepository tableRepo) {
    for (TableUpdateContext context : pendingTableUpdates.values()) {
      if (context.csvRecords.isEmpty()) {
        continue;
      }
      final JsonPatch jsonPatch =
          JsonUtils.getJsonPatch(context.originalTable, context.updatedTable);
      // A PATCH that changes nothing is not sent, so it is not held; its rows are still authorized.
      try {
        authorizeColumnPatch(context, () -> jsonPatch);
      } catch (Exception ex) {
        failTableRows(context, failureMessage(ex));
        continue;
      }
      tableRepo.setFullyQualifiedName(context.updatedTable);
      dryRunCreatedEntities.put(
          context.updatedTable.getFullyQualifiedName(), (T) context.updatedTable);
      if (!jsonPatch.toJsonArray().isEmpty() && wouldBeHeld(tableRepo, context)) {
        markPendingApproval(context.csvRecords, ENTITY_PENDING_APPROVAL);
      }
    }
  }

  // A failed row is reported with the batch, and the rest of the import continues
  private void failRow(CSVRecord csvRecord, String message) {
    pendingCsvResults.put(csvRecord, message);
    importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
    importResult.setStatus(ApiStatus.FAILURE);
  }

  // The column rows of one table were counted as passed when queued; a failed patch fails them all
  private void failTableRows(TableUpdateContext context, String message) {
    for (CSVRecord record : context.csvRecords) {
      pendingCsvResults.put(record, message);
      importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() - 1);
      importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
    }
    importResult.setStatus(ApiStatus.PARTIAL_SUCCESS);
  }

  // The column rows of one table are written as a single patch; when that patch is held for
  // approval, every row in it is reported as pending instead of updated.
  private void markPendingApproval(List<CSVRecord> records, String detail) {
    for (CSVRecord record : records) {
      pendingCsvResults.put(record, detail);
      countPendingApproval();
    }
  }

  private boolean wouldBeHeld(TableRepository tableRepo, TableUpdateContext context) {
    return wouldBeHeld(tableRepo, context.originalTable, context.updatedTable);
  }

  /**
   * Whether writing {@code updated} over {@code original} would be held for approval, for a dry run
   * that saves nothing.
   */
  protected <E extends EntityInterface<?>> boolean wouldBeHeld(
      EntityRepository<E> repository, E original, E updated) {
    boolean held = false;
    if (original.getId() != null && isGated(repository.getEntityType())) {
      try {
        held =
            repository
                .previewPatch(
                    original.getId(), importedBy, JsonUtils.getJsonPatch(original, updated))
                .isPresent();
      } catch (RuntimeException e) {
        LOG.debug("Could not preview approval for {}: {}", original.getId(), e.getMessage());
      }
    }
    return held;
  }

  /**
   * The cells a column row of the database hierarchy writes to a column that exists, as read by
   * {@link #updateColumnsFromCsvRecursive}. The row's owner, tier, domain and other cells belong to
   * tables (an Explore export repeats the table's values there), and its name only names a new
   * column, so an import compares an existing column on these cells alone.
   */
  public static final Map<String, Set<String>> COLUMN_ROW_UPDATABLE_HEADERS =
      Map.of(
          "column",
          Set.of(
              "displayName",
              "description",
              "tags",
              "glossaryTerms",
              "column.dataTypeDisplay",
              "column.dataType",
              "column.arrayDataType",
              "column.dataLength"));

  private void updateColumnsFromCsvRecursive(Table table, CSVRecord csvRecord, CSVPrinter printer) {
    String columnFqn = csvRecord.get(0);
    String columnFullyQualifiedName = csvRecord.get(13);
    Column column = null;
    boolean columnExists = false;
    try {
      column = findColumnWithChildren(table.getColumns(), columnFullyQualifiedName);
      columnExists = true;
    } catch (Exception e) {
      LOG.warn("column not found, will be created");
    }
    if (column == null) columnExists = false;

    if (!columnExists) {
      column =
          new Column()
              .withName(getLocalColumnName(table.getFullyQualifiedName(), columnFqn))
              .withFullyQualifiedName(table.getFullyQualifiedName() + Entity.SEPARATOR + columnFqn);
    }

    // Everything that can reject the row is resolved before the column, which may belong to a
    // table other rows are still editing, is changed.
    Column stored = columnExists ? column : null;
    // A table outside the target's export (another schema's, or one the importer cannot view) can
    // still hold the column, which the row's blank cells would clear.
    List<String> blanked = stored == null ? List.of() : blankedColumns(csvRecord);
    if (!blanked.isEmpty()) {
      deferredFailure(
          csvRecord, blankedUpdateDetails("column", stored.getFullyQualifiedName(), blanked));
      return;
    }
    ColumnDataType dataType = columnDataType(csvRecord, csvRecord.get(15), stored);
    ColumnDataType arrayDataType =
        dataType == ColumnDataType.ARRAY
            ? arrayDataType(csvRecord, csvRecord.get(16), stored)
            : null;
    Integer dataLength = parseDataLength(csvRecord.get(17), dataType, column.getName());
    List<TagLabel> tagLabels =
        getTagLabels(
            printer,
            csvRecord,
            List.of(Pair.of(4, TagSource.CLASSIFICATION), Pair.of(5, TagSource.GLOSSARY)));
    if (processRecord) {
      column.withDisplayName(
          CsvEntityDiff.preserveEmptyAsExisting(column.getDisplayName(), csvRecord.get(1)));
      column.withDescription(
          CsvEntityDiff.preserveEmptyAsExisting(column.getDescription(), csvRecord.get(2)));
      column.withDataTypeDisplay(
          CsvEntityDiff.preserveEmptyAsExisting(column.getDataTypeDisplay(), csvRecord.get(14)));
      column.withDataType(dataType);
      if (arrayDataType != null) {
        column.withArrayDataType(arrayDataType);
      }
      if (dataType == ColumnDataType.STRUCT && column.getChildren() == null) {
        column.withChildren(new ArrayList<>());
      }
      column.withDataLength(dataLength);
      column.withTags(CsvEntityDiff.resolveTags(column.getTags(), tagLabels));
    }

    if (processRecord && !columnExists) {
      String[] parts = FullyQualifiedName.split(columnFqn);
      if (parts.length == 1) {
        if (table.getColumns() == null) {
          table.setColumns(new ArrayList<>());
        }
        column.withOrdinalPosition(CsvEntityDiff.nextOrdinalPosition(table.getColumns()));
        table.getColumns().add(column);
      } else {
        String parentFqn = String.join(Entity.SEPARATOR, Arrays.copyOf(parts, parts.length - 1));
        Column parent = null;
        try {
          parent =
              findColumnWithChildren(
                  table.getColumns(), FullyQualifiedName.getParentFQN(columnFullyQualifiedName));
        } catch (Exception ex) {
          LOG.warn("parent column not found, will be created");
        }
        if (parent == null) {
          if (Boolean.TRUE.equals(importResult.getDryRun())) {
            parent = createMissingParentHierarchyForDryRun(table, parentFqn);
          } else {
            deferredFailure(csvRecord, "Parent column not found: " + parentFqn);
            return;
          }
        }
        column.withName(parts[parts.length - 1]);
        if (parent.getChildren() == null) parent.setChildren(new ArrayList<>());
        column.withOrdinalPosition(CsvEntityDiff.nextOrdinalPosition(parent.getChildren()));
        parent.getChildren().add(column);
      }
    }
  }

  /** An empty dataType keeps an existing column's type; a new column must name one. */
  private static ColumnDataType columnDataType(
      CSVRecord csvRecord, String dataType, Column stored) {
    ColumnDataType resolved;
    if (nullOrEmpty(dataType) && stored != null && stored.getDataType() != null) {
      resolved = stored.getDataType();
    } else if (nullOrEmpty(dataType)) {
      throw new IllegalArgumentException(
          "Column dataType is mandatory for new column: " + csvRecord.get(0));
    } else {
      resolved = parseColumnDataType(csvRecord, dataType);
    }
    return resolved;
  }

  /** An ARRAY column's element type: an empty cell keeps the stored one, if the column has one. */
  protected static ColumnDataType arrayDataType(
      CSVRecord csvRecord, String arrayDataType, Column stored) {
    ColumnDataType resolved;
    if (nullOrEmpty(arrayDataType) && stored != null && stored.getArrayDataType() != null) {
      resolved = stored.getArrayDataType();
    } else if (nullOrEmpty(arrayDataType)) {
      throw new IllegalArgumentException(
          "Array data type is mandatory for ARRAY columns: " + csvRecord.get(0));
    } else {
      resolved = parseColumnDataType(csvRecord, arrayDataType);
    }
    return resolved;
  }

  protected static ColumnDataType parseColumnDataType(CSVRecord csvRecord, String dataType) {
    ColumnDataType parsed;
    try {
      parsed = ColumnDataType.fromValue(dataType);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Invalid dataType '" + dataType + "' for column: " + csvRecord.get(0), e);
    }
    return parsed;
  }

  private Column createMissingParentHierarchyForDryRun(Table table, String parentFqn) {
    String parentFullyQualifiedName = table.getFullyQualifiedName() + Entity.SEPARATOR + parentFqn;
    String[] parentParts = FullyQualifiedName.split(parentFqn);
    try {
      return findColumnWithChildren(table.getColumns(), parentFullyQualifiedName);
    } catch (Exception ignored) {
      // Build any missing parent hierarchy so dry-run imports reflect the final structure.
    }

    Column parent =
        new Column()
            .withName(parentParts[parentParts.length - 1])
            .withFullyQualifiedName(parentFullyQualifiedName);

    if (parentParts.length == 1) {
      if (table.getColumns() == null) {
        table.setColumns(new ArrayList<>());
      }
      table.getColumns().add(parent);
      return parent;
    }

    String grandParentFqn =
        String.join(Entity.SEPARATOR, Arrays.copyOf(parentParts, parentParts.length - 1));
    Column grandParent = createMissingParentHierarchyForDryRun(table, grandParentFqn);
    if (grandParent.getChildren() == null) {
      grandParent.setChildren(new ArrayList<>());
    }
    grandParent.getChildren().add(parent);
    return parent;
  }

  private Integer parseDataLength(
      String dataLengthStr, ColumnDataType dataType, String columnName) {
    Integer dataLength = null;

    if (dataType == ColumnDataType.VARCHAR) {
      if (nullOrEmpty(dataLengthStr)) {
        LOG.error("Data length is required for VARCHAR columns: {}", columnName);
        throw new IllegalArgumentException(
            "Data length is mandatory for VARCHAR columns: " + columnName);
      }
      try {
        dataLength = Integer.valueOf(dataLengthStr);
      } catch (NumberFormatException e) {
        LOG.error("Invalid data length for VARCHAR column {}: {}", columnName, dataLengthStr);
        throw new IllegalArgumentException("Invalid data length for VARCHAR column: " + columnName);
      }
    } else {
      try {
        dataLength = nullOrEmpty(dataLengthStr) ? null : Integer.valueOf(dataLengthStr);
      } catch (NumberFormatException e) {
        LOG.warn("Invalid data length for column {}, setting to null", columnName);
        dataLength = null;
      }
    }

    return dataLength;
  }

  public String failed(String exception, CsvErrorType errorType) {
    return String.format("#%s: Failed to parse the CSV file: %s", errorType, exception);
  }

  public static String invalidHeader(String expected, String actual) {
    return String.format(
        "#%s: Headers [%s] doesn't match [%s]", CsvErrorType.INVALID_HEADER, actual, expected);
  }

  public static String invalidFieldCount(int expectedFieldCount, int actualFieldCount) {
    return String.format(
        "#%s: Field count %d does not match the expected field count of %d",
        CsvErrorType.INVALID_FIELD_COUNT, actualFieldCount, expectedFieldCount);
  }

  public static String fieldRequired(int field) {
    return String.format("#%s: Field %d is required", CsvErrorType.FIELD_REQUIRED, field + 1);
  }

  public static String invalidField(int field, String error) {
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String entityNotFound(int field, String entityType, String fqn) {
    String error = String.format("Entity %s of type %s not found", fqn, entityType);
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String columnNotFound(int field, String columnFqn) {
    String error = String.format("Column %s not found", columnFqn);
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidOwner(int field) {
    String error = "Owner should be of format user:userName or team:teamName";
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidReviewer(int field) {
    String error = "Reviewer should be of format user:userName or team:teamName";
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidExtension(int field, String key, String value) {
    String error =
        "Invalid key-value pair in extension string: Key = "
            + key
            + ", Value = "
            + value
            + " . Extensions should be of format customPropertyName:customPropertyValue";
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidCustomPropertyKey(int field, String key) {
    String error = String.format("Unknown custom field: %s", key);
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidCustomPropertyValue(
      int field, String key, String fieldType, String value) {
    String error =
        String.format("Invalid value of Key = %s of type %s, Value = %s", key, fieldType, value);
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidCustomPropertyFieldFormat(
      int field, String fieldName, String fieldType, String propertyConfig) {
    String error =
        String.format(
            "Custom field %s value of type %s is not as per defined format %s",
            fieldName, fieldType, propertyConfig);
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static String invalidBoolean(int field, String fieldValue) {
    String error = String.format("Field %s should be either 'true' of 'false'", fieldValue);
    return String.format(FIELD_ERROR_MSG, CsvErrorType.INVALID_FIELD, field + 1, error);
  }

  public static List<CsvHeader> resetRequiredColumns(
      List<CsvHeader> headers, final List<String> columnNames) {
    if (nullOrEmpty(columnNames)) {
      return headers;
    }
    headers.forEach(
        header -> {
          if (columnNames.contains(header.getName())) {
            header.withRequired(false);
          }
        });
    return headers;
  }

  private void documentFailure(String error) {
    importResult.withStatus(ApiStatus.ABORTED);
    importResult.withAbortReason(error);
  }

  protected void importSuccess(CSVPrinter printer, CSVRecord inputRecord, String successDetails)
      throws IOException {
    emitResultRow(printer, IMPORT_SUCCESS, successDetails, inputRecord);
    importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
  }

  /** Helper method for deferred error handling to maintain CSV record ordering */
  private void deferredFailure(CSVRecord csvRecord, String errorMessage) {
    pendingCsvResults.put(csvRecord, errorMessage);
    if (countedFailureRecords.add(csvRecord.getRecordNumber())) {
      importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
    }
    importResult.setStatus(ApiStatus.FAILURE);
    processRecord = false;
  }

  /**
   * A hierarchy row names its entity twice: by fullyQualifiedName, on which the import matches it
   * to the current export, and by name, with which the importer finds the entity. Fails a row
   * whose two disagree, which would fill one entity's absent columns from another's export row. A
   * column row is found by its fullyQualifiedName alone, and its name is its path in the table.
   * Returns whether the row failed.
   */
  protected boolean rejectNameOutsideFqn(
      CSVPrinter printer, CSVRecord csvRecord, String entityType, String fqn) throws IOException {
    String name = csvRecord.get(0);
    boolean mismatched = false;
    if (!"column".equals(entityType) && !nullOrEmpty(fqn) && !nullOrEmpty(name)) {
      String[] parts = FullyQualifiedName.split(fqn);
      // The name as the importer puts it in a fullyQualifiedName, quoted where it must be.
      mismatched =
          parts.length == 0 || !FullyQualifiedName.quoteName(name).equals(parts[parts.length - 1]);
    }
    if (mismatched) {
      importFailure(
          printer,
          invalidField(
              1,
              String.format(
                  "%s is not the name its fullyQualifiedName %s ends with, so the row names two"
                      + " entities",
                  name, fqn)),
          csvRecord);
    }
    return mismatched;
  }

  /**
   * Fails a row whose absent columns the import planner left blank, because the current export
   * holds no row with its key, when the importer found an existing entity for it anyway (a glossary
   * term moved to another parent, a user outside the importing team, a name differing in case):
   * importing it would clear columns the file never had. Returns whether the row failed. It runs
   * after the row is authorized, and names the entity the row names, not the one found: the found
   * one may be hidden from the importer.
   * ADR:2026-12-03-csv-import-maps-uploads-onto-the-importers-layout-and-skips-unchanged-rows
   */
  protected boolean rejectBlankedUpdate(
      CSVPrinter printer, CSVRecord csvRecord, EntityInterface<?> existing, EntityInterface<?> row)
      throws IOException {
    List<String> blanked = existing == null ? List.of() : blankedColumns(csvRecord);
    if (!blanked.isEmpty()) {
      EntityReference named = row.getEntityReference();
      importFailure(
          printer,
          blankedUpdateDetails(named.getType(), named.getFullyQualifiedName(), blanked),
          csvRecord);
    }
    return !blanked.isEmpty();
  }

  /** The columns the planner left blank on this row; see {@link #rejectBlankedUpdate}. */
  protected List<String> blankedColumns(CSVRecord csvRecord) {
    return importCallback == null
        ? List.of()
        : importCallback.blankedColumns(csvRecord.getRecordNumber());
  }

  protected static String blankedUpdateDetails(String type, String fqn, List<String> blanked) {
    return String.format(
        "No row of the current export has this row's key, yet the %s %s it names matches an"
            + " existing one. Importing it would clear the columns the file lacks (%s); add them to"
            + " the file to change it.",
        type, fqn, String.join(", ", blanked));
  }

  protected static String unknownEntityType(final String entityType) {
    return String.format("Unknown entity type '%s' in the entityType column", entityType);
  }

  protected void importFailure(CSVPrinter printer, String failedReason, CSVRecord inputRecord)
      throws IOException {
    emitResultRow(printer, IMPORT_FAILED, failedReason, inputRecord);
    if (countedFailureRecords.add(inputRecord.getRecordNumber())) {
      importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
    }
    processRecord = false;
  }

  private void setFinalStatus() {
    ApiStatus status = ApiStatus.FAILURE;
    if (importResult.getNumberOfRowsPassed().equals(importResult.getNumberOfRowsProcessed())) {
      status = ApiStatus.SUCCESS;
    } else if (importResult.getNumberOfRowsPassed() >= 1) {
      status = ApiStatus.PARTIAL_SUCCESS;
    }
    importResult.setStatus(status);
  }

  public CsvImportResult importCsv(List<CSVRecord> records, boolean dryRun) throws IOException {
    return importCsv(records, dryRun, null);
  }

  public CsvImportResult importCsv(
      List<CSVRecord> records, boolean dryRun, CsvImportProgressCallback callback)
      throws IOException {
    return importCsvRecords(records, dryRun, callback);
  }

  public record ImportResult(String result, CSVRecord record, String details) {}
}

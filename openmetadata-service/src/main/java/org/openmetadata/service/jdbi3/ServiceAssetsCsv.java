/*
 *  Copyright 2026 Collate.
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

import static org.openmetadata.csv.CsvUtil.addDomains;
import static org.openmetadata.csv.CsvUtil.addExtension;
import static org.openmetadata.csv.CsvUtil.addField;
import static org.openmetadata.csv.CsvUtil.addGlossaryTerms;
import static org.openmetadata.csv.CsvUtil.addOwners;
import static org.openmetadata.csv.CsvUtil.addTagLabels;
import static org.openmetadata.csv.CsvUtil.addTagTiers;
import static org.openmetadata.service.Entity.API_COLLECTION;
import static org.openmetadata.service.Entity.API_ENDPOINT;
import static org.openmetadata.service.Entity.API_SERVICE;
import static org.openmetadata.service.Entity.CHART;
import static org.openmetadata.service.Entity.CONTAINER;
import static org.openmetadata.service.Entity.DASHBOARD;
import static org.openmetadata.service.Entity.DASHBOARD_DATA_MODEL;
import static org.openmetadata.service.Entity.DASHBOARD_SERVICE;
import static org.openmetadata.service.Entity.LLM_MODEL;
import static org.openmetadata.service.Entity.LLM_SERVICE;
import static org.openmetadata.service.Entity.MCP_SERVER;
import static org.openmetadata.service.Entity.MCP_SERVICE;
import static org.openmetadata.service.Entity.MESSAGING_SERVICE;
import static org.openmetadata.service.Entity.MLMODEL;
import static org.openmetadata.service.Entity.MLMODEL_SERVICE;
import static org.openmetadata.service.Entity.PIPELINE;
import static org.openmetadata.service.Entity.PIPELINE_SERVICE;
import static org.openmetadata.service.Entity.SEARCH_INDEX;
import static org.openmetadata.service.Entity.SEARCH_SERVICE;
import static org.openmetadata.service.Entity.STORAGE_SERVICE;
import static org.openmetadata.service.Entity.TOPIC;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.json.JsonPatch;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ServiceEntityInterface;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil.PatchResponse;

/**
 * CSV for the services whose assets are not a database hierarchy: dashboards, pipelines, topics,
 * ML models, containers, search indexes, API collections and endpoints, LLM models and MCP
 * servers. One layout serves them all — an asset row, then a row per nested column, field, task or
 * feature, each keyed by entityType and fullyQualifiedName.
 *
 * <p>An import only updates assets that already exist in the service, since ingestion owns their
 * structure. Rows are applied to a JSON copy of their asset, and each asset touched in a batch is
 * written as one patch at the end of the batch, however many of its fields the batch edits.
 */
public final class ServiceAssetsCsv extends EntityCsv<EntityInterface<?>> {
  public static final String DOCUMENTATION_TYPE = "serviceAssets";
  static final String BASE_FIELDS = "owners,tags,domains,extension,certification";

  static final int DISPLAY_NAME = 1;
  static final int DESCRIPTION = 2;
  static final int OWNERS = 3;
  static final int TAGS = 4;
  static final int GLOSSARY_TERMS = 5;
  static final int TIERS = 6;
  static final int CERTIFICATION = 7;
  static final int DOMAINS = 8;
  static final int EXTENSION = 9;
  static final int TYPE = 10;
  static final int FQN = 11;
  private static final List<Pair<Integer, TagSource>> TAG_COLUMNS =
      List.of(
          Pair.of(TAGS, TagSource.CLASSIFICATION),
          Pair.of(GLOSSARY_TERMS, TagSource.GLOSSARY),
          Pair.of(TIERS, TagSource.CLASSIFICATION));

  /**
   * A nested row (a column, field, task or feature) writes only its display name, description and
   * tags; owners, certification, domains and extension belong to its asset.
   */
  static final Map<String, Set<String>> UPDATABLE_HEADERS_BY_ROW_TYPE =
      ServiceAssetJson.nestedRowTypes().stream()
          .collect(
              Collectors.toUnmodifiableMap(
                  Function.identity(),
                  rowType ->
                      Set.of("displayName", "description", "tags", "glossaryTerms", "tiers")));

  /** The asset types each service owns, parents before children. */
  private static final Map<String, List<String>> ASSET_TYPES_BY_SERVICE =
      Map.of(
          DASHBOARD_SERVICE, List.of(CHART, DASHBOARD, DASHBOARD_DATA_MODEL),
          PIPELINE_SERVICE, List.of(PIPELINE),
          MESSAGING_SERVICE, List.of(TOPIC),
          MLMODEL_SERVICE, List.of(MLMODEL),
          STORAGE_SERVICE, List.of(CONTAINER),
          SEARCH_SERVICE, List.of(SEARCH_INDEX),
          API_SERVICE, List.of(API_COLLECTION, API_ENDPOINT),
          LLM_SERVICE, List.of(LLM_MODEL),
          MCP_SERVICE, List.of(MCP_SERVER));

  private final String serviceType;
  private final ServiceEntityInterface service;
  private final List<String> assetTypes;
  private final Map<AssetKey, PendingAsset> pendingAssets = new LinkedHashMap<>();

  // Assets of different types can share a name, and so a fully qualified name: a Metabase chart and
  // dashboard are both named by their numeric id.
  private record AssetKey(String type, String fqn) {}

  /** An asset the current batch edits: as stored, as edited so far, and the rows editing it. */
  private record PendingAsset(
      String type, EntityInterface<?> original, ObjectNode json, List<CSVRecord> rows) {}

  /** The values of one row, parsed before any of them is applied. */
  private record RowValues(
      String displayName,
      String description,
      List<EntityReference> owners,
      List<TagLabel> tags,
      AssetCertification certification,
      List<EntityReference> domains,
      Map<String, Object> extension) {}

  public ServiceAssetsCsv(String serviceType, ServiceEntityInterface service, String user) {
    super(serviceType, getCsvDocumentation(DOCUMENTATION_TYPE, false).getHeaders(), user);
    this.serviceType = serviceType;
    this.service = service;
    this.assetTypes = assetTypes(serviceType);
  }

  public static boolean hasAssetCsv(String serviceType) {
    return ASSET_TYPES_BY_SERVICE.containsKey(serviceType);
  }

  static List<String> assetTypes(String serviceType) {
    List<String> types = ASSET_TYPES_BY_SERVICE.get(serviceType);
    if (types == null) {
      throw new IllegalArgumentException("Service type " + serviceType + " has no CSV of assets");
    }
    return types;
  }

  public String exportAssets(String user, CsvExportProgressCallback callback) throws IOException {
    List<EntityInterface<?>> assets = new ArrayList<>();
    for (String assetType : assetTypes) {
      assets.addAll(listAssets(assetType, user));
    }
    return exportCsv(assets, callback);
  }

  @SuppressWarnings("unchecked")
  private List<EntityInterface<?>> listAssets(String assetType, String user) {
    EntityRepository<EntityInterface<?>> repository =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(assetType);
    List<EntityInterface<?>> assets =
        new ArrayList<>(
            repository.listAllForCSV(
                repository.getOnlySupportedFields(assetFields(assetType)),
                service.getFullyQualifiedName(),
                user));
    assets.sort(Comparator.comparing(EntityInterface::getFullyQualifiedName));
    return assets;
  }

  static String assetFields(String assetType) {
    List<String> fields = new ArrayList<>(List.of(BASE_FIELDS.split(",")));
    fields.addAll(ServiceAssetJson.nestedFields(assetType));
    return String.join(",", fields);
  }

  @Override
  protected void addRecord(CsvFile csvFile, EntityInterface<?> asset) {
    String assetType = asset.getEntityReference().getType();
    List<String> row = new ArrayList<>();
    addField(row, asset.getName());
    addField(row, asset.getDisplayName());
    addField(row, asset.getDescription());
    addOwners(row, asset.getOwners());
    addTagColumns(row, asset.getTags());
    addField(
        row,
        asset.getCertification() == null || asset.getCertification().getTagLabel() == null
            ? ""
            : asset.getCertification().getTagLabel().getTagFQN());
    addDomains(row, asset.getDomains());
    addExtension(row, asset.getExtension());
    addField(row, assetType);
    addField(row, asset.getFullyQualifiedName());
    addRecord(csvFile, row);
    for (ServiceAssetJson.NestedNode nested :
        ServiceAssetJson.nestedNodes(assetType, JsonUtils.valueToTree(asset))) {
      addRecord(csvFile, nestedRow(nested));
    }
  }

  private static List<String> nestedRow(ServiceAssetJson.NestedNode nested) {
    JsonNode node = nested.node();
    List<String> row = new ArrayList<>();
    addField(row, node.path("name").asText(""));
    addField(row, node.path("displayName").asText(""));
    addField(row, node.path("description").asText(""));
    addField(row, "");
    addTagColumns(row, ServiceAssetJson.tagsOf(node));
    addField(row, "");
    addField(row, "");
    addField(row, "");
    addField(row, nested.rowType());
    addField(row, node.path("fullyQualifiedName").asText(""));
    return row;
  }

  private static void addTagColumns(List<String> row, List<TagLabel> tags) {
    addTagLabels(row, tags);
    addGlossaryTerms(row, tags);
    addTagTiers(row, tags);
  }

  @Override
  protected void createEntity(CSVPrinter printer, List<CSVRecord> csvRecords) throws IOException {
    CSVRecord csvRecord = getNextRecord(printer, csvRecords);
    if (csvRecord != null) {
      String rowType = csvRecord.get(TYPE);
      rowEntityType = ServiceAssetJson.assetTypeOf(rowType);
      String failure = rowFailure(rowType, csvRecord.get(FQN));
      if (failure == null) {
        applyRow(printer, csvRecord, rowType);
      } else {
        importFailure(printer, failure, csvRecord);
      }
    }
  }

  private String rowFailure(String rowType, String fqn) {
    String failure = null;
    boolean knownType =
        assetTypes.contains(ServiceAssetJson.assetTypeOf(rowType))
            && (!ServiceAssetJson.isNestedRowType(rowType)
                || ServiceAssetJson.isKnownNestedRowType(rowType));
    if (!knownType) {
      failure =
          invalidField(
              TYPE + 1, String.format("%s is not an asset type of a %s", rowType, serviceType));
    } else if (!fqn.startsWith(service.getFullyQualifiedName() + Entity.SEPARATOR)) {
      failure =
          invalidField(
              FQN + 1,
              String.format("%s is not in service %s", fqn, service.getFullyQualifiedName()));
    }
    return failure;
  }

  private void applyRow(CSVPrinter printer, CSVRecord csvRecord, String rowType)
      throws IOException {
    String fqn = csvRecord.get(FQN);
    String assetType = ServiceAssetJson.assetTypeOf(rowType);
    boolean nested = ServiceAssetJson.isNestedRowType(rowType);
    PendingAsset asset = nested ? assetContaining(assetType, fqn) : pendingAsset(assetType, fqn);
    ObjectNode target = target(asset, assetType, fqn, nested);
    // An asset outside the export the import read (one the importer cannot view) is still found,
    // and the row's blank cells would clear it.
    List<String> blanked = blankedColumns(csvRecord);
    if (target == null) {
      importFailure(printer, entityNotFound(FQN + 1, rowType, fqn), csvRecord);
    } else if (!blanked.isEmpty()) {
      importFailure(printer, blankedUpdateDetails(rowType, fqn, blanked), csvRecord);
    } else {
      RowValues values = parseValues(printer, csvRecord, nested, asset.original());
      if (processRecord) {
        apply(target, values, nested);
        asset.rows().add(csvRecord);
        pendingCsvResults.put(csvRecord, ENTITY_UPDATED);
        importResult.withNumberOfRowsProcessed((int) csvRecord.getRecordNumber() - 1);
        importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() + 1);
      }
    }
  }

  private static ObjectNode target(
      PendingAsset asset, String assetType, String fqn, boolean nested) {
    ObjectNode target = null;
    if (asset != null) {
      target = nested ? ServiceAssetJson.findNested(assetType, asset.json(), fqn) : asset.json();
    }
    return target;
  }

  private RowValues parseValues(
      CSVPrinter printer, CSVRecord csvRecord, boolean nested, EntityInterface<?> original)
      throws IOException {
    List<TagLabel> tags = getTagLabels(printer, csvRecord, TAG_COLUMNS);
    return nested
        ? new RowValues(
            csvRecord.get(DISPLAY_NAME), csvRecord.get(DESCRIPTION), null, tags, null, null, null)
        : new RowValues(
            csvRecord.get(DISPLAY_NAME),
            csvRecord.get(DESCRIPTION),
            getOwners(printer, csvRecord, OWNERS),
            tags,
            getCertificationLabels(csvRecord.get(CERTIFICATION)),
            getDomains(printer, csvRecord, DOMAINS, original.getDomains()),
            getExtension(printer, csvRecord, EXTENSION));
  }

  private static void apply(ObjectNode target, RowValues values, boolean nested) {
    ServiceAssetJson.setText(target, "displayName", values.displayName());
    ServiceAssetJson.setText(target, "description", values.description());
    ServiceAssetJson.setTags(target, values.tags());
    if (!nested) {
      ServiceAssetJson.setReferences(target, "owners", values.owners());
      ServiceAssetJson.setReferences(target, "domains", values.domains());
      ServiceAssetJson.setCertification(target, values.certification());
      ServiceAssetJson.setValue(target, "extension", values.extension());
    }
  }

  private PendingAsset pendingAsset(String assetType, String fqn) {
    AssetKey key = new AssetKey(assetType, fqn);
    PendingAsset asset = pendingAssets.get(key);
    if (asset == null) {
      EntityInterface<?> original = loadAsset(assetType, fqn);
      if (original != null) {
        asset =
            new PendingAsset(
                assetType,
                original,
                (ObjectNode) JsonUtils.valueToTree(original),
                new ArrayList<>());
        pendingAssets.put(key, asset);
      }
    }
    return asset;
  }

  /** The asset a nested row belongs to: the longest prefix of its name that is such an asset. */
  private PendingAsset assetContaining(String assetType, String nestedFqn) {
    String[] parts = FullyQualifiedName.split(nestedFqn);
    PendingAsset asset = null;
    for (int length = parts.length - 1; asset == null && length >= 2; length--) {
      asset = pendingAsset(assetType, FullyQualifiedName.build(Arrays.copyOf(parts, length)));
    }
    return asset;
  }

  private static EntityInterface<?> loadAsset(String assetType, String fqn) {
    EntityRepository<?> repository = Entity.getEntityRepository(assetType);
    EntityInterface<?> asset;
    try {
      asset =
          repository.getByName(
              null,
              fqn,
              repository.getOnlySupportedFields(assetFields(assetType)),
              Include.NON_DELETED,
              false);
    } catch (EntityNotFoundException e) {
      asset = null;
    }
    return asset;
  }

  // Called at the end of every batch; the assets its rows edited are written here, one patch each.
  @Override
  protected void flushPendingTableUpdates(CSVPrinter printer) {
    super.flushPendingTableUpdates(printer);
    for (PendingAsset asset : pendingAssets.values()) {
      writeAsset(asset);
    }
    pendingAssets.clear();
  }

  @SuppressWarnings("unchecked")
  private void writeAsset(PendingAsset asset) {
    EntityRepository<EntityInterface<?>> repository =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(asset.type());
    try {
      EntityInterface<?> updated = JsonUtils.treeToValue(asset.json(), asset.original().getClass());
      authorizeRow(asset.type(), asset.original(), updated);
      if (Boolean.TRUE.equals(importResult.getDryRun())) {
        // Every check the real patch runs, saving nothing: what it would refuse, the dry run fails.
        JsonPatch patch = JsonUtils.getJsonPatch(asset.original(), updated);
        if (!patch.toJsonArray().isEmpty()
            && repository.previewPatch(asset.original().getId(), importedBy, patch).isPresent()) {
          markPendingApproval(asset.rows(), ENTITY_PENDING_APPROVAL);
        }
      } else {
        writePatch(repository, asset, JsonUtils.getJsonPatch(asset.original(), updated));
      }
    } catch (RuntimeException e) {
      // A refused or failed write fails that asset's rows; the rest of the import goes on.
      failRows(asset.rows(), failureMessage(e));
    }
  }

  private void writePatch(
      EntityRepository<EntityInterface<?>> repository, PendingAsset asset, JsonPatch patch) {
    if (!patch.toJsonArray().isEmpty()) {
      PatchResponse<EntityInterface<?>> response =
          repository.patch(null, asset.original().getId(), importedBy, patch);
      UUID changeRequestId = response.pendingChangeRequestId();
      if (changeRequestId != null) {
        markPendingApproval(asset.rows(), pendingApprovalDetail(changeRequestId));
      }
      recordPatchEvent(response);
    }
  }

  private void markPendingApproval(List<CSVRecord> rows, String detail) {
    for (CSVRecord row : rows) {
      pendingCsvResults.put(row, detail);
      countPendingApproval();
    }
  }

  private void failRows(List<CSVRecord> rows, String message) {
    for (CSVRecord row : rows) {
      pendingCsvResults.put(row, message);
      importResult.withNumberOfRowsPassed(importResult.getNumberOfRowsPassed() - 1);
      importResult.withNumberOfRowsFailed(importResult.getNumberOfRowsFailed() + 1);
    }
    importResult.setStatus(ApiStatus.PARTIAL_SUCCESS);
  }
}

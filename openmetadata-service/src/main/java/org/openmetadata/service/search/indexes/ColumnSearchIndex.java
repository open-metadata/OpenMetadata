package org.openmetadata.service.search.indexes;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.ParseTags;
import org.openmetadata.service.search.SearchFieldLimits;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.util.FullyQualifiedName;

public class ColumnSearchIndex implements SearchIndex {
  public static final String POLICY_TAGS_FIELD = "policyTags";
  private final Column column;
  private final Table parentTable;
  private final List<String> tablePolicyTags;

  public ColumnSearchIndex(Column column, Table parentTable) {
    this(column, parentTable, null);
  }

  /**
   * {@code tablePolicyTags} is {@link SearchIndexUtils#policyTagFqns(Table)} of the table, computed
   * once by a caller that indexes all its columns.
   */
  public ColumnSearchIndex(Column column, Table parentTable, List<String> tablePolicyTags) {
    this.column = column;
    this.parentTable = parentTable;
    this.tablePolicyTags = tablePolicyTags;
  }

  @Override
  public Object getEntity() {
    return column;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.TABLE_COLUMN;
  }

  @Override
  public Set<String> getExcludedFields() {
    return Set.of(
        "children",
        "profile",
        "customMetrics",
        "jsonSchema",
        "precision",
        "scale",
        "dataLength",
        "arrayDataType");
  }

  @Override
  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    String columnId = generateColumnId(column.getFullyQualifiedName());
    doc.put("id", columnId);
    doc.put("name", column.getName());
    doc.put(
        "displayName",
        column.getDisplayName() != null && !column.getDisplayName().isBlank()
            ? column.getDisplayName()
            : column.getName());
    doc.put("fullyQualifiedName", column.getFullyQualifiedName());
    doc.put("fqnParts", getFQNParts(column.getFullyQualifiedName()));
    doc.put("fqnHash", FullyQualifiedName.buildHash(column.getFullyQualifiedName()));
    doc.put("description", column.getDescription());
    doc.put("dataType", column.getDataType() != null ? column.getDataType().toString() : null);
    doc.put("dataTypeDisplay", column.getDataTypeDisplay());
    doc.put(
        "constraint", column.getConstraint() != null ? column.getConstraint().toString() : null);
    doc.put("ordinalPosition", column.getOrdinalPosition());
    doc.put("entityType", Entity.TABLE_COLUMN);
    doc.put("deleted", parentTable.getDeleted() != null && parentTable.getDeleted());
    doc.put("updatedAt", parentTable.getUpdatedAt());
    doc.put("updatedBy", parentTable.getUpdatedBy());
    doc.put("version", parentTable.getVersion());
    doc.put("descriptionStatus", nullOrEmpty(column.getDescription()) ? "INCOMPLETE" : "COMPLETE");
    // Read only by search access control: a tag rule on a table covers its columns, as the column
    // endpoints decide on the table (ADR:2026-10-08-column-entries-carry-only-their-own-tags).
    doc.put(
        POLICY_TAGS_FIELD,
        tablePolicyTags != null ? tablePolicyTags : SearchIndexUtils.policyTagFqns(parentTable));

    Map<String, Object> tableRef = new HashMap<>();
    tableRef.put("id", parentTable.getId().toString());
    tableRef.put("name", parentTable.getName());
    tableRef.put(
        "displayName",
        parentTable.getDisplayName() != null && !parentTable.getDisplayName().isBlank()
            ? parentTable.getDisplayName()
            : parentTable.getName());
    tableRef.put("fullyQualifiedName", parentTable.getFullyQualifiedName());
    tableRef.put("description", parentTable.getDescription());
    tableRef.put("deleted", parentTable.getDeleted());
    tableRef.put("type", Entity.TABLE);
    doc.put("table", tableRef);

    if (parentTable.getService() != null) {
      doc.put("service", SearchIndexUtils.toEntityRefMap(parentTable.getService()));
    }
    if (parentTable.getDatabase() != null) {
      doc.put("database", SearchIndexUtils.toEntityRefMap(parentTable.getDatabase()));
    }
    if (parentTable.getDatabaseSchema() != null) {
      doc.put("databaseSchema", SearchIndexUtils.toEntityRefMap(parentTable.getDatabaseSchema()));
    }
    if (parentTable.getServiceType() != null) {
      doc.put("serviceType", parentTable.getServiceType().toString());
    }

    if (parentTable.getOwners() != null) {
      doc.put("owners", getEntitiesWithDisplayName(parentTable.getOwners()));
    }
    if (parentTable.getDomains() != null) {
      doc.put("domains", getEntitiesWithDisplayName(parentTable.getDomains()));
    }
    if (parentTable.getFollowers() != null) {
      doc.put("followers", SearchIndexUtils.parseFollowers(parentTable.getFollowers()));
    }
    int totalVotes =
        nullOrEmpty(parentTable.getVotes())
            ? 0
            : Math.max(
                parentTable.getVotes().getUpVotes() - parentTable.getVotes().getDownVotes(), 0);
    doc.put("totalVotes", totalVotes);

    // A column inherits its table's glossary terms. Merged here rather than trusted from the
    // column,
    // so every rebuild of the doc -- a reindex, or a column change -- keeps them however the table
    // was loaded.
    List<TagLabel> columnTags =
        EntityRepository.mergeInheritedTags(
            column.getTags(), Entity.inheritedParentTerms(parentTable.getTags()));
    if (!columnTags.isEmpty()) {
      ParseTags parseTags = new ParseTags(columnTags);
      doc.put("tags", parseTags.getTags());
      doc.put("tier", parseTags.getTierTag());
      doc.put("classificationTags", parseTags.getClassificationTags());
      doc.put("glossaryTags", parseTags.getGlossaryTags());
    }

    // Inherit tier from parent table if column doesn't have its own tier
    if (doc.get("tier") == null && parentTable.getTags() != null) {
      ParseTags tableParseTags = new ParseTags(parentTable.getTags());
      if (tableParseTags.getTierTag() != null) {
        doc.put("tier", tableParseTags.getTierTag());
      }
    }

    if (parentTable.getCertification() != null) {
      doc.put("certification", parentTable.getCertification());
    }

    if (column.getExtension() != null) {
      doc.put("extension", column.getExtension());
      doc.put(
          "customPropertiesTyped",
          SearchIndexUtils.buildTypedCustomProperties(column.getExtension(), Entity.TABLE_COLUMN));
    }

    return doc;
  }

  public static String generateColumnId(String columnFQN) {
    return UUID.nameUUIDFromBytes(columnFQN.getBytes(StandardCharsets.UTF_8)).toString();
  }

  public static Map<String, Float> getFields() {
    Map<String, Float> fields = new HashMap<>();
    fields.put("name", 10.0f);
    fields.put("name.keyword", 20.0f);
    fields.put("displayName", 7.0f);
    fields.put("displayName.keyword", 20.0f);
    fields.put("fullyQualifiedName", 5.0f);
    fields.put("description", 2.0f);
    fields.put("dataType", 3.0f);
    fields.put("table.name", 5.0f);
    fields.put("table.displayName", 5.0f);
    fields.put("service.displayName", 2.0f);
    return fields;
  }

  public static List<Column> flattenColumns(List<Column> columns) {
    List<Column> result = new ArrayList<>();
    flattenColumns(columns, result, 1, SearchFieldLimits.active());
    return result;
  }

  private static void flattenColumns(
      List<Column> columns, List<Column> result, int depth, SearchFieldLimits limits) {
    if (columns != null && depth > limits.getDepthLimit()) {
      SearchIndex.LOG.warn(
          "Dropping columns beyond mapping depth limit {} during column index flatten",
          limits.getDepthLimit());
    } else if (columns != null) {
      addFlattenedColumns(columns, result, depth, limits);
    }
  }

  private static void addFlattenedColumns(
      List<Column> columns, List<Column> result, int depth, SearchFieldLimits limits) {
    int index = 0;
    boolean capReached = false;
    while (index < columns.size() && !capReached) {
      if (result.size() >= limits.getMaxColumns()) {
        SearchIndex.LOG.warn(
            "Reached max indexed columns {}; dropping remaining during column index flatten",
            limits.getMaxColumns());
        capReached = true;
      } else {
        Column col = columns.get(index);
        result.add(col);
        if (col.getChildren() != null && !col.getChildren().isEmpty()) {
          flattenColumns(col.getChildren(), result, depth + 1, limits);
        }
        index++;
      }
    }
  }
}

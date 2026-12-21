package org.openmetadata.service.search.indexes;

import static org.openmetadata.service.search.EntityBuilderConstant.COLUMNS_NAME_KEYWORD;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.models.FlattenColumn;

public record DashboardDataModelIndex(DashboardDataModel dashboardDataModel)
    implements ColumnIndex, DataAssetIndex {

  @Override
  public Object getEntity() {
    return dashboardDataModel;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.DASHBOARD_DATA_MODEL;
  }

  /**
   * Refresh schedules stay out of the document until a search feature maps them; the mapping does
   * not declare them, so dynamic mapping would type them first.
   * ADR:2026-12-21-data-models-carry-source-refresh-schedules
   */
  @Override
  public Set<String> getExcludedFields() {
    return Set.of("refreshSchedules");
  }

  @Override
  public Set<String> getRequiredReindexFields() {
    Set<String> fields = new HashSet<>(DataAssetIndex.super.getRequiredReindexFields());
    // Columns gate column tags and column reference custom properties in setFieldsInBulk.
    // The column tree is already in the stored JSON and the doc, so this adds no size or depth.
    fields.add("columns");
    return Set.copyOf(fields);
  }

  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    if (dashboardDataModel.getColumns() != null) {
      List<FlattenColumn> cols = new ArrayList<>();
      parseColumns(dashboardDataModel.getColumns(), cols, null);

      List<String> columnsWithChildrenName = new ArrayList<>();
      Set<List<TagLabel>> childTags = new HashSet<>();
      for (FlattenColumn col : cols) {
        columnsWithChildrenName.add(col.getName());
        if (col.getTags() != null) {
          childTags.add(col.getTags());
        }
      }
      doc.put("columnNames", columnsWithChildrenName);
      doc.put("columnNamesFuzzy", String.join(" ", columnsWithChildrenName));
      mergeChildTags(doc, childTags);

      SearchIndexUtils.transformColumnExtensions(doc, Entity.DASHBOARD_DATA_MODEL_COLUMN);
    }

    return doc;
  }

  public static Map<String, Float> getFields() {
    Map<String, Float> fields = SearchIndex.getDefaultFields();
    fields.put(COLUMNS_NAME_KEYWORD, 10.0f);
    fields.put("columns.name", 2.0f);
    fields.put("columns.displayName", 1.0f);
    fields.put("columns.description", 1.0f);
    fields.put("columnNamesFuzzy", 2.0f);
    return fields;
  }
}

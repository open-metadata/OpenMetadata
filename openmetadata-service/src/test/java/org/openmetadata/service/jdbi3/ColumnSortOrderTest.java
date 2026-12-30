package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;

class ColumnSortOrderTest {

  private static final Map<String, Double> NULL_PROPORTIONS =
      Map.of("t.low", 0.1, "t.high", 0.9, "t.tie_b", 0.5, "t.tie_a", 0.5);

  @Test
  void profileMetric_ascending_keepsUnprofiledLastAndBreaksTiesByName() {
    assertEquals(
        List.of("low", "tie_a", "tie_b", "high", "none"),
        sortedNames("nullProportion", "asc", NULL_PROPORTIONS));
  }

  @Test
  void profileMetric_descending_stillKeepsUnprofiledLast() {
    assertEquals(
        List.of("high", "tie_a", "tie_b", "low", "none"),
        sortedNames("nullProportion", "desc", NULL_PROPORTIONS));
  }

  @Test
  void dataType_sortsByTypeNameWithTiesByName() {
    List<Column> columns =
        new ArrayList<>(
            List.of(
                column("b", ColumnDataType.VARCHAR),
                column("a", ColumnDataType.VARCHAR),
                column("c", ColumnDataType.INT),
                column("d", null)));
    columns.sort(ColumnSortOrder.comparator("dataType", "desc", Map.of()));
    assertEquals(List.of("a", "b", "c", "d"), columns.stream().map(Column::getName).toList());
  }

  @Test
  void name_descending_stillReversesWholeComparator() {
    assertEquals(
        List.of("tie_b", "tie_a", "none", "low", "high"),
        sortedNames("name", "desc", NULL_PROPORTIONS));
  }

  @Test
  void profileMetric_readsEachMetricAndIgnoresOtherSorts() {
    ColumnProfile profile =
        new ColumnProfile()
            .withNullProportion(0.1)
            .withUniqueProportion(0.2)
            .withDistinctProportion(0.3)
            .withValuesCount(4.0);
    assertEquals(0.1, ColumnSortOrder.profileMetric("nullProportion", profile));
    assertEquals(0.2, ColumnSortOrder.profileMetric("uniqueProportion", profile));
    assertEquals(0.3, ColumnSortOrder.profileMetric("distinctProportion", profile));
    assertEquals(4.0, ColumnSortOrder.profileMetric("valuesCount", profile));
    assertNull(ColumnSortOrder.profileMetric("name", profile));
    assertNull(ColumnSortOrder.profileMetric("nullProportion", null));
  }

  @Test
  void isColumnSpecific_coversOnlyDataTypeAndProfileMetrics() {
    assertTrue(ColumnSortOrder.isColumnSpecific("dataType"));
    assertTrue(ColumnSortOrder.isColumnSpecific("valuesCount"));
    assertFalse(ColumnSortOrder.isColumnSpecific("name"));
    assertFalse(ColumnSortOrder.isColumnSpecific("ordinalPosition"));
    assertFalse(ColumnSortOrder.isColumnSpecific(null));
  }

  private static List<String> sortedNames(
      String sortBy, String sortOrder, Map<String, Double> profileValues) {
    List<Column> columns = new ArrayList<>();
    List.of("tie_b", "none", "high", "low", "tie_a")
        .forEach(name -> columns.add(column(name, ColumnDataType.INT)));
    columns.sort(ColumnSortOrder.comparator(sortBy, sortOrder, profileValues));
    return columns.stream().map(Column::getName).toList();
  }

  private static Column column(String name, ColumnDataType dataType) {
    return new Column().withName(name).withFullyQualifiedName("t." + name).withDataType(dataType);
  }
}

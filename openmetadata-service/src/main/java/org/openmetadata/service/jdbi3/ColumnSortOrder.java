package org.openmetadata.service.jdbi3;

import java.util.Comparator;
import java.util.Map;
import java.util.function.Function;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnProfile;

/**
 * The order of a table's top-level columns for the paged column endpoints' {@code sortBy} values
 * (ADR:2026-12-16-table-columns-page-by-profile-metric).
 *
 * <p>{@code name} and {@code ordinalPosition} reverse the whole comparator for {@code desc}, as
 * they always have. {@code dataType} and the profile metrics keep columns with no value last in
 * either direction and break ties by name, so every column has one stable page.
 */
public final class ColumnSortOrder {
  public static final String NAME = "name";
  static final String ORDINAL_POSITION = "ordinalPosition";
  static final String DATA_TYPE = "dataType";
  private static final String DESCENDING = "desc";

  private static final Map<String, Function<ColumnProfile, Double>> PROFILE_METRICS =
      Map.of(
          "nullProportion", ColumnProfile::getNullProportion,
          "uniqueProportion", ColumnProfile::getUniqueProportion,
          "distinctProportion", ColumnProfile::getDistinctProportion,
          "valuesCount", ColumnProfile::getValuesCount);

  private static final Comparator<Column> BY_NAME =
      Comparator.comparing(Column::getName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));

  private ColumnSortOrder() {}

  public static boolean isProfileMetric(String sortBy) {
    return sortBy != null && PROFILE_METRICS.containsKey(sortBy);
  }

  /** True for the sorts only a column carries, which the generic child page reader cannot apply. */
  static boolean isColumnSpecific(String sortBy) {
    return DATA_TYPE.equals(sortBy) || isProfileMetric(sortBy);
  }

  /** The metric a profile-metric sortBy reads from a profile; null for any other sortBy. */
  static Double profileMetric(String sortBy, ColumnProfile profile) {
    return isProfileMetric(sortBy) && profile != null
        ? PROFILE_METRICS.get(sortBy).apply(profile)
        : null;
  }

  /**
   * @param profileValues each column's sort value by FQN, read only for a profile-metric sortBy
   */
  static Comparator<Column> comparator(
      String sortBy, String sortOrder, Map<String, Double> profileValues) {
    boolean descending = DESCENDING.equalsIgnoreCase(sortOrder);
    return isColumnSpecific(sortBy)
        ? valueComparator(sortBy, descending, profileValues).thenComparing(BY_NAME)
        : wholeComparator(sortBy, descending);
  }

  private static Comparator<Column> wholeComparator(String sortBy, boolean descending) {
    Comparator<Column> comparator =
        ORDINAL_POSITION.equals(sortBy)
            ? Comparator.comparing(
                Column::getOrdinalPosition, Comparator.nullsLast(Comparator.naturalOrder()))
            : BY_NAME;
    return descending ? comparator.reversed() : comparator;
  }

  private static Comparator<Column> valueComparator(
      String sortBy, boolean descending, Map<String, Double> profileValues) {
    return DATA_TYPE.equals(sortBy)
        ? Comparator.comparing(
            ColumnSortOrder::dataTypeName,
            Comparator.nullsLast(directed(String.CASE_INSENSITIVE_ORDER, descending)))
        : Comparator.comparing(
            (Column column) -> profileValues.get(column.getFullyQualifiedName()),
            Comparator.nullsLast(directed(Comparator.<Double>naturalOrder(), descending)));
  }

  private static <T> Comparator<T> directed(Comparator<T> order, boolean descending) {
    return descending ? order.reversed() : order;
  }

  private static String dataTypeName(Column column) {
    return column.getDataType() == null ? null : column.getDataType().value();
  }
}

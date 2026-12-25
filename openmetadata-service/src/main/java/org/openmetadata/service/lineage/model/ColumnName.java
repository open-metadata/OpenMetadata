package org.openmetadata.service.lineage.model;

import java.util.Comparator;

/**
 * A column by its path inside its asset, so renaming the asset leaves the name correct. {@code
 * whole} marks a name that is not inside the asset and is kept in full: a dashboard's charts, and a
 * metric, which is its own only column.
 */
public record ColumnName(String name, boolean whole) implements Comparable<ColumnName> {
  private static final Comparator<ColumnName> ORDER =
      Comparator.comparing(ColumnName::name).thenComparing(ColumnName::whole);

  public static ColumnName of(final String columnFqn, final String assetFqn) {
    final String prefix = assetFqn + ".";
    final boolean inside = columnFqn.startsWith(prefix);
    return new ColumnName(inside ? columnFqn.substring(prefix.length()) : columnFqn, !inside);
  }

  @Override
  public int compareTo(final ColumnName other) {
    return ORDER.compare(this, other);
  }
}

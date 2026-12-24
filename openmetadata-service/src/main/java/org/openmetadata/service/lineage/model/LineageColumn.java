package org.openmetadata.service.lineage.model;

/** A column that has lineage, with the key of the asset it belongs to. */
public record LineageColumn(int columnKey, int nodeKey, String name, boolean wholeName) {

  /** The column's fully qualified name, given that of its asset. */
  public String fqn(final String assetFqn) {
    return wholeName ? name : assetFqn + "." + name;
  }
}

package org.openmetadata.service.lineage.model;

import java.util.Comparator;
import java.util.Locale;
import java.util.UUID;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.util.FullyQualifiedName;

/** An asset that has lineage, with the small key the lineage tables know it by. */
public record LineageNode(
    int nodeKey,
    UUID entityId,
    String entityType,
    String fqn,
    String fqnHash,
    String sortName,
    boolean deleted) {
  /**
   * The order children are paged and drawn in
   * (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
   */
  public static final Comparator<LineageNode> BY_NAME =
      Comparator.comparing(LineageNode::sortName).thenComparing(LineageNode::fqnHash);

  private static final int SORT_NAME_LENGTH = 256;

  public static LineageNode of(final int nodeKey, final EntityReference asset) {
    final String fqn = asset.getFullyQualifiedName();
    final String name = lastPart(fqn).toLowerCase(Locale.ROOT);
    return new LineageNode(
        nodeKey,
        asset.getId(),
        asset.getType(),
        fqn,
        FullyQualifiedName.buildHash(fqn),
        name.substring(0, Math.min(name.length(), SORT_NAME_LENGTH)),
        Boolean.TRUE.equals(asset.getDeleted()));
  }

  /** The asset's own name, as it is written. */
  public String name() {
    return lastPart(fqn);
  }

  private static String lastPart(final String fqn) {
    final String[] parts = FullyQualifiedName.split(fqn);
    return FullyQualifiedName.unquoteName(parts[parts.length - 1]);
  }

  public EntityReference reference() {
    return new EntityReference()
        .withId(entityId)
        .withType(entityType)
        .withName(name())
        .withFullyQualifiedName(fqn)
        .withDeleted(deleted);
  }
}

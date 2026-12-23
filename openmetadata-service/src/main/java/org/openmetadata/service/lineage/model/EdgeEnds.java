package org.openmetadata.service.lineage.model;

import java.util.UUID;
import org.openmetadata.schema.type.EntityReference;

/** The two assets an edge joins. */
public record EdgeEnds(EntityReference from, EntityReference to) {
  public UUID fromId() {
    return from.getId();
  }

  public UUID toId() {
    return to.getId();
  }
}

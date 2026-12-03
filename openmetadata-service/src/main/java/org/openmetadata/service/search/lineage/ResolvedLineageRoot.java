package org.openmetadata.service.search.lineage;

import org.openmetadata.schema.type.EntityReference;

/** The indexed entity and the graph reader bound to that same document for this operation. */
public interface ResolvedLineageRoot extends LineageSearch {
  EntityReference entity();
}

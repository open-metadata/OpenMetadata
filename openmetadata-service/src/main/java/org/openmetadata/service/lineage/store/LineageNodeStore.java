package org.openmetadata.service.lineage.store;

import java.util.Collection;
import java.util.Map;
import org.openmetadata.service.lineage.model.LineageNode;

/** Reads what the assets of a lineage are called. */
public interface LineageNodeStore {
  /** The assets with these keys, by key. One that was removed is left out. */
  Map<Integer, LineageNode> read(Collection<Integer> nodeKeys);
}

package org.openmetadata.service.lineage.store;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.openmetadata.service.lineage.model.LineageNode;

/** Reads what the assets of a lineage are called. */
public interface LineageNodeStore {
  /** The assets with these keys, by key. One that was removed is left out. */
  Map<Integer, LineageNode> read(Collection<Integer> nodeKeys);

  /** The asset with this id. Empty when it has no lineage. */
  Optional<LineageNode> find(UUID assetId);

  /** The keys of those of these assets that have lineage. */
  List<Integer> keysOf(Collection<UUID> assetIds);
}

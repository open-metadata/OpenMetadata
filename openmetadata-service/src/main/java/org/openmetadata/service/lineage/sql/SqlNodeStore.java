package org.openmetadata.service.lineage.sql;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;
import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.Collection;
import java.util.Map;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.store.LineageNodeStore;

public final class SqlNodeStore implements LineageNodeStore {
  @Override
  public Map<Integer, LineageNode> read(final Collection<Integer> nodeKeys) {
    return chunks(nodeKeys).stream()
        .flatMap(chunk -> Entity.getCollectionDAO().lineageNodeDAO().read(chunk).stream())
        .collect(toMap(LineageNode::nodeKey, identity()));
  }
}

package org.openmetadata.service.lineage.sql;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;
import static org.openmetadata.service.lineage.sql.SharedRows.chunks;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.KeyRow;
import org.openmetadata.service.lineage.store.LineageNodeStore;

public final class SqlNodeStore implements LineageNodeStore {
  @Override
  public Map<Integer, LineageNode> read(final Collection<Integer> nodeKeys) {
    return chunks(nodeKeys).stream()
        .flatMap(chunk -> Entity.getCollectionDAO().lineageNodeDAO().read(chunk).stream())
        .collect(toMap(LineageNode::nodeKey, identity()));
  }

  @Override
  public Optional<LineageNode> find(final UUID assetId) {
    return Entity.getCollectionDAO()
        .lineageNodeDAO()
        .readAssets(List.of(assetId.toString()))
        .stream()
        .findFirst();
  }

  @Override
  public List<Integer> keysOf(final Collection<UUID> assetIds) {
    return chunks(assetIds.stream().map(UUID::toString).toList()).stream()
        .flatMap(chunk -> Entity.getCollectionDAO().lineageNodeDAO().find(chunk).stream())
        .map(KeyRow::rowKey)
        .toList();
  }
}

/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.migration.utils.v220.lineage;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toSet;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.lineage.FactInserts.NodeRow;
import org.openmetadata.service.migration.utils.v220.lineage.LineageAssets.Asset;

/** What the lineage tables call each asset, and whether they take it for deleted. */
final class AssetNames {
  private static final int ASSETS_PER_PAGE = 1000;

  record StoredAsset(int nodeKey, String id, String type, String fqn, boolean deleted) {
    private boolean isStill(final Asset now) {
      return fqn.equals(now.fqn()) && deleted == now.deleted();
    }
  }

  private final Handle handle;
  private final JsonText json;

  AssetNames(final Handle handle, final ConnectionType dialect) {
    this.handle = handle;
    this.json = new JsonText(dialect);
  }

  // The primary key.
  List<StoredAsset> after(final int nodeKey) {
    return handle
        .createQuery(
            "SELECT node_key, entity_id, entity_type, fqn, deleted FROM lineage_node"
                + " WHERE node_key > :last ORDER BY node_key LIMIT :limit")
        .bind("last", nodeKey)
        .bind("limit", ASSETS_PER_PAGE)
        .map(
            (rs, ctx) ->
                new StoredAsset(
                    rs.getInt(1),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getBoolean(5)))
        .list();
  }

  /** The assets that are not what they are stored as. One that is gone has its edges removed. */
  List<Asset> different(final List<StoredAsset> stored) {
    final Map<String, Set<String>> idsByType =
        stored.stream().collect(groupingBy(StoredAsset::type, mapping(StoredAsset::id, toSet())));
    final LineageAssets assets = LineageAssets.of(idsByType, handle, json);
    return stored.stream()
        .filter(asset -> assets.has(asset.id()))
        .filter(asset -> !asset.isStill(assets.byId().get(asset.id())))
        .map(asset -> assets.byId().get(asset.id()))
        .toList();
  }

  void store(final List<Asset> assets) {
    if (!assets.isEmpty()) {
      final PreparedBatch batch =
          handle.prepareBatch(
              "UPDATE lineage_node SET fqn = :fqn, fqn_hash = :fqnHash, sort_name = :sortName,"
                  + " deleted = :deleted WHERE entity_id = :entityId");
      assets.forEach(asset -> batch.bindMethods(NodeRow.of(asset)).add());
      batch.execute();
    }
  }
}

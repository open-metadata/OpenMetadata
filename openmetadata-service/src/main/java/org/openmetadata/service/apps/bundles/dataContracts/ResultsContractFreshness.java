package org.openmetadata.service.apps.bundles.dataContracts;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;

/**
 * Decides whether the validation app re-checks a contract that only holds an asset's results. Its
 * result depends on the asset, on what the asset inherits from its schema (owners, tags), and on
 * the parent contract's rules, so it is re-checked when any of them changed after the latest
 * result. A parent with an SLA is re-checked every run, since freshness depends on time; every
 * result is re-checked once it is older than {@link #MAX_RESULT_AGE}, which also catches changes
 * the timestamps above cannot see.
 */
final class ResultsContractFreshness {
  static final Duration MAX_RESULT_AGE = Duration.ofDays(7);
  private static final int SCHEMA_CACHE_SIZE = 1000;

  // One run reads the same schemas for many tables; bounded so a large catalog cannot grow it.
  private final Map<UUID, Long> schemaUpdatedAt =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Long> eldest) {
          return size() > SCHEMA_CACHE_SIZE;
        }
      };

  boolean needsValidation(
      DataContract resultsContract, EntityInterface<?> asset, DataContract parent, long now) {
    Long latestResultAt =
        resultsContract.getLatestResult() == null
            ? null
            : resultsContract.getLatestResult().getTimestamp();
    return isStale(latestResultAt, changedAt(asset, parent), parent.getSla() != null, now);
  }

  static boolean isStale(
      Long latestResultAt, long dependenciesChangedAt, boolean parentHasSla, long now) {
    return latestResultAt == null
        || parentHasSla
        || latestResultAt < dependenciesChangedAt
        || now - latestResultAt > MAX_RESULT_AGE.toMillis();
  }

  private long changedAt(EntityInterface<?> asset, DataContract parent) {
    long assetOrParent = Math.max(asset.getUpdatedAt(), parent.getUpdatedAt());
    // Instanceof on the loaded asset: only a table inherits owners and tags from a schema here.
    return asset instanceof Table table
        ? Math.max(assetOrParent, updatedAtOf(table.getDatabaseSchema().getId()))
        : assetOrParent;
  }

  private long updatedAtOf(UUID schemaId) {
    return schemaUpdatedAt.computeIfAbsent(
        schemaId,
        id ->
            Entity.<DatabaseSchema>getEntity(Entity.DATABASE_SCHEMA, id, "", Include.ALL)
                .getUpdatedAt());
  }
}

package org.openmetadata.service.jdbi3;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.SystemProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.EntityExtensionTimeSeriesDAO;
import org.openmetadata.service.util.RestUtil;

/**
 * Staging uses the table ID in the extension store, outside the FQN-keyed profile history.
 * A fresh scan ID replays the whole window. Only publication touches live rows, one batch
 * at a time in the caller's transaction, including removal of the batches and the receipt.
 */
record TableSystemProfileScan(String tableId, UUID scanId) {
  private static final long RETENTION_MS = Duration.ofDays(1).toMillis();
  private static final String SCHEMA = "systemProfileScan";

  private record Batch(long timestamp, List<SystemProfile> profiles) {}

  private record Receipt(long timestamp, int batchCount) {}

  private String extension() {
    return "systemProfile.scan." + scanId;
  }

  void stage(EntityExtensionTimeSeriesDAO store, int index, List<SystemProfile> profiles) {
    profiles.forEach(TableSystemProfileScan::validate);
    long now = System.currentTimeMillis();
    if (index == 0) {
      store.expireSystemProfileScans(tableId, now - RETENTION_MS);
    }
    if (store.getLatestExtension(tableId, extension()) != null) {
      throw new IllegalArgumentException("System profile scan already published: " + scanId);
    }
    String key = extension() + "." + index;
    store.delete(tableId, key);
    store.insert(tableId, key, SCHEMA, JsonUtils.pojoToJson(new Batch(now, profiles)));
  }

  private static void validate(SystemProfile profile) {
    if (profile == null || profile.getOperation() == null) {
      throw new IllegalArgumentException("System profile operation is required");
    }
    RestUtil.validateTimestampMilliseconds(profile.getTimestamp());
  }

  void publish(CollectionDAO dao, Table table, int count) {
    var store = dao.entityExtensionTimeSeriesDao();
    String receipt = store.getLatestExtension(tableId, extension());
    if (receipt == null) {
      for (int index = 0; index < count; index++) {
        Batch batch = takeBatch(store, index);
        dao.profilerDataTimeSeriesDao()
            .upsertSystemProfiles(
                table.getFullyQualifiedName(),
                batch.profiles().stream()
                    .map(profile -> TableRepository.systemEntityProfile(table, profile))
                    .map(JsonUtils::pojoToJson)
                    .toList());
      }
      store.insert(
          tableId,
          extension(),
          SCHEMA,
          JsonUtils.pojoToJson(new Receipt(System.currentTimeMillis(), count)));
    } else if (JsonUtils.readValue(receipt, Receipt.class).batchCount() != count) {
      throw new IllegalArgumentException("Incorrect batch count for published scan " + scanId);
    }
  }

  private Batch takeBatch(EntityExtensionTimeSeriesDAO store, int index) {
    String key = extension() + "." + index;
    String json = store.getLatestExtension(tableId, key);
    if (json == null) {
      throw new IllegalArgumentException(
          "Missing batch " + index + " for system profile scan " + scanId);
    }
    store.delete(tableId, key);
    return JsonUtils.readValue(json, Batch.class);
  }
}

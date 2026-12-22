/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.governance.workflows.inheritance;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecordWithId;
import org.openmetadata.service.jdbi3.EntityDAO.EntityIdFqnPair;
import org.openmetadata.service.jdbi3.EntityDAO.VersionStamp;
import org.openmetadata.service.util.EntityUtil;

/**
 * The children of a page that were created after their parent's change. Such a child took the
 * changed values when it was created, and the run its own creation started judges them, so an
 * inherited-change run would only supersede that run. No entity stores when it was created: it is
 * the update time of its first version, read from the entity while it is still at that version and
 * from its stored first version after. A child whose creation time cannot be read is treated as
 * older than the change, so its run starts as it did before.
 * ADR:2026-12-18-an-inherited-change-starts-no-run-on-a-child-created-after-it
 */
final class ChildrenCreatedAfter {
  static final double FIRST_VERSION = 0.1;

  private ChildrenCreatedAfter() {}

  /** The ids in {@code page} created after {@code changedAt}; none when the time is unknown. */
  static Set<UUID> of(String entityType, List<EntityIdFqnPair> page, Long changedAt) {
    Set<UUID> createdAfter = Set.of();
    if (changedAt != null && !nullOrEmpty(page)) {
      List<VersionStamp> updatedSince =
          Entity.getEntityRepository(entityType)
              .getDao()
              .listVersionStamps(page.stream().map(child -> child.id.toString()).toList())
              .stream()
              .filter(stamp -> isAfter(stamp.updatedAt(), changedAt))
              .toList();
      createdAfter =
          createdAfter(updatedSince, firstVersionTimes(entityType, updatedSince), changedAt);
    }
    return createdAfter;
  }

  /**
   * Of {@code stamps}, those created after {@code changedAt}: at their first version and updated
   * after it, or with a first version stored as updated after it.
   */
  static Set<UUID> createdAfter(
      List<VersionStamp> stamps, Map<UUID, Long> firstVersionTimes, long changedAt) {
    return stamps.stream()
        .filter(stamp -> isAfter(stamp.updatedAt(), changedAt))
        .filter(
            stamp ->
                isFirstVersion(stamp.version())
                    || isAfter(firstVersionTimes.get(stamp.id()), changedAt))
        .map(VersionStamp::id)
        .collect(Collectors.toUnmodifiableSet());
  }

  private static Map<UUID, Long> firstVersionTimes(String entityType, List<VersionStamp> stamps) {
    List<String> laterVersionIds =
        stamps.stream()
            .filter(stamp -> !isFirstVersion(stamp.version()))
            .map(stamp -> stamp.id().toString())
            .toList();
    Map<UUID, Long> times = new HashMap<>();
    if (!nullOrEmpty(laterVersionIds)) {
      Entity.getCollectionDAO()
          .entityExtensionDAO()
          .getExtensionBatch(
              laterVersionIds, EntityUtil.getVersionExtension(entityType, FIRST_VERSION))
          .forEach(stored -> times.put(stored.id(), updatedAtOf(stored)));
    }
    return times;
  }

  private static Long updatedAtOf(ExtensionRecordWithId stored) {
    JsonNode updatedAt = JsonUtils.readTree(stored.extensionJson()).path("updatedAt");
    return updatedAt.canConvertToLong() ? updatedAt.asLong() : null;
  }

  private static boolean isFirstVersion(Double version) {
    return version != null && Double.compare(version, FIRST_VERSION) == 0;
  }

  private static boolean isAfter(Long time, long reference) {
    return time != null && time > reference;
  }
}

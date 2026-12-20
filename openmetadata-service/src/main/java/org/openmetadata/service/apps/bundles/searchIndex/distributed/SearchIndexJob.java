/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.apps.bundles.searchIndex.distributed;

import com.fasterxml.jackson.core.type.TypeReference;
import java.util.Map;
import java.util.UUID;
import lombok.Builder;
import lombok.Data;
import lombok.With;
import org.openmetadata.schema.system.EventPublisherJob;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Represents a distributed search index job that coordinates reindexing across multiple servers.
 *
 * <p>A job contains the overall configuration and aggregated statistics. Individual work units are
 * tracked via {@link SearchIndexPartition}.
 */
@Data
@Builder(toBuilder = true)
@With
public class SearchIndexJob {
  /**
   * A job's {@code stagedIndexMapping} column, {@code entityType -> staged index}; empty when the
   * job has not recorded it yet.
   */
  public static Map<String, String> parseStagedIndexMapping(String json) {
    final Map<String, String> mapping =
        json == null || json.isBlank()
            ? null
            : JsonUtils.readValue(json, new TypeReference<Map<String, String>>() {});
    return mapping == null ? Map.of() : mapping;
  }

  /** Unique identifier for this job */
  private UUID id;

  /** Current status of the job */
  private IndexJobStatus status;

  /** Job configuration (entities to index, batch size, etc.) */
  private EventPublisherJob jobConfiguration;

  /** Prefix for staged indices during recreation */
  private String targetIndexPrefix;

  /**
   * Mapping of entity type to staged index name. Used during index recreation to allow participant
   * servers to write to the correct staged indices.
   */
  private Map<String, String> stagedIndexMapping;

  /**
   * Mapping of entity type to the live index it is rewritten in, for entity types whose index
   * definition is unchanged. Promotion never touches these.
   */
  private Map<String, String> inPlaceIndexMapping;

  /** Total records across all partitions */
  private long totalRecords;

  /** Total records processed so far */
  private long processedRecords;

  /** Total records successfully indexed */
  private long successRecords;

  /** Total records that failed to index */
  private long failedRecords;

  /** Per-entity type statistics */
  private Map<String, EntityTypeStats> entityStats;

  /** Per-server statistics (for distributed jobs) */
  private Map<String, ServerStats> serverStats;

  /** User who created the job */
  private String createdBy;

  /** Timestamp when job was created */
  private long createdAt;

  /** Timestamp when job started processing */
  private Long startedAt;

  /** Timestamp when job completed */
  private Long completedAt;

  /** Timestamp of last update */
  private long updatedAt;

  /** Error message if job failed */
  private String errorMessage;

  /**
   * Registration deadline timestamp. Servers must register before this deadline to participate in
   * fair work distribution. After the deadline, claiming can begin with accurate server count.
   */
  private Long registrationDeadline;

  /** Number of servers registered for this job before the registration deadline */
  private Integer registeredServerCount;

  /** Calculate overall progress percentage */
  public double getProgressPercent() {
    if (totalRecords <= 0) return 0.0;
    return processedRecords * 100.0 / totalRecords;
  }

  /** Check if job is in a terminal state */
  public boolean isTerminal() {
    return status != null && status.isTerminal();
  }

  /** Check if job is running */
  public boolean isRunning() {
    return status == IndexJobStatus.RUNNING;
  }

  /**
   * Whether all partitions have finished processing, i.e. the job is either promoting its staged
   * indexes or already terminal. Waiters that only care that processing is done (not that promotion
   * has finished) stop once the job reaches this point.
   */
  public boolean isProcessingComplete() {
    return isTerminal() || status == IndexJobStatus.PROMOTING;
  }

  /** Statistics for a specific entity type */
  @Data
  @Builder
  public static class EntityTypeStats {
    private String entityType;
    private long totalRecords;
    private long processedRecords;
    private long successRecords;
    private long failedRecords;

    /**
     * Records read but not indexed for a non-failure reason — chiefly stale-relationship
     * orphans (e.g. a {@code testCaseResolutionStatus} whose parent test case was hard-deleted).
     * Counted separately so {@code totalRecords = successRecords + failedRecords + warningRecords}.
     */
    @Builder.Default private long warningRecords = 0;

    private int totalPartitions;
    private int completedPartitions;
    private int failedPartitions;

    /** Cumulative time (ms) spent in the Reader stage for this entity (DB read latency). */
    @Builder.Default private long readerTimeMs = 0;

    /** Cumulative time (ms) spent building search docs for this entity (CPU). */
    @Builder.Default private long processTimeMs = 0;

    /** Cumulative time (ms) spent in OpenSearch / Elasticsearch bulk writes for this entity. */
    @Builder.Default private long sinkTimeMs = 0;

    /** Cumulative time (ms) spent generating embeddings for this entity. */
    @Builder.Default private long vectorTimeMs = 0;

    public double getProgressPercent() {
      if (totalRecords <= 0) return 0.0;
      return processedRecords * 100.0 / totalRecords;
    }
  }

  /** Statistics for a specific server participating in the job */
  @Data
  @Builder
  public static class ServerStats {
    private String serverId;
    private long processedRecords;
    private long successRecords;
    private long failedRecords;
    private int totalPartitions;
    private int completedPartitions;
    private int processingPartitions;
    @Builder.Default private long readerTimeMs = 0;
    @Builder.Default private long processTimeMs = 0;
    @Builder.Default private long sinkTimeMs = 0;
    @Builder.Default private long vectorTimeMs = 0;
  }
}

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

package org.openmetadata.service.governance.workflows.elements.nodes.automatedTask.sink;

import java.time.Duration;
import java.util.List;
import org.openmetadata.schema.EntityInterface;

/**
 * Interface for sink providers that push entity data to external systems.
 *
 * <p>Implementations of this interface are registered with {@link SinkProviderRegistry} and are
 * invoked by workflow sink tasks to write entity data to destinations such as Git repositories,
 * webhooks, or HTTP endpoints.
 */
public interface SinkProvider {

  /** Entities handed to {@link #writeBatch} per call unless the provider asks for another size. */
  int DEFAULT_BATCH_SIZE = 100;

  /**
   * Returns the sink type identifier that this provider handles.
   *
   * @return the sink type (e.g., "git", "webhook", "httpEndpoint")
   */
  String getSinkType();

  /**
   * Writes a single entity to the sink destination.
   *
   * @param context the sink context containing configuration and metadata
   * @param entity the entity to write
   * @return the result of the write operation
   */
  SinkResult write(SinkContext context, EntityInterface<?> entity);

  /**
   * Writes multiple entities to the sink destination in a batch operation.
   *
   * <p>For sinks that support batch operations (e.g., Git with a single commit), this method
   * provides better efficiency than calling {@link #write} multiple times.
   *
   * @param context the sink context containing configuration and metadata
   * @param entities the list of entities to write
   * @return the result of the batch write operation
   */
  SinkResult writeBatch(SinkContext context, List<EntityInterface<?>> entities);

  /**
   * Releases any resources held by the sink provider.
   *
   * <p>Called after sink operations are complete to clean up connections, file handles, etc.
   */
  void close();

  /**
   * Returns whether this sink supports batch operations.
   *
   * <p>If true, the sink task may call {@link #writeBatch} instead of individual {@link #write}
   * calls when batch mode is enabled.
   *
   * @return true if batch operations are supported
   */
  default boolean supportsBatch() {
    return false;
  }

  /**
   * Number of entities the provider wants in the next {@link #writeBatch} call. Batch execution
   * asks before fetching each sub-batch, and fetches the next sub-batch while the current one is
   * being written, so a provider that sizes its writes from their outcome is asked one call ahead.
   *
   * @return the preferred number of entities for the next batch write, at least 1
   */
  default int nextBatchSize() {
    return DEFAULT_BATCH_SIZE;
  }

  /**
   * Completes a batch execution after its last {@link #writeBatch} call. A provider that holds
   * entities back across calls, to write them together, writes them here and reports them in the
   * returned result; called once per batch execution, also when sub-batches were skipped.
   *
   * @param context the sink context of the batch execution
   * @return the outcome of the writes made here; an empty successful result when there were none
   */
  default SinkResult finishBatch(SinkContext context) {
    return SinkResult.builder().success(true).build();
  }

  /**
   * How often the sink node writes again the entities this provider failed, each time after a wait
   * on a timer rather than in the job. Never, by default.
   */
  default RetryPolicy retryPolicy() {
    return RetryPolicy.NONE;
  }

  /** Up to {@code maxRetries} more passes, the first after {@code delaySeconds}, then doubling. */
  record RetryPolicy(int maxRetries, int delaySeconds) {
    public static final RetryPolicy NONE = new RetryPolicy(0, 0);

    /** The wait before pass {@code attempt + 1}, capped at 8 times the first; at least 1 s. */
    public Duration delayBefore(int attempt) {
      return Duration.ofSeconds(Math.max(1, (long) delaySeconds << Math.min(attempt, 3)));
    }
  }

  /**
   * Validates the sink configuration.
   *
   * <p>Called before write operations to ensure the configuration is valid.
   *
   * @param config the sink configuration to validate
   * @throws IllegalArgumentException if the configuration is invalid
   */
  default void validate(Object config) {
    // Default no-op validation
  }
}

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

package org.openmetadata.it.util;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import org.awaitility.Awaitility;
import org.openmetadata.schema.api.configuration.rdf.InferenceMaterializationResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.rdf.inference.InferenceRuleService;
import org.openmetadata.service.rdf.inference.InferenceRunInProgressException;
import org.openmetadata.service.rdf.inference.InferenceRunSupersededException;

/** Materialization runs that tolerate contention for the cluster-wide run lock. */
public final class RdfInferenceRuns {
  private static final Duration RUN_LOCK_WAIT = Duration.ofMinutes(3);
  private static final Duration RETRY_INTERVAL = Duration.ofSeconds(1);

  private RdfInferenceRuns() {}

  /**
   * Retry when another materialization holds the lock or concurrent writes supersede the run.
   */
  public static InferenceMaterializationResult materializeWhenIdle(
      final boolean force, final String ruleName) {
    final InferenceRuleService inferenceRules =
        InferenceRuleService.forRepository(
            RdfRepository.getInstance(), Entity.getCollectionDAO(), Clock.systemUTC());
    return Awaitility.await("inference materialization run")
        .atMost(RUN_LOCK_WAIT)
        .pollInterval(RETRY_INTERVAL)
        .ignoreExceptionsMatching(
            failure ->
                failure instanceof InferenceRunInProgressException
                    || failure instanceof InferenceRunSupersededException)
        .until(() -> inferenceRules.materialize(force, ruleName), Objects::nonNull);
  }
}

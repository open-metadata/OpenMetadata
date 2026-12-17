/*
 *  Copyright 2024 Collate.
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
package org.openmetadata.it.search.shape;

import java.util.List;
import java.util.Optional;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration.SearchType;

/**
 * Opt-in list of search-index shapes whose non-OK outcome is consciously accepted. A case listed
 * here is tolerated (the canary stays green and logs the reason); ANY case NOT listed must index
 * and be queryable (Outcome.OK) or {@link org.openmetadata.it.tests.search.scale.EntityShapeScaleIT} fails red.
 *
 * <p>Add an entry to accept a limit (e.g. "1M columns may fail"); remove it (or fix the root cause)
 * to make the case red again. Granularity is per (engine, entityType, dimension, rung). Use {@link
 * #ALL_ENTITIES} as the entityType for a limit that is inherent to the engine (not one entity's
 * mapping) and therefore universal across every indexed type, and {@link #ANY_ENGINE} unless the
 * limit only trips on one engine.
 */
public final class AcceptedLimits {

  /**
   * Wildcard entityType. An {@link Accepted} declared with this matches the given dimension+rung for
   * every entity type — use it for inherent ES/OS limits rather than repeating the same entry once
   * per entity.
   */
  public static final String ALL_ENTITIES = "*";

  /**
   * Sentinel engine: an {@link Accepted} declared with this applies regardless of the active search
   * engine. Use a concrete {@link SearchType} only when a limit is engine-specific — e.g. the 10MB
   * {@code http.max_content_length} on AWS-managed OpenSearch that rejects the 16MB size cases,
   * which self-hosted Elasticsearch (100MB default) indexes fine.
   */
  public static final SearchType ANY_ENGINE = null;

  public record Accepted(
      SearchType engine,
      String entityType,
      String dimension,
      String rung,
      Outcome outcome,
      String reason) {}

  private static final List<Accepted> ACCEPTED =
      List.of(
          new Accepted(
              ANY_ENGINE,
              ALL_ENTITIES,
              "owners.count",
              "aboveNestedLimit",
              Outcome.REJECTED,
              "owners is a nested field; ramping past the server-controlled "
                  + "index.mapping.nested_objects.limit (SearchFieldLimits.getNestedObjectsLimit) is "
                  + "rejected by the engine. The rung magnitude is derived from that limit, so this "
                  + "tracks the server config. No real entity has that many owners."),
          new Accepted(
              ANY_ENGINE,
              ALL_ENTITIES,
              "keyword.overIgnoreAbove",
              "300chars",
              Outcome.DEGRADED_UNSEARCHABLE,
              "displayName.keyword sets ignore_above:256 in the served index mapping (a per-field "
                  + "cap harden() preserves — not one of the tunable SearchFieldLimits). A 300-char "
                  + "value stays in _source and full-text searchable, but is dropped from the keyword "
                  + "term index so exact-match on displayName.keyword misses."));

  private AcceptedLimits() {}

  public static Optional<Accepted> find(
      final SearchType engine, final String entityType, final String dimension, final String rung) {
    return ACCEPTED.stream()
        .filter(
            a ->
                (a.engine() == ANY_ENGINE || a.engine() == engine)
                    && (a.entityType().equals(ALL_ENTITIES) || a.entityType().equals(entityType))
                    && a.dimension().equals(dimension)
                    && a.rung().equals(rung))
        .findFirst();
  }
}

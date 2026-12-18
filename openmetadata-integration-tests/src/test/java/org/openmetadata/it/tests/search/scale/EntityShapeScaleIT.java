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
package org.openmetadata.it.tests.search.scale;

import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.search.shape.AcceptedLimits;
import org.openmetadata.it.search.shape.EntityShapeRegistry;
import org.openmetadata.it.search.shape.Outcome;
import org.openmetadata.it.search.shape.PlannedCase;
import org.openmetadata.it.search.shape.ShapeCanary;
import org.openmetadata.it.search.shape.ShapeResult;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration.SearchType;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Measures how each entity's search index copes with volume and where it stops: ladders of 1k to
 * 100k elements, 1 MB to 16 MB of text, custom properties past the total-fields limit, owners either
 * side of the nested-objects limit, struct columns past the depth limit, and a keyword over {@code
 * ignore_above}. A shape the engine refuses or degrades fails unless {@link AcceptedLimits} accepts
 * it.
 *
 * <p>Scope: the measurement half of the shape suite. It never gates a merge and runs on demand with
 * {@code -P scale-it}. Every ladder rung (any count or size above one, any shape that crosses an
 * engine limit) belongs here. One ordinary document per entity type, every field set once, is
 * {@code EntityShapeIT} in the merge queue; mapping rules readable from the mapping files are unit
 * tests in {@code EntityIndexMappingRulesTest}.
 */
@Tag("scale")
class EntityShapeScaleIT {
  private static final Logger LOG = LoggerFactory.getLogger(EntityShapeScaleIT.class);

  private final ShapeCanary canary =
      new ShapeCanary(
          Entity.getSearchRepository(), new SearchClient(OssTestServer.defaultHandle()));
  private final SearchType engine = Entity.getSearchRepository().getSearchType();

  @BeforeAll
  static void setupAll() {
    assumeFalse(
        OssTestServer.isExternalMode(),
        "EntityShapeScaleIT builds throwaway shadow indices via raw engine writes, unsupported in external mode");
    SdkClients.adminClient();
  }

  static Stream<Arguments> cases() {
    return new EntityShapeRegistry().scaleCases().stream().map(Arguments::of);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void sweep(final PlannedCase plannedCase) {
    final ShapeResult result =
        canary.index(plannedCase.entityType(), plannedCase.entity().get(), plannedCase.probe());
    final Outcome observed = result.outcome();
    final Optional<AcceptedLimits.Accepted> accepted =
        AcceptedLimits.find(
            engine, plannedCase.entityType(), plannedCase.dimension(), plannedCase.rung().label());
    final boolean tolerated = accepted.map(a -> a.outcome() == observed).orElse(false);
    if (observed == Outcome.OK) {
      if (accepted.isPresent()) {
        LOG.warn(
            "STALE AcceptedLimits: {} now indexes OK, remove its exemption ({})",
            plannedCase.label(),
            accepted.orElseThrow().reason());
      }
    } else if (tolerated) {
      LOG.info(
          "ACCEPTED {} -> {}: {}", plannedCase.label(), observed, accepted.orElseThrow().reason());
    } else {
      fail(
          plannedCase.label()
              + " must index + be queryable but got "
              + observed
              + (result.detail().isBlank() ? "" : " [" + result.detail() + "]")
              + ". Fix the cause, or opt-in via AcceptedLimits if this limit is acceptable.");
    }
  }
}

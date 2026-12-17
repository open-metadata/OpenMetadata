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
 * Measures where each entity's search index stops accepting a document: 50k tags or followers,
 * child collections of 10k to 100k elements, 16 MB text, owners either side of the nested-objects
 * limit, and a keyword over {@code ignore_above}. A shape the engine refuses or degrades fails
 * unless {@link AcceptedLimits} accepts it.
 *
 * <p>A measurement, not a merge gate ({@code java-tests.md}, benchmarks): these documents are
 * tens of thousands of elements or many megabytes each, they mostly measure the engine's own
 * configuration, and the mapping behaviour the merge queue must guard is in {@code EntityShapeIT}
 * with ordinary and boundary shapes. Runs with {@code -P scale-it}.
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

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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.search.shape.EntityShapeRegistry;
import org.openmetadata.it.search.shape.Outcome;
import org.openmetadata.it.search.shape.PlannedCase;
import org.openmetadata.it.search.shape.ShapeCanary;
import org.openmetadata.it.search.shape.ShapeResult;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.service.Entity;

/**
 * Every indexed entity's served search mapping accepts, stores and returns a document of ordinary
 * and boundary shape: a 1 MB description, 1k tags, owners, followers, custom properties past the
 * total-fields limit (the shape that caught five mappings without an {@code extension} block),
 * child collections at 1k and, where the type has one, at the 10k column limit, and table struct
 * columns 25 levels deep.
 *
 * <p>Each case builds the document with the server's own index builder and writes it to its own
 * throwaway copy of the live index, so cases share nothing and run concurrently. One index per case
 * because a dynamically mapped field cannot be removed from an index once a document added it.
 *
 * <p>Scope: the merge-queue half of the shape suite. A case belongs here when it is a shape a real
 * entity can have, or the smallest shape that crosses a limit our mappings must absorb, and it
 * must index OK. Capacity shapes and accepted engine limits go to {@code EntityShapeScaleIT}. The
 * rule for a new case is on {@code search.shape.Rung}: {@code Rung.of} lands here, {@code
 * Rung.scale} there.
 */
class EntityShapeIT {
  private final ShapeCanary canary =
      new ShapeCanary(
          Entity.getSearchRepository(), new SearchClient(OssTestServer.defaultHandle()));

  @BeforeAll
  static void setupAll() {
    assumeFalse(
        OssTestServer.isExternalMode(),
        "EntityShapeIT builds throwaway shadow indices via raw engine writes, unsupported in external mode");
    SdkClients.adminClient();
  }

  static Stream<Arguments> cases() {
    return new EntityShapeRegistry().gatingCases().stream().map(Arguments::of);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void mappingIndexesShape(final PlannedCase plannedCase) {
    final ShapeResult result = index(plannedCase);
    assertEquals(
        Outcome.OK,
        result.outcome(),
        plannedCase.label() + " must index and be retrievable [" + result.detail() + "]");
  }

  private ShapeResult index(final PlannedCase plannedCase) {
    return canary.index(plannedCase.entityType(), plannedCase.entity().get(), plannedCase.probe());
  }
}

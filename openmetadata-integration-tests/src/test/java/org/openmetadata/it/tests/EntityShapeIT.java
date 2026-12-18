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
 * Every indexed entity type's served search mapping accepts, stores and returns its document: one
 * case per type, with every field set once (description, display name, a tag, an owner, a follower,
 * a custom property, one element of each child collection such as columns or schema fields). It
 * needs the search engine because the engine decides whether our document builder's output fits our
 * mapping. A failure names the entity type and carries the engine's error.
 *
 * <p>Each case writes to its own throwaway copy of the live index, so cases share nothing and run
 * concurrently.
 *
 * <p>Scope: no volume and no limits here. A count or size above one, or a shape that crosses an
 * engine limit, is a ladder rung and runs in {@code EntityShapeScaleIT}. Mapping rules that can be
 * read from the mapping files (which fields are nested, how {@code extension} is mapped) are unit
 * tests in {@code EntityIndexMappingRulesTest}. A new field goes in a shared mutation or a profile
 * and lands here and in its ladder automatically ({@code EntityShapeRegistry}).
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

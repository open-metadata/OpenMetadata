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
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.search.shape.EntityShapeProfile;
import org.openmetadata.it.search.shape.EntityShapeRegistry;
import org.openmetadata.it.search.shape.Outcome;
import org.openmetadata.it.search.shape.ShapeCanary;
import org.openmetadata.it.search.shape.ShapeResult;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.service.Entity;

/**
 * For each entity type with a profile in {@code EntityShapeRegistry}, the served search mapping
 * accepts, stores and returns its document, built by the server's own index builder. The document
 * sets the shared fields once (description, display name, a tag, an owner, a follower and, where the
 * type supports them, a custom property) plus the type-specific fields its profile sets, with one
 * element per collection such as columns or schema fields. A field no profile sets is not covered
 * here. It needs the search engine because the engine decides whether the builder's output fits the
 * mapping. A failure names the entity type and carries the engine's error.
 *
 * <p>Each case writes to its own throwaway copy of the live index, so cases share nothing and run
 * concurrently.
 *
 * <p>Scope: one document per type, no volume. More elements of a field go through the same mapping
 * rules as one, so they add time, not coverage. Rules that can be read from the mapping files (how
 * {@code extension} and nested children are mapped, which collections are nested, which fields the
 * search settings name) are unit tests in {@code EntityIndexMappingRulesTest}. System load and
 * capacity belong to the scale suite ({@code -P scale-it}).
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

  static Stream<Named<EntityShapeProfile>> profiles() {
    return new EntityShapeRegistry()
        .profiles().stream().map(profile -> Named.of(profile.entityType(), profile));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("profiles")
  void mappingAcceptsTheDocument(final EntityShapeProfile profile) {
    final ShapeResult result =
        canary.index(profile.entityType(), EntityShapeRegistry.document(profile));
    assertEquals(
        Outcome.OK,
        result.outcome(),
        profile.entityType() + " must index and be retrievable [" + result.detail() + "]");
  }
}

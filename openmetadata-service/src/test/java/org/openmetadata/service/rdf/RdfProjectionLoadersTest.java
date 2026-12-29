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
package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheKeys;
import org.openmetadata.service.cache.CachedReadBundle;
import org.openmetadata.service.cache.EntityCacheBypass;
import org.openmetadata.service.cache.InMemoryCacheProvider;
import org.openmetadata.service.util.FreshReadScope;

/** A replayed write projects what the database holds, whatever a cache still says. */
class RdfProjectionLoadersTest {
  private static final String OWNERS = "owners";

  private final RdfQualityEvidenceSource evidence = mock(RdfQualityEvidenceSource.class);

  @Test
  void anOwnerOnlyTheCachedReadBundleStillNamesIsNotLoaded() {
    final CachedReadBundle bundles =
        new CachedReadBundle(new InMemoryCacheProvider(), new CacheKeys("test"), new CacheConfig());
    final UUID tableId = UUID.randomUUID();
    final CachedReadBundle.Dto namingADeletedOwner = new CachedReadBundle.Dto();
    namingADeletedOwner.relations =
        Map.of(
            OWNERS, List.of(new EntityReference().withId(UUID.randomUUID()).withType(Entity.USER)));
    bundles.put(Entity.TABLE, tableId, namingADeletedOwner);

    final var loaded =
        RdfProjectionLoaders.withQualityEvidence(
                (type, id) -> table(id, ownersOf(bundles.get(type, id))),
                new RdfQualityEvidence(evidence))
            .apply(Entity.TABLE, tableId);

    assertEquals(List.of(), loaded.getOwners());
    assertEquals(1, ownersOf(bundles.get(Entity.TABLE, tableId)).size(), "the bundle stays warm");
  }

  /** A test case's quality evidence is about a table, so that table is read fresh too. */
  @Test
  void theTestedTableIsReadOutsideTheCachesToo() {
    final List<Boolean> cacheFree = new ArrayList<>();
    when(evidence.liveTable(anyString()))
        .thenAnswer(
            read -> {
              cacheFree.add(FreshReadScope.isActive() && EntityCacheBypass.isSkipped());
              return Optional.of(table(UUID.randomUUID(), List.of()));
            });

    RdfProjectionLoaders.withQualityEvidence(
            (type, id) ->
                new TestCase()
                    .withId(id)
                    .withFullyQualifiedName("svc.db.sch.tbl.case")
                    .withEntityLink("<#E::table::svc.db.sch.tbl>"),
            new RdfQualityEvidence(evidence))
        .apply(Entity.TEST_CASE, UUID.randomUUID());

    assertEquals(List.of(true), cacheFree);
    assertFalse(FreshReadScope.isActive() || EntityCacheBypass.isSkipped());
  }

  /** What a repository reads: the cached bundle when there is one, else the database's no owners. */
  private static List<EntityReference> ownersOf(final CachedReadBundle.Dto cached) {
    return cached == null ? List.of() : cached.relations.get(OWNERS);
  }

  private static Table table(final UUID id, final List<EntityReference> owners) {
    return new Table()
        .withId(id)
        .withFullyQualifiedName("svc.db.sch.tbl")
        .withColumns(List.of())
        .withTags(List.of())
        .withOwners(owners);
  }
}

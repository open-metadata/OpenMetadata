/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.GlossaryTermRepository.UsagePage;
import org.openmetadata.service.util.FullyQualifiedName;

class GlossaryTermTaggedAssetsTest {
  private static final String TABLE = "svc.db.schema.orders";
  private static final int PAGE = 1000;

  @Test
  void aTaggedTableBehindAFullPageOfColumnsThatInheritItsTermStillResolves() {
    final EntityReference table = reference(TABLE, Entity.TABLE);
    final List<Integer> asked = new ArrayList<>();

    final Map<String, EntityReference> found =
        GlossaryTermRepository.taggedAssets(
            Set.of(hash(TABLE)),
            from -> {
              asked.add(from);
              return from == 0
                  ? new UsagePage(columnsOf(TABLE, PAGE), PAGE)
                  : new UsagePage(List.of(table), 1);
            });

    assertEquals(table.getId(), found.get(hash(TABLE)).getId());
    assertEquals(List.of(0, PAGE), asked);
  }

  @Test
  void documentsTagUsageDoesNotNameAreLeftOut() {
    final Map<String, EntityReference> found =
        GlossaryTermRepository.taggedAssets(
            Set.of(hash(TABLE)), from -> new UsagePage(columnsOf(TABLE, 3), 3));

    assertTrue(found.isEmpty(), found.toString());
  }

  @Test
  void pagingStopsOnceEveryTaggedAssetIsFound() {
    final List<Integer> asked = new ArrayList<>();
    final List<EntityReference> fullPage = new ArrayList<>(columnsOf(TABLE, PAGE - 1));
    fullPage.add(reference(TABLE, Entity.TABLE));

    GlossaryTermRepository.taggedAssets(
        Set.of(hash(TABLE)),
        from -> {
          asked.add(from);
          return new UsagePage(fullPage, PAGE);
        });

    assertEquals(List.of(0), asked);
  }

  @Test
  void pagingNeverAsksPastTheSearchResultWindow() {
    final List<Integer> asked = new ArrayList<>();

    GlossaryTermRepository.taggedAssets(
        Set.of(hash(TABLE)),
        from -> {
          asked.add(from);
          return new UsagePage(columnsOf(TABLE, PAGE), PAGE);
        });

    assertEquals(IntStream.range(0, 10).map(page -> page * PAGE).boxed().toList(), asked);
  }

  @Test
  void noTaggedAssetAsksNothing() {
    final List<Integer> asked = new ArrayList<>();

    final Map<String, EntityReference> found =
        GlossaryTermRepository.taggedAssets(
            Set.of(),
            from -> {
              asked.add(from);
              return new UsagePage(List.of(), 0);
            });

    assertTrue(found.isEmpty());
    assertTrue(asked.isEmpty());
  }

  private static List<EntityReference> columnsOf(String table, int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> reference("%s.col%d".formatted(table, i), Entity.TABLE_COLUMN))
        .toList();
  }

  private static EntityReference reference(String fqn, String type) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withFullyQualifiedName(fqn)
        .withType(type);
  }

  private static String hash(String fqn) {
    return FullyQualifiedName.buildHash(fqn);
  }
}

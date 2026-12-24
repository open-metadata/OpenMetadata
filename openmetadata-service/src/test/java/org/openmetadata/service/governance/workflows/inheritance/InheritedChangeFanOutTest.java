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

package org.openmetadata.service.governance.workflows.inheritance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChangeFanOut.Args;
import org.openmetadata.service.governance.workflows.inheritance.InheritedChangeFanOut.Scope;
import org.openmetadata.service.jdbi3.EntityDAO.EntityIdFqnPair;
import org.openmetadata.service.util.FullyQualifiedName;

class InheritedChangeFanOutTest {
  private static final Scope SCHEMAS = new Scope(Entity.DATABASE_SCHEMA, List.of("owners"));
  private static final Scope TABLES = new Scope(Entity.TABLE, List.of("owners"));
  private static final long CHANGED_AT = 1_700_000_000_000L;

  @Test
  void aFullPageIsFollowedByTheRestOfTheSameType() {
    List<EntityIdFqnPair> page = page(InheritedChangeFanOut.PAGE_SIZE);

    Args next = InheritedChangeFanOut.next(args(List.of(SCHEMAS, TABLES)), page).orElseThrow();

    assertEquals(List.of(SCHEMAS, TABLES), next.scopes());
    assertEquals(FullyQualifiedName.buildHash(page.getLast().fqn), next.afterHash());
    assertEquals(CHANGED_AT, next.changedAt());
  }

  @Test
  void aPageQueuedBeforeTheChangeTimeWasRecordedStillReads() {
    Args stored =
        JsonUtils.readValue(
            """
            {"parentType":"database","parentId":"%s","parentFqn":"service.db",
             "scopes":[{"entityType":"table","fields":["owners"]}],"afterHash":null,
             "updatedBy":"admin","triggeringBot":null,"attempt":0}
            """
                .formatted(UUID.randomUUID()),
            Args.class);

    assertNull(stored.changedAt());
  }

  @Test
  void aShortPageMovesOnToTheNextTypeFromItsStart() {
    Args next = InheritedChangeFanOut.next(args(List.of(SCHEMAS, TABLES)), page(3)).orElseThrow();

    assertEquals(List.of(TABLES), next.scopes());
    assertNull(next.afterHash());
  }

  @Test
  void theLastShortPageEndsTheWalk() {
    assertTrue(InheritedChangeFanOut.next(args(List.of(TABLES)), page(0)).isEmpty());
  }

  private static Args args(List<Scope> scopes) {
    return new Args(
        Entity.DATABASE,
        UUID.randomUUID(),
        "service.db",
        scopes,
        "previous",
        "admin",
        null,
        0,
        CHANGED_AT);
  }

  private static List<EntityIdFqnPair> page(int size) {
    return IntStream.range(0, size)
        .mapToObj(
            index ->
                new EntityIdFqnPair(UUID.randomUUID(), "service.db.schema_%05d".formatted(index)))
        .toList();
  }
}

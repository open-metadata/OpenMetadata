/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.util.EntityUtil.Fields;

class SharedInheritanceScopeTest {

  private static final Fields OWNERS = new Fields(Set.of("owners"));
  private static final Fields OWNERS_AND_TAGS = new Fields(Set.of("owners", "tags"));

  private final UUID schemaId = UUID.randomUUID();

  @Test
  void anAncestorIsLoadedOnceInsideAScope() {
    try (SharedInheritanceScope ignored = SharedInheritanceScope.open()) {
      assertEquals("first", loadSchema(OWNERS, "first"));
      assertEquals("first", loadSchema(OWNERS, "second"));
    }
  }

  @Test
  void anAncestorIsLoadedAgainForOtherFields() {
    try (SharedInheritanceScope ignored = SharedInheritanceScope.open()) {
      assertEquals("first", loadSchema(OWNERS, "first"));
      assertEquals("second", loadSchema(OWNERS_AND_TAGS, "second"));
    }
  }

  @Test
  void nothingIsSharedWithoutAScope() {
    assertEquals("first", loadSchema(OWNERS, "first"));
    assertEquals("second", loadSchema(OWNERS, "second"));
  }

  @Test
  void nothingOutlivesTheScopeThatLoadedIt() {
    try (SharedInheritanceScope ignored = SharedInheritanceScope.open()) {
      loadSchema(OWNERS, "first");
    }

    assertEquals("second", loadSchema(OWNERS, "second"));
  }

  @Test
  void aNestedScopeStartsEmptyAndRestoresTheOuterOne() {
    try (SharedInheritanceScope outer = SharedInheritanceScope.open()) {
      loadSchema(OWNERS, "outer");
      try (SharedInheritanceScope inner = SharedInheritanceScope.open()) {
        assertEquals("inner", loadSchema(OWNERS, "inner"));
      }
      assertEquals("outer", loadSchema(OWNERS, "reloaded"));
    }
  }

  @Test
  void closingTheOuterScopeFirstFailsAndLeavesNothingShared() {
    SharedInheritanceScope outer = SharedInheritanceScope.open();
    loadSchema(OWNERS, "outer");
    SharedInheritanceScope inner = SharedInheritanceScope.open();
    loadSchema(OWNERS, "inner");

    assertThrows(IllegalStateException.class, outer::close);
    assertEquals("after outer", loadSchema(OWNERS, "after outer"));

    assertThrows(IllegalStateException.class, inner::close);
    assertEquals("after inner", loadSchema(OWNERS, "after inner"));
  }

  @Test
  void theHundredAndFirstAncestorEvictsOnlyTheOldest() {
    UUID second = UUID.randomUUID();
    try (SharedInheritanceScope ignored = SharedInheritanceScope.open()) {
      loadSchema(OWNERS, "oldest");
      loadDatabase(second, "second");
      loadOtherDatabases(98);
      assertEquals("oldest", loadSchema(OWNERS, "reloaded"), "100 ancestors are all kept");

      loadOtherDatabases(1);

      assertEquals("second", loadDatabase(second, "reloaded"), "the second oldest is kept");
      assertEquals("reloaded", loadSchema(OWNERS, "reloaded"), "the evicted one is loaded again");
      assertEquals("reloaded", loadSchema(OWNERS, "again"), "and is shared from then on");
    }
  }

  @Test
  void loadingAnAncestorMayLoadItsOwnParent() {
    UUID databaseId = UUID.randomUUID();
    try (SharedInheritanceScope ignored = SharedInheritanceScope.open()) {
      EntityInterface<?> schema =
          SharedInheritanceScope.load(
              Entity.DATABASE_SCHEMA,
              schemaId,
              OWNERS,
              Include.ALL,
              () -> new DatabaseSchema().withName("under " + loadDatabase(databaseId, "db")));

      assertEquals("under db", schema.getName());
      assertEquals("db", loadDatabase(databaseId, "reloaded"));
    }
  }

  @Test
  void aMissingAncestorIsNotRemembered() {
    try (SharedInheritanceScope ignored = SharedInheritanceScope.open()) {
      assertThrows(
          EntityNotFoundException.class,
          () ->
              SharedInheritanceScope.load(
                  Entity.DATABASE_SCHEMA,
                  schemaId,
                  OWNERS,
                  Include.ALL,
                  () -> {
                    throw EntityNotFoundException.byMessage("gone");
                  }));

      assertEquals("found", loadSchema(OWNERS, "found"));
    }
  }

  private String loadSchema(Fields fields, String name) {
    return SharedInheritanceScope.load(
            Entity.DATABASE_SCHEMA,
            schemaId,
            fields,
            Include.ALL,
            () -> new DatabaseSchema().withName(name))
        .getName();
  }

  private static void loadOtherDatabases(int count) {
    IntStream.range(0, count).forEach(ignored -> loadDatabase(UUID.randomUUID(), "other"));
  }

  private static String loadDatabase(UUID id, String name) {
    return SharedInheritanceScope.load(
            Entity.DATABASE, id, OWNERS, Include.ALL, () -> new Database().withName(name))
        .getName();
  }
}

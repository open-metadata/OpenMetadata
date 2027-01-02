/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package org.openmetadata.service.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RowSelectionTest {
  @Test
  void anUpdateSelectsItsRowsWithItsOwnPredicate() {
    final RowSelection selection =
        RowSelection.of(
            "UPDATE persona_entity SET json = JSON_SET(json, '$.default', false) "
                + "WHERE JSON_EXTRACT(json, '$.default') = true AND id != :excludeId");

    assertEquals("persona_entity", selection.table());
    assertEquals(false, selection.delete());
    assertEquals(
        "SELECT id FROM persona_entity WHERE JSON_EXTRACT(json, '$.default') = true"
            + " AND id != :excludeId ORDER BY id FOR UPDATE",
        selection.query("id", "id"));
  }

  @Test
  void aWhereInsideTheSetClauseIsNotThePredicate() {
    final RowSelection selection =
        RowSelection.of(
            "UPDATE task_entity SET json = (SELECT json FROM other WHERE other.id = :id), "
                + "note = 'where it was' WHERE id = :id");

    assertEquals("id = :id", selection.predicate());
  }

  @Test
  void aDeleteWithoutPredicateSelectsEveryRow() {
    final RowSelection selection = RowSelection.of("DELETE FROM task_entity");

    assertTrue(selection.delete());
    assertEquals("", selection.predicate());
    assertEquals("SELECT id FROM task_entity ORDER BY id FOR UPDATE", selection.query("id", "id"));
  }

  @Test
  void anAntiJoinKeepsItsSubquery() {
    final RowSelection selection =
        RowSelection.of(
            "delete from table_entity where id not in (select toId from entity_relationship "
                + "where fromEntity = 'databaseSchema' and toEntity = 'table')");

    assertEquals(
        "id not in (select toId from entity_relationship where fromEntity = 'databaseSchema'"
            + " and toEntity = 'table')",
        selection.predicate());
  }

  @Test
  void aColumnNamedLikeTheKeywordIsNotThePredicate() {
    assertEquals(
        "id = :id", RowSelection.of("UPDATE t SET json_where = 1 WHERE id = :id").predicate());
  }

  @Test
  void anInsertIsNotARowSelection() {
    assertThrows(
        IllegalArgumentException.class,
        () -> RowSelection.of("INSERT INTO task_entity (id) VALUES (:id)"));
  }
}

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

import org.junit.jupiter.api.Test;

class RelationshipMutationSqlTest {
  @Test
  void aHintedDeleteKeepsItsIndexForTheSnapshotRead() {
    final RelationshipMutationSql.Selection selection =
        RelationshipMutationSql.deletion(
            "DELETE /*+ INDEX(entity_relationship PRIMARY) */ FROM entity_relationship "
                + "WHERE fromId IN (<ids>) AND deleted = FALSE");

    assertEquals("/*+ INDEX(entity_relationship PRIMARY) */ ", selection.hint());
    assertEquals(
        "FROM entity_relationship WHERE fromId IN (<ids>) AND deleted = FALSE", selection.clause());
  }

  @Test
  void anUnhintedDeleteReadsWithoutAHint() {
    final RelationshipMutationSql.Selection selection =
        RelationshipMutationSql.deletion(
            "DELETE FROM entity_relationship WHERE toId = :toId AND relation = :relation");

    assertEquals("", selection.hint());
    assertEquals(
        "FROM entity_relationship WHERE toId = :toId AND relation = :relation", selection.clause());
  }
}

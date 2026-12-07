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

package org.openmetadata.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.RestUtil.PatchResponse;

class TableSearchBatchTest {
  @AfterEach
  void clearAnyDanglingScope() {
    SearchRepository.clearSearchWriteDeferred();
  }

  @Test
  void test_defersPatchedTableSearchWritesAndRunsNonTableWritesInline() {
    final Table table =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("svc.db.s1.orders");
    final AtomicBoolean tableInlineWriteRan = new AtomicBoolean(false);
    final AtomicBoolean nonTableWriteRan = new AtomicBoolean(false);

    final TableSearchBatch batch = TableSearchBatch.open();
    assertTrue(SearchRepository.isSearchWriteDeferralActive());

    batch.patch(
        table,
        () -> {
          SearchRepository.deferOrRunSearchWrite(
              () -> tableInlineWriteRan.set(true),
              SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
              table.getId().toString(),
              table.getFullyQualifiedName(),
              Entity.TABLE);
          SearchRepository.deferOrRunSearchWrite(
              () -> nonTableWriteRan.set(true),
              "propagateSomething",
              table.getId().toString(),
              table.getFullyQualifiedName(),
              Entity.DATABASE_SCHEMA);
          return new PatchResponse<>(Response.Status.OK, table, EventType.ENTITY_UPDATED);
        });

    assertFalse(tableInlineWriteRan.get());
    assertFalse(nonTableWriteRan.get());

    final List<Table> toBulkIndex = batch.close();

    assertFalse(SearchRepository.isSearchWriteDeferralActive());
    assertEquals(List.of(table), toBulkIndex);
    assertFalse(tableInlineWriteRan.get());
    assertTrue(nonTableWriteRan.get());
  }

  @Test
  void test_discardsCapturedWritesWhenPatchThrows() {
    final Table table =
        new Table().withId(UUID.randomUUID()).withFullyQualifiedName("svc.db.s1.failing");
    final TableSearchBatch batch = TableSearchBatch.open();

    assertThrows(
        IllegalStateException.class,
        () ->
            batch.patch(
                table,
                () -> {
                  SearchRepository.deferOrRunSearchWrite(
                      () -> {},
                      SearchRepository.UPDATE_ENTITY_INDEX_OPERATION,
                      table.getId().toString(),
                      table.getFullyQualifiedName(),
                      Entity.TABLE);
                  throw new IllegalStateException("patch failed");
                }));

    assertTrue(batch.close().isEmpty());
    assertFalse(SearchRepository.isSearchWriteDeferralActive());
  }
}

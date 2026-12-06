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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.search.SearchRepository.UPDATE_ENTITY_INDEX_OPERATION;

import jakarta.ws.rs.core.Response.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.util.RestUtil.PatchResponse;

class TableSearchBatchTest {
  private final List<String> writesRun = new ArrayList<>();

  @AfterEach
  void closeScope() {
    SearchRepository.clearSearchWriteDeferred();
  }

  @Test
  void patchedTablesAreReturnedForBulkIndexingAndOtherWritesRun() {
    Table orders = table("orders");
    Table items = table("items");
    TableSearchBatch batch = TableSearchBatch.open();

    batch.patch(orders, () -> patchWriting(orders, "domain cascade"));
    batch.patch(items, () -> patchWriting(items));
    writeDocumentOf(table("not patched here"));

    assertTrue(writesRun.isEmpty(), "no search write runs before the batch closes");
    List<Table> toIndex = batch.close();

    assertEquals(List.of(orders, items), toIndex);
    assertEquals(List.of("domain cascade", "document of not patched here"), writesRun);
    assertFalse(SearchRepository.isSearchWriteDeferralActive());
  }

  @Test
  void aPatchThatFailsKeepsNoneOfItsSearchWrites() {
    Table orders = table("orders");
    Table items = table("items");
    TableSearchBatch batch = TableSearchBatch.open();
    batch.patch(items, () -> patchWriting(items, "kept"));

    IllegalStateException failure =
        assertThrows(
            IllegalStateException.class,
            () ->
                batch.patch(
                    orders,
                    () -> {
                      patchWriting(orders, "rolled back");
                      throw new IllegalStateException("conflict");
                    }));

    assertEquals("conflict", failure.getMessage());
    assertEquals(List.of(items), batch.close());
    assertEquals(List.of("kept"), writesRun);
  }

  @Test
  void insideAnotherOwnersScopeTheOwnerRunsEveryWrite() {
    Table orders = table("orders");
    assertTrue(SearchRepository.beginSearchWriteDeferral());
    TableSearchBatch batch = TableSearchBatch.open();

    batch.patch(orders, () -> patchWriting(orders));

    assertTrue(batch.close().isEmpty());
    SearchRepository.drainSearchWriteDeferred().forEach(SearchRepository.DeferredSearchWrite::run);
    assertEquals(List.of("document of orders"), writesRun);
  }

  @Test
  void aHeldPatchMakesNoSearchWriteAndIsNotIndexed() {
    Table orders = table("orders");
    TableSearchBatch batch = TableSearchBatch.open();
    PatchResponse<Table> held =
        new PatchResponse<>(Status.ACCEPTED, orders, EventType.ENTITY_NO_CHANGE, UUID.randomUUID());

    assertSame(held, batch.patch(orders, () -> held));

    assertTrue(batch.close().isEmpty());
  }

  // What a stored table PATCH does in search: its document rewrite, plus any cascade writes.
  private PatchResponse<Table> patchWriting(Table table, String... cascades) {
    writeDocumentOf(table);
    for (String cascade : cascades) {
      SearchRepository.deferOrRunSearchWrite(
          () -> writesRun.add(cascade), "cascade", null, null, null);
    }
    return new PatchResponse<>(Status.OK, table, EventType.ENTITY_UPDATED);
  }

  private void writeDocumentOf(Table table) {
    SearchRepository.deferOrRunSearchWrite(
        () -> writesRun.add("document of " + table.getName()),
        UPDATE_ENTITY_INDEX_OPERATION,
        table.getId().toString(),
        table.getFullyQualifiedName(),
        Entity.TABLE);
  }

  private static Table table(String name) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("svc.db.sch." + name);
  }
}

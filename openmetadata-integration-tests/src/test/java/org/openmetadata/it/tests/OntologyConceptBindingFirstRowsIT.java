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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;

/**
 * The first rows of many tables, read in one call, are the first rows of each table read on its
 * own: the cap counts the rows of one table, never of all of them.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyConceptBindingFirstRowsIT extends BaseOntologyApprovalIT {
  private static final int CAP = 101;
  private static final List<Integer> TABLE_SIZES = List.of(150, 5, 101, 102);
  private static final List<String> ROLES = List.of("identity", "contributing", "");

  @Test
  void theFirstRowsOfSeveralTablesAreTheFirstRowsOfEachTableOnItsOwn() {
    final OntologyConceptBindingDAO dao = Entity.getCollectionDAO().ontologyConceptBindingDAO();
    final OntologyConceptBindingStore store =
        new OntologyConceptBindingStore(Entity.getCollectionDAO(), type -> "table_entity");
    final Map<UUID, List<UUID>> written = new LinkedHashMap<>();
    TABLE_SIZES.forEach(size -> written.put(UUID.randomUUID(), new ArrayList<>()));
    try {
      writeRows(dao, written);
      final List<UUID> tables = List.copyOf(written.keySet());

      assertEachTableReadsAsItDoesOnItsOwn(dao, grouped(store.firstForAssets(tables, CAP)), tables);

      final Map<UUID, List<BindingRow>> acrossTwoChunks =
          grouped(store.firstForAssets(idsSplitOverTwoChunks(tables), CAP));
      assertEachTableReadsAsItDoesOnItsOwn(dao, acrossTwoChunks, tables);
      assertEquals(
          List.of(CAP, 5, CAP, CAP),
          tables.stream().map(t -> acrossTwoChunks.get(t).size()).toList());
    } finally {
      written.forEach((table, concepts) -> concepts.forEach(concept -> dao.delete(concept, table)));
    }
  }

  private static void writeRows(
      final OntologyConceptBindingDAO dao, final Map<UUID, List<UUID>> written) {
    final List<UUID> tables = List.copyOf(written.keySet());
    for (int table = 0; table < tables.size(); table++) {
      for (int row = 0; row < TABLE_SIZES.get(table); row++) {
        final UUID concept = UUID.randomUUID();
        final String role = ROLES.get(row % ROLES.size());
        dao.upsert(
            new StoredBinding(
                concept.toString(),
                tables.get(table).toString(),
                "table",
                "firstRows" + row,
                "[]",
                role.isEmpty() ? null : role,
                null,
                null));
        written.get(tables.get(table)).add(concept);
      }
    }
  }

  /** Ids of the four tables, with enough others between them that a chunk ends between the two pairs. */
  private static List<UUID> idsSplitOverTwoChunks(final List<UUID> tables) {
    final List<UUID> ids = new ArrayList<>(List.of(tables.get(0), tables.get(2)));
    IntStream.range(0, EntityDAO.MAX_IN_LIST_CHUNK_SIZE - 2)
        .forEach(i -> ids.add(UUID.randomUUID()));
    ids.add(tables.get(1));
    ids.add(tables.get(3));
    return ids;
  }

  private static void assertEachTableReadsAsItDoesOnItsOwn(
      final OntologyConceptBindingDAO dao,
      final Map<UUID, List<BindingRow>> together,
      final List<UUID> tables) {
    for (final UUID table : tables) {
      final List<BindingRow> alone = dao.listForAssetAfter(table, "", CAP);
      assertEquals(alone, together.get(table), "table " + table);
    }
  }

  private static Map<UUID, List<BindingRow>> grouped(final List<BindingRow> rows) {
    return rows.stream()
        .collect(
            Collectors.groupingBy(BindingRow::assetId, LinkedHashMap::new, Collectors.toList()));
  }
}

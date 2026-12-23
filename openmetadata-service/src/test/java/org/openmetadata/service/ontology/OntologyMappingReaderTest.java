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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ClientErrorException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.LiveAsset;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyMappingReader.Bindings;
import org.openmetadata.service.ontology.OntologyMappingReader.SearchStart.IdentityTable;
import org.openmetadata.service.ontology.OntologyMappingReader.SearchStart.OnlyTable;
import org.openmetadata.service.ontology.OntologyMappingReader.Tables;

/**
 * The binding rows a statement is built from, and the binding revisions that a plan reports for
 * them.
 */
class OntologyMappingReaderTest {
  private static final UUID CUSTOMER = UUID.fromString("00000000-0000-0000-0000-00000000000c");
  private static final URI CUSTOMER_IRI = URI.create("https://example.org/shop#Customer");
  private final OntologyConceptBindingStore store = mock(OntologyConceptBindingStore.class);
  private final OntologyMappingReader reader = new OntologyMappingReader(store, null);

  @Test
  void aPlanReportsTheRevisionItsRowsWereReadUnder() {
    final BindingRow customers = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow addresses = row(2, OntologyBindingRole.CONTRIBUTING);
    when(store.revisions(anyCollection())).thenReturn(Map.of(CUSTOMER, 4L));
    when(store.identityRows(anyCollection())).thenReturn(List.of(customers));
    when(store.contributingRows(CUSTOMER, 33)).thenReturn(List.of(addresses));

    final Bindings read = reader.bindings(List.of(CUSTOMER), List.of(CUSTOMER));

    assertEquals(Map.of(CUSTOMER, 4L), read.revisions());
    assertEquals(Map.of(CUSTOMER, customers), read.identity());
    assertEquals(Map.of(CUSTOMER, List.of(addresses)), read.contributing());
    assertEquals(List.of(customers, addresses), read.rows());
  }

  @Test
  void aBindingWriteThatLandsWhileTheRowsAreReadMakesTheReaderReadThemAgain() {
    final BindingRow before = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow after = row(2, OntologyBindingRole.IDENTITY);
    when(store.revisions(anyCollection()))
        .thenReturn(Map.of(CUSTOMER, 4L), Map.of(CUSTOMER, 5L), Map.of(CUSTOMER, 5L));
    when(store.identityRows(anyCollection())).thenReturn(List.of(before), List.of(after));

    final Bindings read = reader.bindings(List.of(CUSTOMER), List.of());

    assertEquals(Map.of(CUSTOMER, 5L), read.revisions());
    assertEquals(Map.of(CUSTOMER, after), read.identity());
  }

  @Test
  void bindingsThatChangeOnEveryReadGiveNoStatement() {
    when(store.revisions(anyCollection()))
        .thenReturn(
            Map.of(CUSTOMER, 1L),
            Map.of(CUSTOMER, 2L),
            Map.of(CUSTOMER, 3L),
            Map.of(CUSTOMER, 4L),
            Map.of(CUSTOMER, 5L),
            Map.of(CUSTOMER, 6L));
    when(store.identityRows(anyCollection())).thenReturn(List.of());

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class, () -> reader.bindings(List.of(CUSTOMER), List.of()));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "The table bindings changed while the statement was built. Ask again",
        refused.getMessage());
  }

  @Test
  void aClassThatBindsMoreContributingTablesThanAStatementReadsGivesNoStatement() {
    final List<BindingRow> rows =
        IntStream.rangeClosed(1, 33)
            .mapToObj(table -> row(table, OntologyBindingRole.CONTRIBUTING))
            .toList();
    final Tables tables =
        new Tables(Set.copyOf(rows.stream().map(BindingRow::assetId).toList()), Map.of());

    final ClientErrorException refused =
        assertThrows(
            ClientErrorException.class,
            () -> OntologyMappingReader.contributing(CUSTOMER_IRI, rows, tables));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Class https://example.org/shop#Customer binds more than 32 contributing tables",
        refused.getMessage());
    assertEquals(
        rows.subList(0, 32),
        OntologyMappingReader.contributing(CUSTOMER_IRI, rows.subList(0, 32), tables));
  }

  @Test
  void aContributingTableThatNoLongerExistsIsLeftOut() {
    final BindingRow kept = row(1, OntologyBindingRole.CONTRIBUTING);
    final BindingRow gone = row(2, OntologyBindingRole.CONTRIBUTING);

    assertEquals(
        List.of(kept),
        OntologyMappingReader.contributing(
            CUSTOMER_IRI, List.of(kept, gone), new Tables(Set.of(kept.assetId()), Map.of())));
  }

  @Test
  void aClassThatBindsNoTableHasNoTableToStartItsSearchFrom() {
    bound();

    assertEquals(new OnlyTable(List.of()), reader.searchStart(CUSTOMER, CUSTOMER_IRI));
  }

  @Test
  void aClassWithOneTableBindingStartsItsSearchFromThatTableWhateverItsRole() {
    final BindingRow withoutRole = row(1, null);
    final BindingRow contributing = row(2, OntologyBindingRole.CONTRIBUTING);
    final BindingRow identity = row(3, OntologyBindingRole.IDENTITY);

    bound(withoutRole);
    assertEquals(new OnlyTable(List.of(withoutRole)), reader.searchStart(CUSTOMER, CUSTOMER_IRI));
    bound(contributing);
    assertEquals(new OnlyTable(List.of(contributing)), reader.searchStart(CUSTOMER, CUSTOMER_IRI));
    bound(identity);
    assertEquals(new OnlyTable(List.of(identity)), reader.searchStart(CUSTOMER, CUSTOMER_IRI));
  }

  @Test
  void aBindingWhoseTableNoLongerExistsIsNoTableBindingOfItsClass() {
    final BindingRow gone = row(1, null);
    final BindingRow kept = row(2, null);
    bound(gone, kept);
    deleted(gone);

    assertEquals(new OnlyTable(List.of(kept)), reader.searchStart(CUSTOMER, CUSTOMER_IRI));
  }

  @Test
  void aClassWithSeveralTableBindingsStartsItsSearchFromItsIdentityTable() {
    final BindingRow identity = row(3, OntologyBindingRole.IDENTITY);
    bound(row(1, null), row(2, OntologyBindingRole.CONTRIBUTING), identity);

    assertEquals(new IdentityTable(identity), reader.searchStart(CUSTOMER, CUSTOMER_IRI));
  }

  @Test
  void aClassWithSeveralTableBindingsAndNoIdentityTableGivesNoSearchStatement() {
    bound(row(1, null), row(2, OntologyBindingRole.CONTRIBUTING));

    assertAsksForTheIdentityTable();
  }

  @Test
  void anIdentityBindingWhoseTableNoLongerExistsIsNoIdentityTableOfItsClass() {
    final BindingRow identity = row(3, OntologyBindingRole.IDENTITY);
    bound(row(1, null), row(2, OntologyBindingRole.CONTRIBUTING), identity);
    deleted(identity);

    assertAsksForTheIdentityTable();
  }

  private void assertAsksForTheIdentityTable() {
    final ClientErrorException refused =
        assertThrows(ClientErrorException.class, () -> reader.searchStart(CUSTOMER, CUSTOMER_IRI));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Class https://example.org/shop#Customer binds several tables and none is its identity"
            + " table. Pick its identity table",
        refused.getMessage());
  }

  /** Makes these rows the table bindings of the class, each over a table that exists. */
  private void bound(final BindingRow... rows) {
    when(store.firstTables(List.of(CUSTOMER), 100)).thenReturn(List.of(rows));
    when(store.identityRows(anyCollection()))
        .thenReturn(
            Stream.of(rows).filter(row -> row.role() == OntologyBindingRole.IDENTITY).toList());
    deleted();
  }

  /** Makes the store answer that every table exists except the tables of these rows. */
  private void deleted(final BindingRow... gone) {
    final Set<UUID> missing = Stream.of(gone).map(BindingRow::assetId).collect(Collectors.toSet());
    when(store.liveAssets(anyList()))
        .thenAnswer(
            call ->
                call.<List<BindingRow>>getArgument(0).stream()
                    .filter(row -> !missing.contains(row.assetId()))
                    .collect(
                        Collectors.toMap(
                            BindingRow::assetId, row -> new LiveAsset(row.assetId(), "Postgres"))));
  }

  private static BindingRow row(final int table, final OntologyBindingRole role) {
    return new BindingRow(
        CUSTOMER,
        new UUID(0, table),
        OntologyBindingAssetType.TABLE,
        "hash" + table,
        List.of(),
        role,
        List.of(List.of("id")),
        null);
  }
}

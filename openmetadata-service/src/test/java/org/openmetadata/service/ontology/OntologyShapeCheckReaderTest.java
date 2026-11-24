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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ClientErrorException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyBindingAccess.TableViews;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Asked;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Read;

/**
 * What an answer is read from: the binding revision its rows were read under, the shapes that
 * target the class, and the classes that get no answer because one read cannot hold all of theirs.
 */
class OntologyShapeCheckReaderTest {
  private static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private static final UUID ONTOLOGY = UUID.fromString("00000000-0000-0000-0000-0000000000f0");
  private static final URI ORDER_IRI = URI.create("https://example.org/shop#Order");
  private static final URI PRODUCT_IRI = URI.create("https://example.org/shop#Product");
  private static final Asked DRAFT_ORDER =
      new Asked(ORDER, ORDER_IRI, ONTOLOGY, new OntologyVersion.Draft(7L));

  private final OntologyConceptBindingStore store = mock(OntologyConceptBindingStore.class);
  private final OntologyBindingAccess catalog = mock(OntologyBindingAccess.class);
  private final OntologyShapeCheckReader reader = new OntologyShapeCheckReader(store, catalog);

  /** Every table that is asked for exists, and the caller may view it. */
  @BeforeEach
  void everyTableExists() {
    when(catalog.tableViews(any(), anyCollection()))
        .thenAnswer(
            call -> {
              final Map<UUID, Table> live =
                  call.<Collection<UUID>>getArgument(1).stream()
                      .distinct()
                      .collect(Collectors.toMap(id -> id, id -> new Table().withId(id)));
              return new TableViews(live, live.keySet());
            });
  }

  @Test
  void anAnswerNamesTheRevisionItsRowsWereReadUnder() {
    final BindingRow orders = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow items = row(2, OntologyBindingRole.CONTRIBUTING);
    when(store.revisions(anyCollection())).thenReturn(Map.of(ORDER, 4L));
    when(store.identityFirstTables(List.of(ORDER), 101)).thenReturn(List.of(orders, items));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(Map.of(ORDER, 4L), read.facts().revisions());
    assertEquals(List.of(orders, items), rows(read));
    assertEquals(Set.of(), read.hidden());
  }

  @Test
  void aBindingWriteThatLandsWhileTheRowsAreReadMakesTheReaderReadThemAgain() {
    final BindingRow before = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow after = row(2, OntologyBindingRole.IDENTITY);
    when(store.revisions(anyCollection()))
        .thenReturn(Map.of(ORDER, 4L), Map.of(ORDER, 5L), Map.of(ORDER, 5L));
    when(store.identityFirstTables(List.of(ORDER), 101))
        .thenReturn(List.of(before), List.of(after));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(Map.of(ORDER, 5L), read.facts().revisions());
    assertEquals(List.of(after), rows(read));
  }

  @Test
  void bindingsThatChangeOnEveryReadGiveNoAnswer() {
    when(store.revisions(anyCollection()))
        .thenReturn(
            Map.of(ORDER, 1L),
            Map.of(ORDER, 2L),
            Map.of(ORDER, 3L),
            Map.of(ORDER, 4L),
            Map.of(ORDER, 5L),
            Map.of(ORDER, 6L));

    assertRefused(
        "The table bindings changed while the answer was built. Ask again",
        () -> reader.read(null, DRAFT_ORDER));
  }

  @Test
  void aClassThatBindsMoreTablesThanAnAnswerReadsGivesNoAnswer() {
    final List<BindingRow> rows = new ArrayList<>();
    rows.add(row(1, OntologyBindingRole.IDENTITY));
    IntStream.rangeClosed(2, 101)
        .forEach(table -> rows.add(row(table, OntologyBindingRole.CONTRIBUTING)));
    when(store.identityFirstTables(List.of(ORDER), 101)).thenReturn(rows, rows.subList(0, 100));

    assertRefused(
        "Class https://example.org/shop#Order binds more than 100 tables",
        () -> reader.read(null, DRAFT_ORDER));
    assertEquals(rows.subList(0, 100), rows(reader.read(null, DRAFT_ORDER)));
  }

  @Test
  void aDraftClassThatMoreShapesNameThanOneStatementReadsGivesNoAnswer() {
    final List<OntologyShape> naming =
        IntStream.rangeClosed(1, 1001)
            .mapToObj(shape -> shape(shape, "s" + shape, PRODUCT_IRI))
            .toList();
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, 1001))
        .thenReturn(naming, naming.subList(0, 1000));

    assertRefused(
        "More than 1000 shapes name class https://example.org/shop#Order",
        () -> reader.read(null, DRAFT_ORDER));
    assertEquals(List.of(), reader.read(null, DRAFT_ORDER).shapes());
  }

  @Test
  void theShapesOfAnAnswerAreTheOnesThatTargetTheClassInNameOrder() {
    final OntologyShape second = shape(1, "b", ORDER_IRI);
    final OntologyShape first = shape(2, "a", ORDER_IRI);
    final OntologyShape namesItInAConstraint = shape(3, "c", PRODUCT_IRI);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, 1001))
        .thenReturn(List.of(second, namesItInAConstraint, first));

    assertEquals(List.of(first, second), reader.read(null, DRAFT_ORDER).shapes());
  }

  private static void assertRefused(final String message, final Runnable read) {
    final ClientErrorException refused = assertThrows(ClientErrorException.class, read::run);

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(message, refused.getMessage());
  }

  /** The binding rows of the tables of the class that an answer was read from, in its order. */
  private static List<BindingRow> rows(final Read read) {
    return read.facts().subject().tables().stream().map(MappedTable::row).toList();
  }

  private static BindingRow row(final int table, final OntologyBindingRole role) {
    return new BindingRow(
        ORDER,
        new UUID(0, table),
        OntologyBindingAssetType.TABLE,
        "hash" + table,
        List.of(),
        role,
        List.of(List.of("id")),
        null);
  }

  private static OntologyShape shape(final int id, final String name, final URI target) {
    return new OntologyShape().withId(new UUID(1, id)).withName(name).withTargetConcept(target);
  }
}

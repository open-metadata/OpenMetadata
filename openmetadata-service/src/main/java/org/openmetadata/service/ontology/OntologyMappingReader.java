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

import static org.openmetadata.service.ontology.OntologyRecordMapping.conflict;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyMappingReader.SearchStart.IdentityTable;
import org.openmetadata.service.ontology.OntologyMappingReader.SearchStart.OnlyTable;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyRelationPath.End;
import org.openmetadata.service.ontology.OntologyRelationPath.Ends;
import org.openmetadata.service.ontology.OntologyRelationPath.Held;
import org.openmetadata.service.ontology.OntologyRelationPath.StoredJoin;
import org.openmetadata.service.security.AuthorizationException;

/**
 * Reads what a statement needs from the table bindings of its classes: the binding rows with the
 * revisions they belong to, and the tables those rows name. It decides which table a statement
 * starts from, and that never depends on who asks
 * (ADR:2026-11-22-record-statements-start-from-the-identity-table).
 */
final class OntologyMappingReader {
  /** A statement reads at most this many contributing tables of one class. */
  static final int MAX_CONTRIBUTING_TABLES = 32;

  private static final int BINDING_READ_ATTEMPTS = 3;
  private static final int SEVERAL_TABLES = 2;
  private final OntologyConceptBindingStore store;
  private final OntologyBindingAccess catalog;

  OntologyMappingReader(
      final OntologyConceptBindingStore store, final OntologyBindingAccess catalog) {
    this.store = store;
    this.catalog = catalog;
  }

  /**
   * The binding rows of the classes of one statement, with the binding revision of each class.
   *
   * @param identity the identity table row of each class that has one
   * @param contributing the first contributing table rows of each class that was asked for them
   */
  record Bindings(
      Map<UUID, Long> revisions,
      Map<UUID, BindingRow> identity,
      Map<UUID, List<BindingRow>> contributing) {
    List<BindingRow> rows() {
      return Stream.concat(
              identity.values().stream(), contributing.values().stream().flatMap(List::stream))
          .toList();
    }
  }

  /**
   * The tables that binding rows name.
   *
   * @param live the ids of the tables that exist
   * @param viewable the tables the reader may view, with their columns
   */
  record Tables(Set<UUID> live, Map<UUID, EntityInterface<?>> viewable) {
    boolean holds(final BindingRow row) {
      return live.contains(row.assetId());
    }

    boolean shows(final BindingRow row) {
      return viewable.containsKey(row.assetId());
    }

    MappedTable mapped(final BindingRow row) {
      return new MappedTable((Table) viewable.get(row.assetId()), row);
    }
  }

  /** The table that the search-around statement of a class starts from. */
  sealed interface SearchStart {
    /**
     * The class binds at most one table, and the statement starts from that table whatever the
     * role of its binding.
     *
     * @param rows the one table row of the class whose table exists, or no row
     */
    record OnlyTable(List<BindingRow> rows) implements SearchStart {}

    /** The class binds several tables, and the statement starts from its identity table. */
    record IdentityTable(BindingRow row) implements SearchStart {}
  }

  /**
   * Reads the binding rows between two reads of the binding revisions. A binding write commits its
   * rows and its revision in one transaction, so two equal revision reads mean that no write
   * landed between them, and the rows are the ones those revisions describe.
   *
   * @param withContributing the classes whose contributing table rows the statement reads
   */
  Bindings bindings(final Collection<UUID> classes, final Collection<UUID> withContributing) {
    return between(
        classes,
        "The table bindings changed while the statement was built. Ask again",
        revisions ->
            new Bindings(revisions, identityRows(classes), contributingRows(withContributing)));
  }

  /**
   * Runs {@code read} between two reads of the binding revisions of {@code classes} and returns
   * its result when the two reads agree. After {@value #BINDING_READ_ATTEMPTS} attempts that never
   * agree, it is a 409 with {@code refusal}.
   *
   * @param read takes the first revision read
   */
  <T> T between(
      final Collection<UUID> classes,
      final String refusal,
      final Function<Map<UUID, Long>, T> read) {
    for (int attempt = 0; attempt < BINDING_READ_ATTEMPTS; attempt++) {
      final Map<UUID, Long> revisions = store.revisions(classes);
      final T result = read.apply(revisions);
      if (revisions.equals(store.revisions(classes))) {
        return result;
      }
    }
    throw conflict(refusal);
  }

  /**
   * Finds the table that the search-around statement of a class starts from. A class with one
   * table binding starts from that table, as it did before a binding had a role. A class with
   * several table bindings starts from its identity table. Without one it gets no statement,
   * because the server never picks one of several tables for a reader.
   *
   * <p>A binding whose table no longer exists is no table binding here, as the list of the
   * bindings of a class leaves it out. That holds for the identity binding too. The rule reads
   * the first table bindings of the class, up to
   * {@link OntologyConceptQueryService#TABLE_BINDINGS_READ}.
   */
  SearchStart searchStart(final UUID type, final URI iri) {
    final List<UUID> classes = List.of(type);
    final List<BindingRow> tables =
        held(store.firstTables(classes, OntologyConceptQueryService.TABLE_BINDINGS_READ));
    return tables.size() < SEVERAL_TABLES
        ? new OnlyTable(tables)
        : new IdentityTable(identityAmongSeveral(iri, held(store.identityRows(classes))));
  }

  /** The rows whose table exists. */
  private List<BindingRow> held(final List<BindingRow> rows) {
    final Set<UUID> live = store.liveAssets(rows).keySet();
    return rows.stream().filter(row -> live.contains(row.assetId())).toList();
  }

  private static BindingRow identityAmongSeveral(final URI type, final List<BindingRow> identity) {
    if (identity.isEmpty()) {
      throw conflict(
          "Class %s binds several tables and none is its identity table. Pick its identity table",
          type);
    }
    return identity.getFirst();
  }

  private Map<UUID, BindingRow> identityRows(final Collection<UUID> classes) {
    return store.identityRows(classes).stream()
        .collect(Collectors.toMap(BindingRow::conceptId, Function.identity()));
  }

  private Map<UUID, List<BindingRow>> contributingRows(final Collection<UUID> classes) {
    return classes.stream()
        .collect(
            Collectors.toMap(
                Function.identity(),
                id -> store.contributingRows(id, MAX_CONTRIBUTING_TABLES + 1)));
  }

  /** The tables of {@code rows}: which exist, and which of those the reader may view. */
  Tables tables(final Access access, final Collection<BindingRow> rows) {
    final Set<UUID> live = store.liveAssets(List.copyOf(rows)).keySet();
    return new Tables(live, catalog.viewable(access, Entity.TABLE, live));
  }

  /**
   * The identity table of a class. A class without one gives no statement. A class whose identity
   * table the reader may not view is refused without naming the table, so a statement never
   * starts from another table because of who asks.
   *
   * @param row the identity table row of the class, or null when it has none
   */
  static MappedTable identity(final URI type, final BindingRow row, final Tables tables) {
    if (row == null || !tables.holds(row)) {
      throw conflict("Class %s has no identity table", type);
    }
    if (!tables.shows(row)) {
      throw new AuthorizationException(
          String.format("The identity table of class %s is not visible to you", type));
    }
    return tables.mapped(row);
  }

  /** The contributing table rows of a class whose tables exist, in asset id order. */
  static List<BindingRow> contributing(
      final URI type, final List<BindingRow> rows, final Tables tables) {
    if (rows.size() > MAX_CONTRIBUTING_TABLES) {
      throw conflict(
          "Class %s binds more than %d contributing tables", type, MAX_CONTRIBUTING_TABLES);
    }
    return rows.stream().filter(tables::holds).toList();
  }

  /**
   * The confirmed join of a relation from the tables of its subject class onto the identity table
   * of its object class. Both classes have an identity table. When a contributing table holds the
   * join, a reader who may not view that table is refused without it being named.
   */
  static Held join(final Ends ends, final Bindings bindings, final Tables tables) {
    final End subject = ends.subject();
    final List<BindingRow> holders =
        new ArrayList<>(List.of(bindings.identity().get(subject.id())));
    holders.addAll(contributing(subject.iri(), bindings.contributing().get(subject.id()), tables));
    final StoredJoin stored =
        OntologyRelationPath.choose(
            ends, holders, bindings.identity().get(ends.object().id()).assetId());
    if (stored.isLink() && !tables.shows(stored.holder())) {
      throw new AuthorizationException(
          String.format(
              "The table that links class %s to class %s for relation %s is not visible to you",
              subject.iri(), ends.object().iri(), ends.relation()));
    }
    return new Held(stored.join(), stored.isLink() ? tables.mapped(stored.holder()) : null);
  }
}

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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.ontology.OntologySettled.of;
import static org.openmetadata.service.ontology.OntologySettled.refused;
import static org.openmetadata.service.ontology.OntologySettled.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyCheckProbe.Reach;
import org.openmetadata.service.ontology.OntologyCheckProbe.ReadTable;
import org.openmetadata.service.ontology.OntologyPartOutcome.Check;
import org.openmetadata.service.ontology.OntologyPartOutcome.TableCheck;
import org.openmetadata.service.ontology.OntologyPartOutcome.Test;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Place;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Subject;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedRowFilter;

/**
 * What every rule of the shape check compile asks of a mapping before it answers: each is a value,
 * or the reason the mapping gives no exact test. A binding is read as it is stored, and the table
 * it names may have changed since, so a column that left or a filter that no longer parses is an
 * answer here and never an error.
 */
final class OntologyCheckGates {
  private OntologyCheckGates() {}

  /**
   * The records of a class: its identity table as a statement reads it.
   *
   * @param simple true when every row of the table is one record and every record is one row
   */
  record Records(ReadTable identity, boolean simple) {}

  /**
   * How a statement gets from the records of a class to the table that holds a property.
   *
   * @param holder the contributing table, or null when the identity table holds the property
   */
  record Route(ReadTable identity, ReadTable holder, List<JoinPair> keyPairs) {}

  static boolean isRelation(final OntologyProperty property) {
    return property.getKind() == OntologyPropertyKind.OBJECT;
  }

  static OntologySettled<Records> records(final Subject subject) {
    return subject
        .identity()
        .map(
            identity ->
                readTable(identity)
                    .map(read -> new Records(read, OntologyDeclaredKeys.isSimple(identity))))
        .orElseGet(() -> refused(OntologyShapeCheckReason.NO_IDENTITY_TABLE));
  }

  /** The table, when its subject key still resolves and its row filter still parses. */
  static OntologySettled<ReadTable> readTable(final MappedTable table) {
    final List<List<String>> key = table.keyPaths();
    if (key.isEmpty() || !key.stream().allMatch(table::holds)) {
      return refused(OntologyShapeCheckReason.COLUMN_MISSING);
    }
    return filter(table).map(filter -> new ReadTable(table, filter.orElse(null)));
  }

  private static OntologySettled<Optional<TypedRowFilter>> filter(final MappedTable table) {
    final OntologyRowFilter stored = table.row().rowFilter();
    if (stored == null) {
      return of(Optional.empty());
    }
    if (!table.holds(stored.getColumn())) {
      return refused(OntologyShapeCheckReason.COLUMN_MISSING);
    }
    try {
      return of(Optional.of(OntologyTableBindingChecks.typedRowFilter(table.table(), stored)));
    } catch (final BadRequestException unparsed) {
      // The filter parsed when it was saved, and the column has another data type now.
      return refused(OntologyShapeCheckReason.VALUE_DOES_NOT_FIT_COLUMN);
    }
  }

  /** The column a data property is bound to at a place. */
  static OntologySettled<Column> column(final Place place) {
    final Column column =
        OntologyBindingRules.resolveColumn(place.holder().table(), place.binding().getColumnPath());
    return column == null ? refused(OntologyShapeCheckReason.COLUMN_MISSING) : of(column);
  }

  /**
   * The columns whose values are the values of the property at a place: the bound column of a
   * data property, and the columns of the confirmed join of a relation.
   */
  static OntologySettled<List<List<String>>> values(
      final OntologyProperty property, final Place place) {
    if (!isRelation(property)) {
      return held(place.holder(), List.of(place.binding().getColumnPath()));
    }
    return join(place)
        .then(
            join ->
                held(
                    place.holder(),
                    join.getOn().stream().map(OntologyJoinColumnPair::getChild).toList()));
  }

  /** The join of a relation at a place, when a person has confirmed it. */
  static OntologySettled<OntologyColumnJoin> join(final Place place) {
    final OntologyColumnJoin join = place.binding().getJoin();
    if (join == null || nullOrEmpty(join.getOn())) {
      return refused(OntologyShapeCheckReason.NO_JOIN);
    }
    return when(
        join.getStatus() == OntologyJoinStatus.CONFIRMED,
        join,
        OntologyShapeCheckReason.JOIN_NOT_CONFIRMED);
  }

  static OntologySettled<List<List<String>>> held(
      final MappedTable table, final List<List<String>> paths) {
    return when(
        paths.stream().allMatch(table::holds), paths, OntologyShapeCheckReason.COLUMN_MISSING);
  }

  /** The way from the records to the table of a place, which is no way at all on its own table. */
  static OntologySettled<Route> route(final Records records, final Place place) {
    final ReadTable identity = records.identity();
    if (place.onIdentity()) {
      return of(new Route(identity, null, List.of()));
    }
    return joined(identity, place.holder())
        .then(
            holder ->
                keyPairs(identity.table(), holder.table())
                    .map(pairs -> new Route(identity, holder, pairs)));
  }

  /** Another table as a statement that starts from the identity table joins it. */
  static OntologySettled<ReadTable> joined(final ReadTable identity, final MappedTable other) {
    if (!identity.table().database().equals(other.database())) {
      return refused(OntologyShapeCheckReason.OTHER_DATABASE);
    }
    return readTable(other);
  }

  /** A contributing table pairs its subject key with the key of the identity table by position. */
  private static OntologySettled<List<JoinPair>> keyPairs(
      final MappedTable identity, final MappedTable holder) {
    final List<List<String>> key = identity.keyPaths();
    final List<List<String>> paired = holder.keyPaths();
    return when(
        key.size() == paired.size(),
        IntStream.range(0, Math.min(key.size(), paired.size()))
            .mapToObj(part -> new JoinPair(key.get(part), paired.get(part)))
            .toList(),
        OntologyShapeCheckReason.COLUMN_MISSING);
  }

  /** The route on an engine that statements are written for. */
  static OntologySettled<Reach> reach(final Route route) {
    return SqlEngineFamily.forServiceType(route.identity().table().serviceType())
        .map(family -> of(new Reach(family, route.identity(), route.holder(), route.keyPairs())))
        .orElseGet(() -> refused(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED));
  }

  /**
   * A statement that keeps the rows with no match on the other side of a join. ClickHouse fills
   * the columns of a missing row with the default of their type unless a setting says otherwise,
   * so a test for null finds no missing row there.
   */
  static OntologySettled<Reach> withOuterJoin(final Reach reach) {
    return when(
        reach.family() != SqlEngineFamily.CLICKHOUSE,
        reach,
        OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED);
  }

  /** One test on the table of a place, with every binding row it was built from. */
  static OntologyPartOutcome check(
      final Place place,
      final List<List<String>> columns,
      final Test test,
      final List<MappedTable> read) {
    final List<BindingRow> rows = new ArrayList<>(read.stream().map(MappedTable::row).toList());
    if (!rows.contains(place.holder().row())) {
      rows.add(place.holder().row());
    }
    return new Check(List.of(new TableCheck(place, columns, test, List.copyOf(rows))));
  }

  /** The tables a generated test reads to reach its values. */
  static List<MappedTable> read(final Reach reach) {
    return reach.joinsHolder()
        ? List.of(reach.identity().table(), reach.holder().table())
        : List.of(reach.identity().table());
  }
}

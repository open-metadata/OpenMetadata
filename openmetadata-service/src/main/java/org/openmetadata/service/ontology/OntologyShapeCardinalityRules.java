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

import static org.openmetadata.service.ontology.OntologySettled.of;
import static org.openmetadata.service.ontology.OntologySettled.refused;
import static org.openmetadata.service.ontology.OntologySettled.when;

import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.service.ontology.OntologyCheckGates.Records;
import org.openmetadata.service.ontology.OntologyCheckGates.Route;
import org.openmetadata.service.ontology.OntologyCheckProbe.FewerValues;
import org.openmetadata.service.ontology.OntologyCheckProbe.MoreValues;
import org.openmetadata.service.ontology.OntologyCheckProbe.NoRecord;
import org.openmetadata.service.ontology.OntologyCheckProbe.Reach;
import org.openmetadata.service.ontology.OntologyCheckProbe.ReadTable;
import org.openmetadata.service.ontology.OntologyPartOutcome.HeldByMapping;
import org.openmetadata.service.ontology.OntologyPartOutcome.Test;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Place;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Target;

/**
 * How the parts of a constraint that count the values of a property, or ask what a relation
 * reaches, are checked at one place: {@code minCount}, {@code maxCount} and {@code class}
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). A data property has a value on a
 * record in each row where its column is not null, and a relation where every column of its
 * confirmed join is not null. Two rows that hold the same value hold one value.
 */
final class OntologyShapeCardinalityRules {
  private OntologyShapeCardinalityRules() {}

  /**
   * The values of a property at one place, with the way to them from the records.
   *
   * @param columns the columns that hold one value together
   */
  record Values(Records records, Place place, List<List<String>> columns, Route route) {}

  static OntologySettled<Values> values(
      final Records records, final OntologyProperty property, final Place place) {
    return OntologyCheckGates.values(property, place)
        .then(
            columns ->
                OntologyCheckGates.route(records, place)
                    .map(route -> new Values(records, place, columns, route)));
  }

  /** Every record has at least {@code count} values, for a count above zero. */
  static OntologySettled<OntologyPartOutcome> atLeast(final int count, final Values values) {
    if (count == 1 && isKeyOfRecord(values)) {
      return of(new HeldByMapping());
    }
    if (count == 1 && takesNotNullTest(values)) {
      return of(notNull(values));
    }
    return OntologyCheckGates.reach(values.route())
        .then(reach -> reach.joinsHolder() ? OntologyCheckGates.withOuterJoin(reach) : of(reach))
        .map(reach -> generated(values, new FewerValues(reach, values.columns(), count)));
  }

  /** Every record has at most {@code count} values. */
  static OntologySettled<OntologyPartOutcome> atMost(final int count, final Values values) {
    if (count >= 1 && OntologyDeclaredKeys.oneRowPerKey(values.place().holder())) {
      return of(new HeldByMapping());
    }
    return OntologyCheckGates.reach(values.route())
        .map(reach -> generated(values, new MoreValues(reach, values.columns(), count)));
  }

  /** A record is a row with no null in its key, so a value made of key columns is never absent. */
  private static boolean isKeyOfRecord(final Values values) {
    return values.place().onIdentity()
        && values.records().identity().table().keyPaths().containsAll(values.columns());
  }

  private static boolean takesNotNullTest(final Values values) {
    final Place place = values.place();
    final Column column =
        OntologyBindingRules.resolveColumn(place.holder().table(), values.columns().getFirst());
    return values.columns().size() == 1
        && values.records().simple()
        && place.onIdentity()
        && OntologyBuiltinTest.NOT_NULL.takes(values.columns().getFirst(), column);
  }

  private static OntologyPartOutcome notNull(final Values values) {
    final MappedTable table = values.place().holder();
    final Test test =
        OntologyBuiltinTest.NOT_NULL.on(
            table.table(), values.columns().getFirst().getFirst(), List.of());
    return OntologyCheckGates.check(values.place(), values.columns(), test, List.of(table));
  }

  private static OntologyPartOutcome generated(
      final Values values, final OntologyCheckProbe probe) {
    return OntologyCheckGates.check(
        values.place(),
        values.columns(),
        new Test.Generated(probe),
        OntologyCheckGates.read(probe.reach()));
  }

  /**
   * Every value of a relation at one place is a record of the class the part names. The join must
   * arrive at the identity table of that class, and a row there is a record when it passes the
   * filter of that binding and has no null in its key.
   *
   * @param target the class the part names, or null when the version read has no such class
   */
  static OntologySettled<OntologyPartOutcome> reaches(final Values values, final Target target) {
    return OntologyCheckGates.join(values.place())
        .then(join -> arrival(values, join, target))
        .then(
            probe ->
                when(
                    !(target.subclassSharesTable() && probe.target().filter() != null),
                    probe,
                    OntologyShapeCheckReason.SUBCLASS_ON_JOIN_TABLE))
        .map(probe -> generated(values, probe, target.identity()));
  }

  private static OntologySettled<NoRecord> arrival(
      final Values values, final OntologyColumnJoin join, final Target target) {
    final boolean arrives =
        target != null
            && target.identity() != null
            && target.identity().row().assetId().equals(join.getTargetAssetId());
    if (!arrives) {
      return refused(OntologyShapeCheckReason.TARGET_CLASS_NOT_ON_JOIN);
    }
    final List<JoinPair> on =
        join.getOn().stream().map(pair -> new JoinPair(pair.getChild(), pair.getParent())).toList();
    return OntologyCheckGates.held(target.identity(), on.stream().map(JoinPair::joined).toList())
        .then(parents -> OntologyCheckGates.joined(values.route().identity(), target.identity()))
        .then(read -> antiJoin(values, on, read));
  }

  private static OntologySettled<NoRecord> antiJoin(
      final Values values, final List<JoinPair> on, final ReadTable target) {
    return OntologyCheckGates.reach(values.route())
        .then(OntologyCheckGates::withOuterJoin)
        .map((final Reach reach) -> new NoRecord(reach, on, target));
  }

  private static OntologyPartOutcome generated(
      final Values values, final NoRecord probe, final MappedTable target) {
    final List<MappedTable> read = new ArrayList<>(OntologyCheckGates.read(probe.reach()));
    read.add(target);
    return OntologyCheckGates.check(
        values.place(), values.columns(), new Test.Generated(probe), read);
  }
}

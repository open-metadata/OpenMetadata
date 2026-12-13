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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.ontology.OntologyRecordMapping.conflict;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedClass;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;

/**
 * How one relation joins the records of two classes: from the identity table of the start class,
 * over a link table when a contributing table holds the relation, to the identity table of the
 * related class. The class that binds the relation is its subject, and the class whose identity
 * table the stored join names is its object. A {@code forward} path starts at the subject and an
 * {@code inverse} path at the object.
 *
 * @param joins the tables after the first, in join order
 */
record OntologyRelationPath(
    OntologyProperty relation,
    OntologyStatementDirection direction,
    MappedClass start,
    MappedClass related,
    List<Joined> joins) {

  /** One table of the path after the first, with the columns that join it to the one before. */
  record Joined(MappedTable table, List<JoinPair> on) {}

  /** One class at an end of a relation. */
  record End(UUID id, URI iri) {}

  /**
   * A relation with the class that binds it and the class it reaches. A refusal names all three by
   * IRI.
   */
  record Ends(UUID relationId, URI relation, End subject, End object) {}

  /**
   * The join that a class stores for a relation.
   *
   * @param holder the binding row whose column carries the join: the identity table of the subject
   *     class, or a contributing table that links the two classes
   */
  record StoredJoin(BindingRow holder, OntologyColumnJoin join) {
    boolean isLink() {
      return holder.role() == OntologyBindingRole.CONTRIBUTING;
    }
  }

  /**
   * The join a path follows.
   *
   * @param link the contributing table that holds the join, or null when the identity table of the
   *     subject class holds it
   */
  record Held(OntologyColumnJoin join, MappedTable link) {}

  /**
   * What the rows of the subject class store for a relation onto one table.
   *
   * @see #lookup
   */
  sealed interface Lookup {
    /** A confirmed join, from the first row that holds one. */
    record Confirmed(StoredJoin stored) implements Lookup {}

    /** The rows hold a join onto the table and none of them is confirmed. */
    record Unconfirmed() implements Lookup {}

    /** The rows hold no join of the relation onto the table. */
    record Missing() implements Lookup {}
  }

  /**
   * The join onto {@code objectTable} that {@code subjectRows} store for a relation, in the order
   * of the rows: a confirmed join wins over one that is only inferred, and an inferred one over no
   * join at all.
   */
  static Lookup lookup(
      final UUID relationId, final List<BindingRow> subjectRows, final UUID objectTable) {
    final List<StoredJoin> stored =
        subjectRows.stream()
            .flatMap(
                row ->
                    listOrEmpty(row.columns()).stream()
                        .filter(column -> relationId.equals(column.getPropertyId()))
                        .filter(column -> column.getJoin() != null)
                        .filter(column -> objectTable.equals(column.getJoin().getTargetAssetId()))
                        .map(column -> new StoredJoin(row, column.getJoin())))
            .toList();
    final Optional<StoredJoin> confirmed =
        stored.stream()
            .filter(candidate -> candidate.join().getStatus() == OntologyJoinStatus.CONFIRMED)
            .findFirst();
    if (confirmed.isPresent()) {
      return new Lookup.Confirmed(confirmed.get());
    }
    return stored.isEmpty() ? new Lookup.Missing() : new Lookup.Unconfirmed();
  }

  /**
   * The confirmed join onto {@code objectTable} that the rows of the subject class store for the
   * relation. The identity table is asked before the contributing tables, and the choice never
   * depends on which tables a reader may view. A join that is only inferred is a 409, and so is no
   * join at all.
   */
  static StoredJoin choose(
      final Ends ends, final List<BindingRow> subjectRows, final UUID objectTable) {
    return switch (lookup(ends.relationId(), subjectRows, objectTable)) {
      case Lookup.Confirmed found -> found.stored();
      case Lookup.Unconfirmed ignored -> throw conflict(
          "The join of relation %s from class %s to class %s is not confirmed",
          ends.relation(), ends.subject().iri(), ends.object().iri());
      case Lookup.Missing ignored -> throw conflict(
          "Relation %s has no join from class %s to the identity table of class %s",
          ends.relation(), ends.subject().iri(), ends.object().iri());
    };
  }

  /** The path of {@code relation} from {@code start} to {@code related} over the join it holds. */
  static OntologyRelationPath of(
      final OntologyProperty relation,
      final OntologyStatementDirection direction,
      final MappedClass start,
      final MappedClass related,
      final Held held) {
    final boolean forward = direction == OntologyStatementDirection.FORWARD;
    final MappedClass subject = forward ? start : related;
    final MappedClass object = forward ? related : start;
    final MappedTable holder = held.link() == null ? subject.identity() : held.link();
    final List<Joined> forwardJoins = new ArrayList<>();
    if (held.link() != null) {
      forwardJoins.add(new Joined(held.link(), subject.keyPairs(held.link())));
    }
    forwardJoins.add(new Joined(object.identity(), stored(held.join(), holder, object.identity())));
    return new OntologyRelationPath(
        relation,
        direction,
        start,
        related,
        forward ? List.copyOf(forwardJoins) : reversed(subject.identity(), forwardJoins));
  }

  /** The stored pairs, each a column of the holder and the column of the object table it equals. */
  private static List<JoinPair> stored(
      final OntologyColumnJoin join, final MappedTable holder, final MappedTable objectTable) {
    return join.getOn().stream()
        .map(
            pair -> {
              holder.require(pair.getChild());
              objectTable.require(pair.getParent());
              return new JoinPair(pair.getChild(), pair.getParent());
            })
        .toList();
  }

  /** The same joins read from the object back to the subject, which ends the path. */
  private static List<Joined> reversed(final MappedTable subjectTable, final List<Joined> joins) {
    final List<Joined> back = new ArrayList<>();
    for (int index = joins.size() - 1; index >= 0; index--) {
      final MappedTable before = index == 0 ? subjectTable : joins.get(index - 1).table();
      back.add(
          new Joined(
              before,
              joins.get(index).on().stream()
                  .map(pair -> new JoinPair(pair.joined(), pair.previous()))
                  .toList()));
    }
    return List.copyOf(back);
  }
}

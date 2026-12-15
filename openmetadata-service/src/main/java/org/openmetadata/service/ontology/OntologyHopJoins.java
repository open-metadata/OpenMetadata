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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundConcept;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundTable;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.Hop;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Finds the join of each search-around hop from the foreign keys and the object-property bindings
 * of the tables on both sides (ADR:2026-10-21-ontology-live-data-execution-is-a-collate-extension).
 * It reads no database and writes no statement text.
 */
final class OntologyHopJoins {
  private OntologyHopJoins() {}

  record ColumnPair(List<String> left, List<String> right) {}

  record Join(BoundTable table, List<ColumnPair> on) {}

  private record Step(int position, Hop hop, BoundTable previous) {
    BadRequestException failure(final String reason, final Object... args) {
      return new BadRequestException(
          String.format("Hop %d (%s)", position, hop.label()) + String.format(reason, args));
    }
  }

  static List<Join> joins(final BoundTable first, final List<Hop> hops) {
    final List<Join> joins = new ArrayList<>();
    BoundTable previous = first;
    for (int index = 0; index < hops.size(); index++) {
      final Join join =
          join(
              new Step(index + 1, hops.get(index), previous),
              OntologyConceptSqlGenerator.fqnParts(first.fullyQualifiedName(), 2));
      joins.add(join);
      previous = join.table();
    }
    return joins;
  }

  /**
   * A bound hop property follows its binding: through a foreign key on the bound column, else to
   * the other table's identifier. An unbound one whose declared inverse is bound takes the
   * converse of the join a hop over the inverse would take back. Otherwise it follows the one
   * foreign key between the tables.
   */
  private static Join join(final Step step, final List<String> database) {
    final List<BoundTable> candidates =
        candidates(step).stream()
            .filter(
                table ->
                    database.equals(
                        OntologyConceptSqlGenerator.fqnParts(table.fullyQualifiedName(), 2)))
            .toList();
    final BoundTable previous = step.previous();
    final UUID property = step.hop().property();
    final Optional<UUID> boundInverse =
        step.hop().otherInverse().filter(inverse -> isBound(previous, candidates, inverse));
    final Optional<Join> join;
    if (isBound(previous, candidates, property)) {
      join = bindingJoin(step, candidates, property, false);
    } else if (boundInverse.isPresent()) {
      join = bindingJoin(step, candidates, boundInverse.get(), true);
    } else {
      join = firstJoin(candidates, table -> onlyKeyPairs(step, table));
    }
    return join.orElseThrow(
        () ->
            step.failure(
                ": no foreign key or object-property binding joins %s to a table bound to %s",
                step.previous().fullyQualifiedName(), step.hop().target().label()));
  }

  private static List<BoundTable> candidates(final Step step) {
    final BoundConcept target = step.hop().target();
    if (listOrEmpty(target.tables()).isEmpty()) {
      throw step.failure(
          " reaches concept %s, which %s",
          target.label(), OntologyConceptSqlGenerator.NO_VISIBLE_TABLE);
    }
    return target.tables();
  }

  private static boolean isBound(
      final BoundTable previous, final List<BoundTable> candidates, final UUID property) {
    return previous.objectColumns().containsKey(property)
        || candidates.stream().anyMatch(table -> table.objectColumns().containsKey(property));
  }

  private static Optional<Join> firstJoin(
      final List<BoundTable> candidates, final Function<BoundTable, List<ColumnPair>> pairs) {
    for (final BoundTable candidate : candidates) {
      final List<ColumnPair> on = pairs.apply(candidate);
      if (!on.isEmpty()) {
        return Optional.of(new Join(candidate, on));
      }
    }
    return Optional.empty();
  }

  /**
   * Follows a bound property, or takes the converse of a hop over a bound inverse from each
   * candidate back to the previous table. Every candidate's key equal to the bound column is tried
   * before any candidate's key that contains it, and both before the identifier join.
   */
  private static Optional<Join> bindingJoin(
      final Step step,
      final List<BoundTable> candidates,
      final UUID property,
      final boolean overInverse) {
    final BoundTable previous = step.previous();
    final Function<BiFunction<BoundTable, BoundTable, List<ColumnPair>>, Optional<Join>> pass =
        pairs ->
            firstJoin(
                candidates,
                table ->
                    overInverse
                        ? converse(pairs.apply(table, previous))
                        : pairs.apply(previous, table));
    return pass.apply((from, to) -> equalKeyPairs(from, to, property))
        .or(() -> pass.apply((from, to) -> containingKeyPairs(step, from, to, property)))
        .or(() -> pass.apply((from, to) -> bindingPairs(from, to, property)));
  }

  /**
   * The table that binds {@code property}, {@code from} winning over {@code to} as in {@link
   * #bindingPairs}, with its bound column and its keys to the other table.
   */
  private record BoundKeys(boolean reversed, List<String> bound, List<TableConstraint> keys) {
    static Optional<BoundKeys> of(final BoundTable from, final BoundTable to, final UUID property) {
      final boolean reversed = !from.objectColumns().containsKey(property);
      final BoundTable owner = reversed ? to : from;
      return Optional.ofNullable(owner.objectColumns().get(property))
          .map(bound -> new BoundKeys(reversed, bound, foreignKeys(owner, reversed ? from : to)));
    }
  }

  private static List<ColumnPair> equalKeyPairs(
      final BoundTable from, final BoundTable to, final UUID property) {
    return BoundKeys.of(from, to, property)
        .flatMap(
            bound ->
                bound.keys().stream()
                    .filter(key -> key.getColumns().equals(bound.bound()))
                    .findFirst()
                    .map(key -> pairs(key, bound.reversed())))
        .orElse(List.of());
  }

  /** The one key that contains the bound column orients and joins on all of its columns. */
  private static List<ColumnPair> containingKeyPairs(
      final Step step, final BoundTable from, final BoundTable to, final UUID property) {
    final BoundKeys found = BoundKeys.of(from, to, property).orElse(null);
    if (found == null || found.bound().size() != 1) {
      return List.of();
    }
    final String column = found.bound().getFirst();
    final List<TableConstraint> containing =
        found.keys().stream().filter(key -> key.getColumns().contains(column)).toList();
    if (containing.size() > 1) {
      throw step.failure(
          ": %s is in several foreign keys between %s and %s",
          column,
          step.previous().fullyQualifiedName(),
          (from == step.previous() ? to : from).fullyQualifiedName());
    }
    return containing.isEmpty() ? List.of() : pairs(containing.getFirst(), found.reversed());
  }

  private static BadRequestException severalKeys(final Step step, final BoundTable candidate) {
    return step.failure(
        ": several foreign keys join %s and %s; bind the %s property to one of their columns",
        step.previous().fullyQualifiedName(), candidate.fullyQualifiedName(), step.hop().label());
  }

  private static List<ColumnPair> onlyKeyPairs(final Step step, final BoundTable candidate) {
    final List<TableConstraint> outgoing = foreignKeys(step.previous(), candidate);
    final boolean toItself =
        candidate.fullyQualifiedName().equals(step.previous().fullyQualifiedName());
    // A key from a table to itself is both outgoing and incoming; count it once.
    final List<TableConstraint> incoming =
        toItself ? List.of() : foreignKeys(candidate, step.previous());
    if (outgoing.size() + incoming.size() > 1) {
      throw severalKeys(step, candidate);
    }
    // The property and its inverse read the key in opposite directions, and neither says which.
    if (toItself && !outgoing.isEmpty() && step.hop().otherInverse().isPresent()) {
      final TableConstraint key = outgoing.getFirst();
      throw step.failure(
          ": the foreign key from %s to %s joins %s to itself in either direction;"
              + " bind the %s property or its inverse to %s%s",
          String.join(", ", key.getColumns()),
          pairs(key, false).stream()
              .map(pair -> String.join(".", pair.right()))
              .collect(Collectors.joining(", ")),
          candidate.fullyQualifiedName(),
          step.hop().label(),
          key.getColumns().size() > 1 ? "one of " : "",
          String.join(", ", key.getColumns()));
    }
    return outgoing.isEmpty()
        ? incoming.stream().findFirst().map(key -> pairs(key, true)).orElse(List.of())
        : pairs(outgoing.getFirst(), false);
  }

  private static List<TableConstraint> foreignKeys(
      final BoundTable owner, final BoundTable referred) {
    return listOrEmpty(owner.constraints()).stream()
        .filter(
            constraint ->
                constraint.getConstraintType() == TableConstraint.ConstraintType.FOREIGN_KEY)
        .filter(constraint -> refersTo(constraint, referred.fullyQualifiedName()))
        .toList();
  }

  private static boolean refersTo(final TableConstraint constraint, final String table) {
    final List<String> referred = listOrEmpty(constraint.getReferredColumns());
    return !referred.isEmpty()
        && referred.size() == listOrEmpty(constraint.getColumns()).size()
        && referred.stream().allMatch(column -> table.equals(tableOf(column)));
  }

  private static String tableOf(final String column) {
    return FullyQualifiedName.split(column).length < 5
        ? ""
        : FullyQualifiedName.getTableFQN(column);
  }

  private static List<ColumnPair> pairs(final TableConstraint constraint, final boolean reversed) {
    return IntStream.range(0, constraint.getColumns().size())
        .mapToObj(
            index -> {
              final List<String> local = List.of(constraint.getColumns().get(index));
              final List<String> remote =
                  List.of(
                      FullyQualifiedName.unquoteName(
                          FullyQualifiedName.getColumnName(
                              constraint.getReferredColumns().get(index))));
              return reversed ? new ColumnPair(remote, local) : new ColumnPair(local, remote);
            })
        .toList();
  }

  private static List<ColumnPair> bindingPairs(
      final BoundTable from, final BoundTable to, final UUID property) {
    final List<String> outgoing = from.objectColumns().get(property);
    if (outgoing != null && !to.identifier().isEmpty()) {
      return List.of(new ColumnPair(outgoing, to.identifier()));
    }
    final List<String> incoming = to.objectColumns().get(property);
    return incoming != null && !from.identifier().isEmpty()
        ? List.of(new ColumnPair(from.identifier(), incoming))
        : List.of();
  }

  private static List<ColumnPair> converse(final List<ColumnPair> pairs) {
    return pairs.stream().map(pair -> new ColumnPair(pair.right(), pair.left())).toList();
  }
}

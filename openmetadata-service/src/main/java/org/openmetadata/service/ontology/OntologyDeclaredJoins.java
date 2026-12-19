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

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Decides from the catalog whether a join that a change set writes is a foreign key the source
 * table declares. The caller of a change set never states a status, so it cannot claim one.
 */
final class OntologyDeclaredJoins {
  private OntologyDeclaredJoins() {}

  /** One equality of a join, as a child column and a parent column name. */
  private record Pair(String child, String parent) {}

  /**
   * The status of each join of one source table: {@code confirmed} when the table declares a
   * foreign key onto the join's target on exactly the join's column pairs, {@code inferred} in
   * every other case, also when a table cannot be read.
   */
  static Function<OntologyJoinChange, OntologyJoinStatus> forSourceTable(final UUID sourceTableId) {
    return join -> statusOf(sourceTableId, join);
  }

  private static OntologyJoinStatus statusOf(
      final UUID sourceTableId, final OntologyJoinChange join) {
    final Table source =
        Entity.getEntityOrNull(
            Entity.TABLE, sourceTableId, "tableConstraints", Include.NON_DELETED);
    final Table target =
        source == null
            ? null
            : Entity.getEntityOrNull(
                Entity.TABLE, join.getTargetAssetId(), "", Include.NON_DELETED);
    final boolean declared =
        target != null
            && declares(source.getTableConstraints(), target.getFullyQualifiedName(), join.getOn());
    return declared ? OntologyJoinStatus.CONFIRMED : OntologyJoinStatus.INFERRED;
  }

  /**
   * Whether one foreign key among {@code constraints} refers to the table {@code targetFqn} on the
   * same set of column pairs as {@code on}. A composite key matches in any column order. A pair
   * that names a nested column matches no constraint, because constraints name top-level columns.
   */
  static boolean declares(
      final List<TableConstraint> constraints,
      final String targetFqn,
      final List<OntologyJoinColumnPair> on) {
    final Set<Pair> wanted = pairsOf(on);
    return !wanted.isEmpty()
        && listOrEmpty(constraints).stream()
            .filter(
                constraint ->
                    constraint.getConstraintType() == TableConstraint.ConstraintType.FOREIGN_KEY)
            .filter(constraint -> refersOnlyTo(constraint, targetFqn))
            .anyMatch(constraint -> declaredPairs(constraint).equals(wanted));
  }

  private static Set<Pair> pairsOf(final List<OntologyJoinColumnPair> on) {
    final List<OntologyJoinColumnPair> pairs = listOrEmpty(on);
    final boolean allTopLevel =
        pairs.stream()
            .allMatch(pair -> pair.getChild().size() == 1 && pair.getParent().size() == 1);
    return allTopLevel
        ? pairs.stream()
            .map(pair -> new Pair(pair.getChild().getFirst(), pair.getParent().getFirst()))
            .collect(Collectors.toSet())
        : Set.of();
  }

  private static boolean refersOnlyTo(final TableConstraint constraint, final String targetFqn) {
    final List<String> referred = listOrEmpty(constraint.getReferredColumns());
    return !referred.isEmpty()
        && referred.size() == listOrEmpty(constraint.getColumns()).size()
        && referred.stream().allMatch(column -> targetFqn.equals(tableOf(column)));
  }

  private static String tableOf(final String column) {
    return FullyQualifiedName.split(column).length < 5
        ? ""
        : FullyQualifiedName.getTableFQN(column);
  }

  private static Set<Pair> declaredPairs(final TableConstraint constraint) {
    return IntStream.range(0, constraint.getColumns().size())
        .mapToObj(
            index ->
                new Pair(
                    constraint.getColumns().get(index),
                    FullyQualifiedName.unquoteName(
                        FullyQualifiedName.getColumnName(
                            constraint.getReferredColumns().get(index)))))
        .collect(Collectors.toSet());
  }
}

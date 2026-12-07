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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.TableConstraint;

class OntologyDeclaredJoinsTest {
  private static final String CUSTOMERS = "svc.db.sch.customers";
  private static final String ACCOUNTS = "svc.db.sch.accounts";

  @Test
  void aDeclaredSingleColumnForeignKeyMatchesItsPair() {
    final List<TableConstraint> declared =
        List.of(foreignKey(List.of("customer_id"), CUSTOMERS, "id"));

    assertTrue(OntologyDeclaredJoins.declares(declared, CUSTOMERS, on("customer_id", "id")));
  }

  @Test
  void aCompositeForeignKeyMatchesWhateverOrderThePairsAreWritten() {
    final List<TableConstraint> declared =
        List.of(foreignKey(List.of("tenant_id", "customer_id"), CUSTOMERS, "tenant", "id"));

    assertTrue(
        OntologyDeclaredJoins.declares(
            declared, CUSTOMERS, on("customer_id", "id", "tenant_id", "tenant")));
  }

  @Test
  void aPairThatNoDeclaredForeignKeyHoldsDoesNotMatch() {
    final List<TableConstraint> declared =
        List.of(foreignKey(List.of("customer_id"), CUSTOMERS, "id"));

    assertFalse(OntologyDeclaredJoins.declares(declared, CUSTOMERS, on("customer_id", "name")));
    assertFalse(OntologyDeclaredJoins.declares(declared, CUSTOMERS, on("order_id", "id")));
  }

  @Test
  void aPartOfACompositeKeyOrMoreThanItDoesNotMatch() {
    final List<TableConstraint> declared =
        List.of(foreignKey(List.of("tenant_id", "customer_id"), CUSTOMERS, "tenant", "id"));

    assertFalse(OntologyDeclaredJoins.declares(declared, CUSTOMERS, on("customer_id", "id")));
    assertFalse(
        OntologyDeclaredJoins.declares(
            declared, CUSTOMERS, on("customer_id", "id", "tenant_id", "tenant", "x", "y")));
  }

  @Test
  void aForeignKeyToAnotherTableDoesNotMatch() {
    final List<TableConstraint> declared =
        List.of(foreignKey(List.of("customer_id"), ACCOUNTS, "id"));

    assertFalse(OntologyDeclaredJoins.declares(declared, CUSTOMERS, on("customer_id", "id")));
  }

  @Test
  void aPrimaryKeyOrNoConstraintAtAllDoesNotMatch() {
    final TableConstraint primary =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.PRIMARY_KEY)
            .withColumns(List.of("customer_id"));

    assertFalse(
        OntologyDeclaredJoins.declares(List.of(primary), CUSTOMERS, on("customer_id", "id")));
    assertFalse(OntologyDeclaredJoins.declares(null, CUSTOMERS, on("customer_id", "id")));
  }

  @Test
  void aNestedColumnPathMatchesNoConstraint() {
    final List<TableConstraint> declared =
        List.of(foreignKey(List.of("customer_id"), CUSTOMERS, "id"));
    final OntologyJoinColumnPair nested =
        new OntologyJoinColumnPair()
            .withChild(List.of("customer_id", "inner"))
            .withParent(List.of("id"));

    assertFalse(OntologyDeclaredJoins.declares(declared, CUSTOMERS, List.of(nested)));
  }

  private static TableConstraint foreignKey(
      final List<String> columns, final String table, final String... referred) {
    return new TableConstraint()
        .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
        .withColumns(columns)
        .withReferredColumns(List.of(referred).stream().map(name -> table + "." + name).toList());
  }

  /** Pairs given flat as child, parent, child, parent. */
  private static List<OntologyJoinColumnPair> on(final String... flat) {
    return java.util.stream.IntStream.range(0, flat.length / 2)
        .mapToObj(
            index ->
                new OntologyJoinColumnPair()
                    .withChild(List.of(flat[2 * index]))
                    .withParent(List.of(flat[2 * index + 1])))
        .toList();
  }
}

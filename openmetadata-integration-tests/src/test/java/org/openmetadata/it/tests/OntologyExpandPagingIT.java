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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.ENTRIES_OF_FIRST_ACCOUNT;
import static org.openmetadata.service.ontology.OntologyMappingShapes.JSON_KEY_ITEMS;
import static org.openmetadata.service.ontology.OntologyMappingShapes.PAGED_COMPOSITE_RELATED_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.TRIPLE_KEY_ITEMS;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;

/**
 * Pages through the records one record relates to, as a client does: it reads the first rows, takes
 * the key of the last row it keeps from the columns that the plan names, and sends it as {@code
 * after}. The pages must follow each other with no gap and no repeat, and the engine must be the
 * one to compare and to order.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyExpandPagingIT extends BaseOntologyApprovalIT {
  private static final int PAGE = 25;
  private static final String NOT_A_WHOLE_NUMBER =
      " does not parse as INT: a whole number is written in ASCII digits, with a leading minus"
          + " sign when negative and no leading zeros";

  @Test
  void threePagesOverSixtyRelatedRecordsOfATwoColumnKeyHoldEveryRecordOnce(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "threePages");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, PAGED_COMPOSITE_RELATED_KEY).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);
      final Ask first = PAGED_COMPOSITE_RELATED_KEY.ask("expand-inverse");

      final OntologyStatementPlan firstPlan = fixture.ask(admin(), first, null);
      final List<List<String>> firstRows = OntologyShapeFixture.run(firstPlan.getSql());
      final List<Object> afterFirst = lastKey(firstPlan, firstRows.subList(0, PAGE));
      final OntologyStatementPlan secondPlan =
          fixture.ask(admin(), first.withAfter(afterFirst), null);
      final List<List<String>> secondRows = OntologyShapeFixture.run(secondPlan.getSql());
      final List<Object> afterSecond = lastKey(secondPlan, secondRows.subList(0, PAGE));
      final OntologyStatementPlan thirdPlan =
          fixture.ask(admin(), first.withAfter(afterSecond), null);
      final List<List<String>> thirdRows = OntologyShapeFixture.run(thirdPlan.getSql());

      assertEquals(List.of(1, 2), firstPlan.getOrderedBy());
      assertEquals(List.<Object>of("a", "25"), afterFirst);
      assertEquals(List.<Object>of("b", "10"), afterSecond);
      assertEquals(entries(1, 27), firstRows);
      assertEquals(entries(26, 52), secondRows);
      assertEquals(entries(51, 61), thirdRows);
      final List<List<String>> together = new ArrayList<>(firstRows.subList(0, PAGE));
      together.addAll(secondRows.subList(0, PAGE));
      together.addAll(thirdRows);
      assertEquals(entries(1, 61), together);
      assertEquals(ENTRIES_OF_FIRST_ACCOUNT, together.size());
    }
  }

  @Test
  void aKeyThatIsAWholeNumberOrdersAsANumberAndNotAsText(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "numberKey");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, COLUMN_RELATION).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);
      final Ask orders = COLUMN_RELATION.ask("expand-inverse-page");

      final List<List<String>> first =
          OntologyShapeFixture.run(fixture.ask(admin(), orders, null).getSql());
      final List<List<String>> afterNine =
          OntologyShapeFixture.run(
              fixture.ask(admin(), orders.withAfter(List.of(9)), null).getSql());

      assertEquals(orderRows(1, 27), first);
      assertEquals(orderRows(10, 31), afterNine);
    }
  }

  @Test
  void aTextKeyOfMixedCaseFollowsTheOrderOfTheEngineItsPagesAreReadFrom(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "mixedCase");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, PAGED_COMPOSITE_RELATED_KEY).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);
      final Ask mixed = PAGED_COMPOSITE_RELATED_KEY.ask("expand-inverse").withKey(List.of(2));
      final List<List<String>> engine =
          OntologyShapeFixture.run(
              "SELECT "
                  + fixture.name("account_id")
                  + ", "
                  + fixture.name("ledger")
                  + ", "
                  + fixture.name("seq")
                  + " FROM "
                  + fixture.from("entries")
                  + " WHERE "
                  + fixture.name("account_id")
                  + " = 2 ORDER BY "
                  + fixture.name("ledger")
                  + ", "
                  + fixture.name("seq"));

      final List<List<String>> all =
          OntologyShapeFixture.run(fixture.ask(admin(), mixed, null).getSql());
      final List<List<String>> afterX =
          OntologyShapeFixture.run(
              fixture.ask(admin(), mixed.withAfter(List.of("x", 2)), null).getSql());

      assertEquals(engine, all);
      assertEquals(engine.subList(2, 6), afterX);
      if (fixture.family().equals("mysql")) {
        assertEquals(
            List.of(
                List.of("2", "x", "1"),
                List.of("2", "x", "2"),
                List.of("2", "Y", "1"),
                List.of("2", "Y", "2"),
                List.of("2", "z", "1"),
                List.of("2", "z", "2")),
            all);
      }
    }
  }

  @Test
  void anAfterPastTheLastRelatedRecordGivesNoRow(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "pastTheEnd");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, PAGED_COMPOSITE_RELATED_KEY).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);
      final Ask first = PAGED_COMPOSITE_RELATED_KEY.ask("expand-inverse");

      assertEquals(
          List.of(),
          OntologyShapeFixture.run(
              fixture.ask(admin(), first.withAfter(List.of("b", 20)), null).getSql()));
      assertEquals(
          entries(60, 61),
          OntologyShapeFixture.run(
              fixture.ask(admin(), first.withAfter(List.of("b", 19)), null).getSql()));
    }
  }

  @Test
  void anAfterOfTheWrongTypeOrTheWrongNumberOfPartsIsRefusedWithTheMessageOfAKey(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "badAfter");
    final Ask first = PAGED_COMPOSITE_RELATED_KEY.ask("expand-inverse");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, PAGED_COMPOSITE_RELATED_KEY)) {
      fixture.bindAll();

      assertRefused(
          400,
          "The value for column seq" + NOT_A_WHOLE_NUMBER,
          () -> fixture.ask(admin(), first.withAfter(List.of("a", "twenty")), DRAFT));
      assertRefused(
          400,
          "The after key has 2 columns but the request gives 1 value",
          () -> fixture.ask(admin(), first.withAfter(List.of("a")), DRAFT));
      assertRefused(
          400,
          "The after key has 2 columns but the request gives 3 values",
          () -> fixture.ask(admin(), first.withAfter(List.of("a", 1, 2)), DRAFT));
      assertRefused(
          400,
          "The after key has 1 column but the request gives 2 values",
          () ->
              fixture.ask(
                  admin(),
                  PAGED_COMPOSITE_RELATED_KEY.ask("expand-forward").withAfter(List.of(1, 2)),
                  DRAFT));
      assertTrue(
          fixture
              .ask(admin(), first.withAfter(List.of("a", 1)), DRAFT)
              .getSql()
              .contains("ORDER BY"));
    }
  }

  @Test
  void aKeyOfThreeColumnsPagesWithinOneOwnerAndNeverReadsAnotherOwnersRows(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "threeColumns");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, TRIPLE_KEY_ITEMS).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);
      final Ask first = TRIPLE_KEY_ITEMS.ask("expand-inverse");
      final List<Object> after = List.of("m", 5, 5);

      final OntologyStatementPlan plan = fixture.ask(admin(), first, null);
      final List<List<String>> all = OntologyShapeFixture.run(plan.getSql());
      final List<List<String>> ownerOne =
          OntologyShapeFixture.run(fixture.ask(admin(), first.withAfter(after), null).getSql());
      final List<List<String>> ownerTwo =
          OntologyShapeFixture.run(
              fixture.ask(admin(), first.withKey(List.of(2)).withAfter(after), null).getSql());

      assertEquals(List.of(1, 2, 3), plan.getOrderedBy());
      assertEquals(first.rows(), all);
      assertEquals(
          List.of(
              List.of("1", "m", "5", "6.00"),
              List.of("1", "m", "6", "0.00"),
              List.of("1", "n", "0", "0.00")),
          ownerOne);
      assertEquals(
          List.of(
              List.of("2", "m", "5", "7.00"),
              List.of("2", "m", "7", "0.00"),
              List.of("2", "o", "0", "0.00")),
          ownerTwo);
    }
  }

  @Test
  void aRelatedKeyOfAColumnTypeThatTakesNoValueIsAnsweredWithoutAnOrder(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "jsonKey");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, JSON_KEY_ITEMS).withRows()) {
      fixture.bindAll();
      activate(ns, ontology);
      final Ask first = JSON_KEY_ITEMS.ask("expand-inverse");

      final OntologyStatementPlan plan = fixture.ask(admin(), first, null);
      final List<List<String>> rows = OntologyShapeFixture.run(plan.getSql());

      assertEquals(2, rows.size());
      assertEquals(List.of(), plan.getOrderedBy());
      assertTrue(!plan.getSql().contains("ORDER BY"), plan.getSql());
      assertRefused(
          400,
          "SQL generation does not support column type JSON of column id",
          () -> fixture.ask(admin(), first.withAfter(List.of("1")), DRAFT));
    }
  }

  /** The values of the columns that the plan names as the key, in the last row a client keeps. */
  private static List<Object> lastKey(
      final OntologyStatementPlan plan, final List<List<String>> kept) {
    final List<String> last = kept.getLast();
    return new ArrayList<>(plan.getOrderedBy().stream().map(last::get).toList());
  }

  /** The entries of account 1 from {@code from} to {@code to}, exclusive, by position in key order. */
  private static List<List<String>> entries(final int from, final int to) {
    final List<List<String>> rows = new ArrayList<>();
    for (int position = from; position < to; position++) {
      rows.add(
          position <= 40
              ? List.of("1", "a", String.valueOf(position))
              : List.of("1", "b", String.valueOf(position - 40)));
    }
    return rows;
  }

  private static List<List<String>> orderRows(final int from, final int to) {
    final List<List<String>> rows = new ArrayList<>();
    for (int order = from; order < to; order++) {
      rows.add(List.of("1", String.valueOf(order)));
    }
    return rows;
  }
}

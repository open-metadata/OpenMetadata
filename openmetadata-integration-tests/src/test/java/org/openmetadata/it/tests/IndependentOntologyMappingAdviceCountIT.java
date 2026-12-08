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
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.health;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.service.Entity;

/**
 * What the mapping health read costs, counted in the SQL statements one request runs. A page of
 * one hundred bindings, each with a sensitive key and a column type finding, runs the same
 * statements as a page of five, whether or not the identity table of the class is on the page.
 */
// Counts SQL statements while serving the mapping health read over HTTP
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyMappingAdviceCountIT extends BaseOntologyApprovalIT {
  private static final int FULL_PAGE = 100;
  private static final int SMALL_PAGE = 5;

  /** The selects without a cache; with the Redis cache on, some reads are answered from it. */
  private static final int MAX_SELECTS_WITH_IDENTITY_ON_PAGE = 53;

  private static final int MAX_SELECTS_WITH_IDENTITY_OFF_PAGE = 53;

  @Test
  void aPageOfOneHundredBindingsRunsNoMoreStatementsThanAPageOfFive(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    bindTables(ns, ontology, customer, FULL_PAGE, false);

    final int small = selects(ontology, SMALL_PAGE);
    final int full = selects(ontology, FULL_PAGE);

    assertTrue(
        full <= MAX_SELECTS_WITH_IDENTITY_ON_PAGE,
        "a page of %d ran %d selects".formatted(FULL_PAGE, full));
    assertTrue(
        full <= small,
        "a page of %d ran %d selects, a page of %d ran %d"
            .formatted(FULL_PAGE, full, SMALL_PAGE, small));
    assertEquals(
        3 * FULL_PAGE, health(admin(), ontology, "?limit=" + FULL_PAGE).getEntries().size());
  }

  @Test
  void aPageWhoseIdentityTableIsOnAnotherPageRunsTheSameStatementsAsAPageOfFive(
      final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    bindTables(ns, ontology, customer, FULL_PAGE + 1, true);

    final int small = selects(ontology, SMALL_PAGE);
    final int full = selects(ontology, FULL_PAGE);

    assertTrue(
        full <= MAX_SELECTS_WITH_IDENTITY_OFF_PAGE,
        "a page of %d ran %d selects".formatted(FULL_PAGE, full));
    assertTrue(
        full <= small,
        "a page of %d ran %d selects, a page of %d ran %d"
            .formatted(FULL_PAGE, full, SMALL_PAGE, small));
    assertEquals(
        2 * FULL_PAGE,
        health(admin(), ontology, "?limit=" + FULL_PAGE).getEntries().stream()
            .filter(entry -> entry.getType().value().equals("sensitiveKeyColumn"))
            .count());
  }

  /**
   * Binds {@code count} tables to the class, each with a table tag and a text column bound to an
   * integer property. The identity table is the first by table id, or the last when {@code
   * identityLast}, and the rest contribute.
   */
  private static void bindTables(
      final TestNamespace ns,
      final Ontology ontology,
      final OntologyConcept concept,
      final int count,
      final boolean identityLast) {
    final var age = IndependentOntologyMappingAdviceIT.integerProperty(ontology, concept, "age");
    final var schema = schema(ns);
    final List<Table> tables = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      tables.add(
          IndependentOntologyMappingAdviceIT.customers(
              schema, "customers_" + i, IndependentOntologyMappingAdviceIT.tag("PII.Sensitive")));
    }
    tables.sort(Comparator.comparing(table -> table.getId().toString()));
    final Table identity = identityLast ? tables.getLast() : tables.getFirst();
    for (int i = 0; i < count; i++) {
      final Table table = tables.get(i);
      put(
          admin(),
          concept,
          binding(
                  table,
                  table == identity
                      ? OntologyBindingRole.IDENTITY
                      : OntologyBindingRole.CONTRIBUTING,
                  "email",
                  "id")
              .withColumns(List.of(column(age, "age"))),
          i);
    }
  }

  /** Asks once to fill what the server caches between requests, then counts the next request. */
  private static int selects(final Ontology ontology, final int limit) {
    health(admin(), ontology, "?limit=" + limit);
    try (var queries =
        SqlQueryCounter.forRequests(
            Entity.getJdbi(),
            "select",
            statement -> statement.getRenderedSql().toLowerCase(Locale.ROOT).contains("select"))) {
      health(admin(), ontology, "?limit=" + limit);
      return queries.count();
    }
  }
}

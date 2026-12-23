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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.CUSTOM_SQL;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.addRows;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.assertCounts;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.check;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.data;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identityTable;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.integer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.mapping;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.part;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.row;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.table;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.text;
import static org.openmetadata.schema.api.data.OntologyShapePart.PATTERN;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckOutcome;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * Runs the pattern test of {@code GET /v1/ontologyConcepts/{id}/shapeChecks} on Postgres, on the
 * values that show whether an engine reads a pattern as SHACL does: a line break inside a value
 * and at its end, a letter of the other case, and a letter and a digit outside ASCII. On any
 * other database the part has no test, and that is asserted there.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckPatternIT extends BaseOntologyApprovalIT {
  private static final List<List<String>> NO_KEYS = List.of();
  private static final String POSTGRES = "postgres";
  private static final List<String> CONSTRAINTS = List.of("pair", "digits", "word", "mail");

  /** One table with a text column for each pattern, and two rows that match every one. */
  private static final Shape CODES =
      mapping(
          "codes",
          List.of(
              table(
                  "codes",
                  List.of(integer("id"), text("pair"), text("digits"), text("word"), text("mail")),
                  row(1, "1x2", "123", "abc", "ada@example.org"),
                  row(2, "1 2", "7", "z", "grace@example.org"))),
          List.of("Code"),
          List.of(
              data("codePair", "Code"),
              data("codeDigits", "Code"),
              data("codeWord", "Code"),
              data("codeMail", "Code")),
          identityTable(
              "Code",
              "codes",
              List.of("id"),
              null,
              bound("codePair", "pair"),
              bound("codeDigits", "digits"),
              bound("codeWord", "word"),
              bound("codeMail", "mail")));

  /** Declares one pattern for each text column of the codes table and asks how they are checked. */
  private static OntologyShapeChecks patterns(
      final Ontology ontology, final OntologyShapeFixture fixture) {
    fixture.bindAll();
    declare(
        ontology,
        fixture,
        "CodeShape",
        "Code",
        on(fixture, "pair", "codePair").withPattern("^1.2$"),
        on(fixture, "digits", "codeDigits").withPattern("^[0-9]+$"),
        on(fixture, "word", "codeWord").withPattern("^[a-z]+$"),
        on(fixture, "mail", "codeMail").withPattern("^[a-z]+@[a-z]+\\.org$"));
    return checks(admin(), fixture.type("Code"), DRAFT);
  }

  private static void assertNoTestOffPostgres(final OntologyShapeChecks checks) {
    assertNoTestOffPostgres(checks, CONSTRAINTS);
  }

  private static void assertNoTestOffPostgres(
      final OntologyShapeChecks checks, final List<String> constraints) {
    for (final String constraint : constraints) {
      final OntologyCheckedPart pattern = part(checks, constraint, PATTERN);
      assertEquals(OntologyShapeCheckOutcome.NOT_ENFORCEABLE, pattern.getOutcome(), constraint);
      assertEquals(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED, pattern.getReason(), constraint);
      assertNull(pattern.getChecks(), constraint);
    }
  }

  private static void execute(final String statement) {
    TestSuiteBootstrap.getJdbi().useHandle(handle -> handle.execute(statement));
  }

  @Test
  void aPatternCountsTheRecordsWithAValueThatItDoesNotMatch(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "codes");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, CODES).withRows()) {
      final OntologyShapeChecks checks = patterns(ontology, fixture);
      if (!POSTGRES.equals(fixture.family())) {
        assertNoTestOffPostgres(checks);
        return;
      }
      final OntologyShapeCheck pair = check(checks, "pair", PATTERN);
      final OntologyShapeCheck digits = check(checks, "digits", PATTERN);
      final OntologyShapeCheck word = check(checks, "word", PATTERN);
      final OntologyShapeCheck mail = check(checks, "mail", PATTERN);

      assertEquals(CUSTOM_SQL, pair.getTestDefinition());
      for (final OntologyShapeCheck check : List.of(pair, digits, word, mail)) {
        assertCounts("0", NO_KEYS, check);
      }

      // Codes 3 and 4 hold a line feed or a carriage return, inside a value, after it and before
      // it. Code 5 holds a letter and digits outside ASCII, and a capital. Code 6 holds no value,
      // code 7 holds values that are too short or empty, and the row with no id is no code.
      addRows(
          fixture,
          "codes",
          row(3, "1\n2", "123\n", "aBc", "ada@exampleXorg"),
          row(4, "1\r2", "\n123", "B", "ada@example.org\n"),
          row(5, "1é2", "١٢٣", "é", "ADA@example.org"),
          row(6, null, null, null, null),
          row(7, "12", "", "", "a@b.org"),
          row(null, "bad", "bad", "BAD", "bad"));

      assertCounts("3", List.of(List.of("3"), List.of("4"), List.of("7")), pair);
      assertCounts("4", List.of(List.of("3"), List.of("4"), List.of("5"), List.of("7")), digits);
      assertCounts("4", List.of(List.of("3"), List.of("4"), List.of("5"), List.of("7")), word);
      assertCounts("3", List.of(List.of("3"), List.of("4"), List.of("5")), mail);

      // The text is read after the counts, so a statement that the engine reads in another way
      // fails on the number it counts.
      assertEquals(
          String.join(
              "\n",
              "SELECT DISTINCT t0.id AS k0",
              "FROM " + fixture.from("codes") + " t0",
              "WHERE t0.id IS NOT NULL",
              "  AND NOT (CAST(t0.pair AS text) COLLATE \"C\" ~ E'^1[^\\\\n\\\\r]2$')"),
          pair.getInspectionQuery());
    }
  }

  /** The patterns of {@link #SPELLED} by the id of the constraint, and the column each is about. */
  private static final Map<String, String> SPELLINGS =
      Map.ofEntries(
          Map.entry("brien", "^O'Brien$"),
          Map.entry("colon", "^a:b$"),
          Map.entry("lead", "^:name$"),
          Map.entry("mail", "^[^@ ]+@[^@ ]+$"),
          Map.entry("tab", "^a\\tb$"),
          Map.entry("lines", "^[^\\n\\r]*$"),
          Map.entry("drop", "^x'\\); DROP TABLE t; --$"),
          Map.entry("or", "^x'\\) OR 1=1 --$"),
          Map.entry("slash", "^a\\\\b$"),
          Map.entry("dollar", "^\\$1$"),
          Map.entry("dot", "^a.b$"));

  private static final List<String> SPELLED = List.copyOf(SPELLINGS.keySet());

  /** One text column for each pattern of {@link #SPELLINGS}, the column named as the pattern is. */
  private static Shape spelled() {
    final List<ColumnSpec> columns = new ArrayList<>(List.of(integer("id")));
    final List<PropertySpec> properties = new ArrayList<>();
    final List<ColumnBindingSpec> bound = new ArrayList<>();
    for (final String name : SPELLED) {
      columns.add(text("col_" + name));
      properties.add(data("spelled" + name, "Spelled"));
      bound.add(bound("spelled" + name, "col_" + name));
    }
    return mapping(
        "spelled",
        List.of(table("spelled", columns)),
        List.of("Spelled"),
        properties,
        identityTable(
            "Spelled", "spelled", List.of("id"), null, bound.toArray(ColumnBindingSpec[]::new)));
  }

  /** A value that matches the pattern of the column, for each column. */
  private static final Map<String, String> MATCHING =
      Map.ofEntries(
          Map.entry("brien", "O'Brien"),
          Map.entry("colon", "a:b"),
          Map.entry("lead", ":name"),
          Map.entry("mail", "ada@example.org"),
          Map.entry("tab", "a\tb"),
          Map.entry("lines", "plain"),
          Map.entry("drop", "x'); DROP TABLE t; --"),
          Map.entry("or", "x') OR 1=1 --"),
          Map.entry("slash", "a\\b"),
          Map.entry("dollar", "$1"),
          Map.entry("dot", "axb"));

  /** A value that breaks the pattern of the column, for each column. */
  private static final Map<String, String> BREAKING =
      Map.ofEntries(
          Map.entry("brien", "OBrien"),
          Map.entry("colon", "a b"),
          Map.entry("lead", "name"),
          Map.entry("mail", "ada.example.org"),
          Map.entry("tab", "a b"),
          Map.entry("lines", "x\ny"),
          Map.entry("drop", "x"),
          Map.entry("or", "x"),
          Map.entry("slash", "ab"),
          Map.entry("dollar", "1"),
          Map.entry("dot", "ab"));

  /** A row with this id and a value in each column that {@code byColumn} names, and null in the rest. */
  private static List<Object> spelledRow(final int id, final Map<String, String> byColumn) {
    final List<Object> values = new ArrayList<>(List.of(id));
    SPELLED.forEach(name -> values.add(byColumn.get(name)));
    return row(values.toArray());
  }

  private static OntologyShapeChecks spellings(
      final Ontology ontology, final OntologyShapeFixture fixture) {
    fixture.bindAll();
    declare(
        ontology,
        fixture,
        "SpelledShape",
        "Spelled",
        SPELLED.stream()
            .map(name -> on(fixture, name, "spelled" + name).withPattern(SPELLINGS.get(name)))
            .toArray(OntologyShapeConstraint[]::new));
    return checks(admin(), fixture.type("Spelled"), DRAFT);
  }

  @Test
  void aPatternWithPunctuationAnEscapeOrAnInjectionCountsTheValuesItDoesNotMatch(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "spelled");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, spelled()).withRows()) {
      final OntologyShapeChecks checks = spellings(ontology, fixture);
      if (!POSTGRES.equals(fixture.family())) {
        assertNoTestOffPostgres(checks, SPELLED);
        return;
      }
      final String spelled = fixture.from("spelled");

      // Row 1 matches every pattern and row 2 breaks every one. Rows 3 and 4 hold a line feed and a
      // carriage return in the one column that allows anything else, and rows 5 and 6 in the
      // column whose dot stands for every character but those. Row 7 holds a backslash and a t
      // where the tab pattern wants a tab. A column of null is no violation.
      addRows(
          fixture,
          "spelled",
          spelledRow(1, MATCHING),
          spelledRow(2, BREAKING),
          spelledRow(3, Map.of("lines", "a\nb")),
          spelledRow(4, Map.of("lines", "a\rb")),
          spelledRow(5, Map.of("dot", "a\nb")),
          spelledRow(6, Map.of("dot", "a\rb")),
          spelledRow(7, Map.of("tab", "a\\tb")));
      final String rows = "SELECT COUNT(*) FROM " + spelled;
      assertEquals(List.of(List.of("7")), OntologyShapeFixture.run(rows));

      final Map<String, List<List<String>>> violating =
          Map.of(
              "tab", List.of(List.of("2"), List.of("7")),
              "lines", List.of(List.of("2"), List.of("3"), List.of("4")),
              "dot", List.of(List.of("2"), List.of("5"), List.of("6")));
      for (final String name : SPELLED) {
        final List<List<String>> keys = violating.getOrDefault(name, List.of(List.of("2")));
        assertCounts(String.valueOf(keys.size()), keys, check(checks, name, PATTERN));
      }
      assertEquals(List.of(List.of("7")), OntologyShapeFixture.run(rows));
    }
  }

  @Test
  void anEscapeThatXPathRefusesIsNotEnforceableWithNoStatement(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "refused");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, CODES).withRows()) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "RefusedShape",
          "Code",
          on(fixture, "quote", "codePair").withPattern("^O\\'Brien$"),
          on(fixture, "colon", "codeDigits").withPattern("^a\\:b$"),
          on(fixture, "at", "codeMail").withPattern("^\\@$"));
      final OntologyShapeChecks checks = checks(admin(), fixture.type("Code"), DRAFT);
      for (final String constraint : List.of("quote", "colon", "at")) {
        final OntologyCheckedPart pattern = part(checks, constraint, PATTERN);
        assertEquals(OntologyShapeCheckOutcome.NOT_ENFORCEABLE, pattern.getOutcome(), constraint);
        assertEquals(
            POSTGRES.equals(fixture.family())
                ? OntologyShapeCheckReason.PATTERN_NOT_PORTABLE
                : OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED,
            pattern.getReason(),
            constraint);
        assertNull(pattern.getChecks(), constraint);
      }
    }
  }

  @Test
  void aPatternReadsARangeByCodePointWhateverTheCollationOfItsColumn(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "collated");
    final String folding = "fold_" + UUID.randomUUID().toString().substring(0, 8);
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, CODES).withRows()) {
      final OntologyShapeChecks checks = patterns(ontology, fixture);
      if (!POSTGRES.equals(fixture.family())) {
        assertNoTestOffPostgres(checks);
        return;
      }
      final String codes = fixture.from("codes");
      final OntologyShapeCheck word = check(checks, "word", PATTERN);
      final OntologyShapeCheck mail = check(checks, "mail", PATTERN);
      // The word column sorts B between a and z. The mail column calls ADA and ada equal, and
      // Postgres refuses to match a regular expression under such a collation.
      execute(
          "CREATE COLLATION "
              + folding
              + " (provider = icu, locale = 'und-u-ks-level2', deterministic = false)");
      try {
        execute(
            "ALTER TABLE " + codes + " ALTER COLUMN word TYPE VARCHAR(64) COLLATE \"en-x-icu\"");
        execute("ALTER TABLE " + codes + " ALTER COLUMN mail TYPE VARCHAR(64) COLLATE " + folding);
        addRows(
            fixture,
            "codes",
            row(3, "1x2", "1", "B", "ADA@example.org"),
            row(4, "1x2", "1", "b", "ada@example.org"));

        assertEquals(
            List.of(List.of("3", "inside", "same")),
            OntologyShapeFixture.run(
                "SELECT id, CASE WHEN word BETWEEN 'a' AND 'z' THEN 'inside' ELSE 'outside' END,"
                    + " CASE WHEN mail = 'ada@example.org' THEN 'same' ELSE 'other' END FROM "
                    + codes
                    + " WHERE id = 3"));
        assertCounts("1", List.of(List.of("3")), word);
        assertCounts("1", List.of(List.of("3")), mail);
      } finally {
        execute("ALTER TABLE " + codes + " ALTER COLUMN mail TYPE VARCHAR(64) COLLATE \"C\"");
        execute("DROP COLLATION " + folding);
      }
    }
  }
}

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
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertStatus;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.CUSTOM_SQL;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.MEMBERS;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.PARTIES;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.addRows;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.answer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.assertCounts;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.check;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.countParameters;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.data;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declareKey;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identity;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identityTable;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.integer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.keyList;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.mapping;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.part;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.read;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.reference;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.row;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.table;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.targets;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.text;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.CHECK;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.HELD_BY_MAPPING;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.NOT_ENFORCEABLE;
import static org.openmetadata.schema.api.data.OntologyShapeCheckOutcome.NOT_MAPPED;
import static org.openmetadata.schema.api.data.OntologyShapePart.CLASS;
import static org.openmetadata.schema.api.data.OntologyShapePart.DATATYPE;
import static org.openmetadata.schema.api.data.OntologyShapePart.IN;
import static org.openmetadata.schema.api.data.OntologyShapePart.MAX_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.MIN_COUNT;
import static org.openmetadata.schema.api.data.OntologyShapePart.PATTERN;
import static org.openmetadata.schema.api.data.OntologyShapePart.RANGE;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.RELEASE;
import static org.openmetadata.schema.type.OntologyRowFilterOperator.NOT_EQUALS;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyAxiom;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.data.OntologyShapeCheckOutcome;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposal;
import org.openmetadata.schema.api.data.OntologyShapeCheckProposalState;
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyExpression;
import org.openmetadata.schema.type.OntologyExpressionKind;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;

/**
 * What {@code GET /v1/ontologyConcepts/{id}/shapeChecks} answers for each outcome: a test with its
 * statement, a part that the mapping holds, a property with no binding, a part with no exact test,
 * and the version that a request names.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckAnswerIT extends BaseOntologyApprovalIT {
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
  private static final String TABLE_LINK = "<#E::table::%s>";
  private static final String POSTGRES = "postgres";

  /** One table whose declared key is its subject key, so each row is one record. */
  private static final Shape ACCOUNTS =
      mapping(
          "accounts",
          List.of(
              table(
                  "accounts", List.of(integer("id"), text("email"), text("nick"), integer("age")))),
          List.of("Account"),
          List.of(
              data("accountNo", "Account"),
              data("accountEmail", "Account"),
              data("accountNick", "Account"),
              data("accountAge", "Account"),
              data("accountNote", "Account")),
          identityTable(
              "Account",
              "accounts",
              List.of("id"),
              null,
              bound("accountNo", "id"),
              bound("accountEmail", "email"),
              bound("accountNick", "nick"),
              bound("accountAge", "age")));

  /** The accounts table and the shape of its class, as the parts of an answer name them. */
  private record Accounts(OntologyShapeFixture fixture, OntologyShape shape) {
    private String tableName() {
      return fixture.table("accounts").getFullyQualifiedName();
    }

    private OntologyShapeCheckBinding binding() {
      return read(fixture, "Account", "accounts", 1L);
    }

    /** A test of the table, with the list of keys that its statement counts. */
    OntologyShapeCheck test(final String column, final String count) {
      return new OntologyShapeCheck()
          .withTable(reference(fixture, "accounts"))
          .withColumns(List.of(List.of(column)))
          .withReadBindings(List.of(binding()))
          .withProposal(
              new OntologyShapeCheckProposal().withState(OntologyShapeCheckProposalState.NONE))
          .withTestDefinition(CUSTOM_SQL)
          .withEntityLink(TABLE_LINK.formatted(tableName()))
          .withParameterValues(countParameters(count))
          .withInspectionQuery(keyList(count));
    }

    /** The statement that counts the accounts whose value in a column breaks {@code test}. */
    String countWhere(final String column, final String test) {
      final String id = fixture.name("id");
      return String.join(
          "\n",
          "SELECT COUNT(*) AS violations",
          "FROM (",
          "  SELECT DISTINCT t0." + id + " AS k0",
          "  FROM " + fixture.from("accounts") + " t0",
          "  WHERE t0." + id + " IS NOT NULL",
          "    AND " + test.replace("{}", "t0." + fixture.name(column)),
          ") c");
    }

    /** The statement that counts the accounts with no value in a column. */
    String countWithout(final String column) {
      final String id = fixture.name("id");
      return String.join(
          "\n",
          "SELECT COUNT(*) AS violations",
          "FROM (",
          "  SELECT k.k0",
          "  FROM (",
          "    SELECT DISTINCT t0." + id + " AS k0, t0." + fixture.name(column) + " AS v0",
          "    FROM " + fixture.from("accounts") + " t0",
          "    WHERE t0." + id + " IS NOT NULL",
          "  ) k",
          "  GROUP BY k.k0",
          "  HAVING SUM(CASE WHEN k.v0 IS NOT NULL THEN 1 ELSE 0 END) < 1",
          ") c");
    }

    /** A part that one test checks, which takes its name from what it checks. */
    OntologyCheckedPart checked(
        final String constraint, final OntologyShapePart part, final OntologyShapeCheck test) {
      final List<String> column = test.getColumns().getFirst();
      return entry(part, CHECK)
          .withChecks(
              List.of(test.withIdentity(identity(shape, constraint, part, binding(), column))));
    }

    OntologyCheckedConstraint constraint(
        final String id, final String property, final OntologyCheckedPart... parts) {
      return new OntologyCheckedConstraint()
          .withId(id)
          .withPath(fixture.property(property).getIri())
          .withParts(List.of(parts));
    }
  }

  private static OntologyCheckedPart entry(
      final OntologyShapePart part, final OntologyShapeCheckOutcome outcome) {
    return new OntologyCheckedPart().withPart(part).withOutcome(outcome);
  }

  private static OntologyShapeCheckOutcome outcome(
      final OntologyShapeChecks checks, final String constraint, final OntologyShapePart part) {
    return part(checks, constraint, part).getOutcome();
  }

  private static OntologyShapeCheckReason reason(
      final OntologyShapeChecks checks, final String constraint, final OntologyShapePart part) {
    return part(checks, constraint, part).getReason();
  }

  @Test
  void aTableWhoseRowsAreItsRecordsGetsAStatementForEveryCheckToo(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "accounts");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, ACCOUNTS).withRows()) {
      fixture.bindAll();
      fixture.property("accountNote");
      declareKey(fixture, "accounts", List.of("id"), "email");
      final boolean postgres = POSTGRES.equals(fixture.family());
      final OntologyConcept account = fixture.type("Account");
      final Accounts accounts =
          new Accounts(
              fixture,
              declare(
                  ontology,
                  fixture,
                  "AccountShape",
                  "Account",
                  on(fixture, "no-required", "accountNo").withMinCount(1),
                  on(fixture, "email-count", "accountEmail").withMinCount(1).withMaxCount(1),
                  on(fixture, "email-listed", "accountEmail").withIn(literals("a", "b")),
                  on(fixture, "nick-listed", "accountNick").withIn(literals("x")),
                  on(fixture, "nick-pattern", "accountNick").withPattern("^[0-9]{3}$"),
                  on(fixture, "age-range", "accountAge")
                      .withDatatypeIri(URI.create(XSD + "integer"))
                      .withMinInclusive(limit("0"))
                      .withMaxInclusive(limit("120")),
                  on(fixture, "email-type", "accountEmail")
                      .withDatatypeIri(URI.create(XSD + "date")),
                  on(fixture, "note-required", "accountNote").withMinCount(1),
                  on(fixture, "nick-class", "accountNick").withClassIri(account.getIri())));
      final OntologyCheckedPart requiredPart =
          accounts.checked(
              "email-count", MIN_COUNT, accounts.test("email", accounts.countWithout("email")));
      final OntologyCheckedPart emailListedPart =
          accounts.checked(
              "email-listed",
              IN,
              accounts.test("email", accounts.countWhere("email", "{} NOT IN ('a', 'b')")));
      final OntologyCheckedPart nickListedPart =
          accounts.checked(
              "nick-listed",
              IN,
              accounts.test("nick", accounts.countWhere("nick", "{} NOT IN ('x')")));
      // A pattern is matched on Postgres only, and no other engine gets a statement for one.
      final OntologyCheckedPart matched =
          postgres
              ? accounts.checked(
                  "nick-pattern",
                  PATTERN,
                  accounts.test(
                      "nick",
                      accounts.countWhere(
                          "nick", "NOT (CAST({} AS text) COLLATE \"C\" ~ '^[0-9]{3}$')")))
              : entry(PATTERN, NOT_ENFORCEABLE)
                  .withReason(OntologyShapeCheckReason.ENGINE_NOT_SUPPORTED);
      final OntologyCheckedPart rangedPart =
          accounts.checked(
              "age-range",
              RANGE,
              accounts.test("age", accounts.countWhere("age", "({} < 0 OR {} > 120)")));
      final List<OntologyCheckedConstraint> constraints =
          List.of(
              accounts.constraint("no-required", "accountNo", entry(MIN_COUNT, HELD_BY_MAPPING)),
              accounts.constraint(
                  "email-count", "accountEmail", requiredPart, entry(MAX_COUNT, HELD_BY_MAPPING)),
              accounts.constraint("email-listed", "accountEmail", emailListedPart),
              accounts.constraint("nick-listed", "accountNick", nickListedPart),
              accounts.constraint("nick-pattern", "accountNick", matched),
              accounts.constraint(
                  "age-range", "accountAge", entry(DATATYPE, HELD_BY_MAPPING), rangedPart),
              accounts.constraint(
                  "email-type",
                  "accountEmail",
                  entry(DATATYPE, NOT_ENFORCEABLE)
                      .withReason(OntologyShapeCheckReason.DATATYPE_MISMATCH)),
              accounts.constraint("note-required", "accountNote", entry(MIN_COUNT, NOT_MAPPED)),
              accounts.constraint(
                  "nick-class",
                  "accountNick",
                  entry(CLASS, NOT_ENFORCEABLE)
                      .withReason(OntologyShapeCheckReason.NOT_A_RELATION)));
      final OntologyShapeChecks expected =
          new OntologyShapeChecks()
              .withConceptId(account.getId())
              .withClassIri(account.getIri())
              .withVersion(
                  new OntologyStatementVersionRead()
                      .withKind(DRAFT)
                      .withWorkingRevision(
                          admin().ontologies().state(ontology.getId()).getWorkingRevision()))
              .withShapes(
                  List.of(
                      new OntologyCheckedShape()
                          .withId(accounts.shape().getId())
                          .withName("AccountShape")
                          .withSeverity(OntologyShapeSeverity.VIOLATION)
                          .withConstraints(constraints)));

      assertEquals(
          JsonUtils.readTree(JsonUtils.pojoToJson(expected)),
          JsonUtils.readTree(answer(admin(), account, DRAFT)));

      // The table has no row yet, and a statement counts nothing on an empty table.
      final OntologyShapeChecks checks = checks(admin(), account, DRAFT);
      final OntologyShapeCheck required = check(checks, "email-count", MIN_COUNT);
      final OntologyShapeCheck emailListed = check(checks, "email-listed", IN);
      final OntologyShapeCheck nickListed = check(checks, "nick-listed", IN);
      final OntologyShapeCheck ranged = check(checks, "age-range", RANGE);
      final List<OntologyShapeCheck> run = List.of(required, emailListed, nickListed, ranged);
      run.forEach(check -> assertCounts("0", List.of(), check));

      // Account 2 has no nick, and a null breaks no list.
      addRows(fixture, "accounts", row(1, "a", "x", 10), row(2, "b", null, 120));
      run.forEach(check -> assertCounts("0", List.of(), check));

      // One account breaks each part. The catalog says that email holds no null and that id is
      // the key, and the table holds a null email and a row with no id all the same.
      addRows(
          fixture,
          "accounts",
          row(3, null, "x", 30),
          row(4, "c", "x", 40),
          row(5, "a", "y", 50),
          row(6, "a", "x", 121),
          row(null, "c", "y", 500));
      assertCounts("1", List.of(List.of("3")), required);
      assertCounts("1", List.of(List.of("4")), emailListed);
      assertCounts("1", List.of(List.of("5")), nickListed);
      assertCounts("1", List.of(List.of("6")), ranged);
      if (postgres) {
        // Account 2 has no nick and account 8 has one of three digits.
        addRows(fixture, "accounts", row(7, "a", "12x", 1), row(8, "a", "123", 1));
        assertCounts(
            "6",
            List.of(
                List.of("1"), List.of("3"), List.of("4"), List.of("5"), List.of("6"), List.of("7")),
            check(checks, "nick-pattern", PATTERN));
      }
    }
  }

  @Test
  void aSubclassOnTheFilteredTableOfTheNamedClassLeavesNoExactTest(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "subclass");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, PARTIES)) {
      fixture.bindAll();
      declare(
          ontology,
          fixture,
          "OrderShape",
          "Order",
          on(fixture, "placed-by", "placedBy").withClassIri(fixture.type("Person").getIri()));
      assertEquals(
          CHECK, outcome(checks(admin(), fixture.type("Order"), DRAFT), "placed-by", CLASS));

      final OntologyAxiom subclass =
          admin()
              .ontologyAxioms()
              .create(
                  new CreateOntologyAxiom()
                      .withName("organizationIsPerson")
                      .withDisplayName("organizationIsPerson")
                      .withDescription("An organization is a person before the law")
                      .withOntology(ontology.getFullyQualifiedName())
                      .withAxiomType(OntologyAxiomType.SUBCLASS_OF)
                      .withSubjectIri(fixture.type("Organization").getIri())
                      .withProvenance(RelationProvenance.MANUAL)
                      .withExpressions(
                          List.of(
                              new OntologyExpression()
                                  .withKind(OntologyExpressionKind.NAMED_CLASS)
                                  .withClassIri(fixture.type("Person").getIri()))));
      final OntologyShapeChecks drafted = checks(admin(), fixture.type("Order"), DRAFT);
      assertEquals(NOT_ENFORCEABLE, outcome(drafted, "placed-by", CLASS));
      assertEquals(
          OntologyShapeCheckReason.SUBCLASS_ON_JOIN_TABLE, reason(drafted, "placed-by", CLASS));
      assertNull(part(drafted, "placed-by", CLASS).getChecks());

      activate(ns, ontology);
      admin().ontologyAxioms().delete(subclass.getId().toString());

      // The release still holds the subclass step that the draft lost.
      assertEquals(
          OntologyShapeCheckReason.SUBCLASS_ON_JOIN_TABLE,
          reason(checks(admin(), fixture.type("Order"), RELEASE), "placed-by", CLASS));
      assertEquals(
          CHECK, outcome(checks(admin(), fixture.type("Order"), DRAFT), "placed-by", CLASS));
    }
  }

  @Test
  void aCrowdOnOneFilteredTableOfADraftDoesNotHideASubclassOnAnotherFromTheCap(
      final TestNamespace ns) {
    assertBothClassPartsShareTheirTables(ns, DRAFT);
  }

  @Test
  void aCrowdOnOneFilteredTableOfAReleaseDoesNotHideASubclassOnAnotherFromTheCap(
      final TestNamespace ns) {
    assertBothClassPartsShareTheirTables(ns, RELEASE);
  }

  /**
   * Target0's table holds 101 identity bindings of classes that are no subclass of it, which is one
   * more than the cap. Target1's table holds one subclass of Target1. A cap that counted both tables
   * together would leave one of them unread and answer {@code check} for its class.
   */
  private static void assertBothClassPartsShareTheirTables(
      final TestNamespace ns, final OntologyStatementVersion version) {
    final String name = "cap" + version.value();
    final Ontology ontology = createOntology(ns, name);
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(
            ns, ontology, targets(name, 2, new FilterSpec("title", NOT_EQUALS, "x")))) {
      fixture.bindAll();
      for (int crowd = 0; crowd < 101; crowd++) {
        sharesTable(fixture, "Crowd" + crowd, name + "_targets0");
      }
      sharesTable(fixture, "Sub1", name + "_targets1");
      subclassOf(ontology, fixture.type("Sub1"), fixture.type("Target1"));
      declare(
          ontology,
          fixture,
          "Targets",
          "Order",
          on(fixture, "class0", "reaches0").withClassIri(fixture.type("Target0").getIri()),
          on(fixture, "class1", "reaches1").withClassIri(fixture.type("Target1").getIri()));
      if (version == RELEASE) {
        activate(ns, ontology);
      }
      final OntologyShapeChecks answered = checks(admin(), fixture.type("Order"), version);

      for (final String constraint : List.of("class0", "class1")) {
        assertEquals(NOT_ENFORCEABLE, outcome(answered, constraint, CLASS), constraint);
        assertEquals(
            OntologyShapeCheckReason.SUBCLASS_ON_JOIN_TABLE,
            reason(answered, constraint, CLASS),
            constraint);
      }
    }
  }

  private static void sharesTable(
      final OntologyShapeFixture fixture, final String type, final String table) {
    fixture.bind(
        new BindingSpec(
            type, table, OntologyBindingRole.IDENTITY, List.of("sku"), null, List.of()));
  }

  private static void subclassOf(
      final Ontology ontology, final OntologyConcept child, final OntologyConcept parent) {
    admin()
        .ontologyAxioms()
        .create(
            new CreateOntologyAxiom()
                .withName(child.getName() + "Is" + parent.getName())
                .withDisplayName(child.getName() + "Is" + parent.getName())
                .withDescription("A subclass step of a class that shares a table")
                .withOntology(ontology.getFullyQualifiedName())
                .withAxiomType(OntologyAxiomType.SUBCLASS_OF)
                .withSubjectIri(child.getIri())
                .withProvenance(RelationProvenance.MANUAL)
                .withExpressions(
                    List.of(
                        new OntologyExpression()
                            .withKind(OntologyExpressionKind.NAMED_CLASS)
                            .withClassIri(parent.getIri()))));
  }

  @Test
  void aRelationBoundOnlyOnItsInverseIsNotEnforceableFromThisSide(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "inverse");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, PARTIES)) {
      fixture.bindAll();
      final OntologyProperty places =
          admin()
              .ontologyProperties()
              .create(
                  new CreateOntologyProperty()
                      .withName("places")
                      .withIri(PARTIES.iri("places"))
                      .withOntology(ontology.getFullyQualifiedName())
                      .withKind(OntologyPropertyKind.OBJECT)
                      .withDomain(List.of(fixture.type("Person").getIri()))
                      .withRange(List.of(fixture.type("Order").getIri()))
                      .withInverse(fixture.property("placedBy").getIri()));
      declare(
          ontology,
          fixture,
          "PersonShape",
          "Person",
          new OntologyShapeConstraint()
              .withId("places")
              .withPath(places.getIri())
              .withMinCount(1)
              .withMaxCount(5),
          new OntologyShapeConstraint()
              .withId("unknown")
              .withPath(PARTIES.iri("neverDeclared"))
              .withMinCount(1));

      final OntologyShapeChecks checks = checks(admin(), fixture.type("Person"), DRAFT);

      assertEquals(NOT_ENFORCEABLE, outcome(checks, "places", MIN_COUNT));
      assertEquals(OntologyShapeCheckReason.BOUND_ON_INVERSE, reason(checks, "places", MIN_COUNT));
      assertEquals(OntologyShapeCheckReason.BOUND_ON_INVERSE, reason(checks, "places", MAX_COUNT));
      assertEquals(NOT_MAPPED, outcome(checks, "unknown", MIN_COUNT));
    }
  }

  @Test
  void anAnswerReadsTheVersionThatItsRequestNames(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "versions");
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, MEMBERS)) {
      fixture.bindAll();
      final OntologyShape released =
          declare(
              ontology,
              fixture,
              "ReleasedShape",
              "Member",
              on(fixture, "email-required", "memberEmail").withMinCount(1));
      final OntologyRelease release = current(activate(ns, ontology));
      declare(
          ontology,
          fixture,
          "DraftedShape",
          "Member",
          on(fixture, "age-range", "memberAge").withMinInclusive(limit("0")));
      final OntologyConcept later = fixture.type("Later");
      final String lacks =
          "Class https://example.org/members#Later is not in the active release of ontology "
              + ontology.getFullyQualifiedName();

      final OntologyShapeChecks byDefault = checks(admin(), fixture.type("Member"), null);
      final OntologyShapeChecks drafted = checks(admin(), fixture.type("Member"), DRAFT);

      assertEquals(
          new OntologyStatementVersionRead()
              .withKind(RELEASE)
              .withReleaseId(release.getId())
              .withReleaseRevision(release.getReleaseRevision())
              .withSemanticVersion(release.getSemanticVersion()),
          byDefault.getVersion());
      assertEquals(
          List.of(released.getId()),
          byDefault.getShapes().stream().map(OntologyCheckedShape::getId).toList());
      assertEquals(
          OntologyShapeCheckFixtures.withoutProposals(byDefault),
          OntologyShapeCheckFixtures.withoutProposals(
              checks(admin(), fixture.type("Member"), RELEASE)));
      assertEquals(DRAFT, drafted.getVersion().getKind());
      assertEquals(
          List.of("DraftedShape", "ReleasedShape"),
          drafted.getShapes().stream().map(OntologyCheckedShape::getName).toList());
      assertRefused(404, lacks, () -> checks(admin(), later, RELEASE));
      assertEquals(List.of(), checks(admin(), later, DRAFT).getShapes());
      assertStatus(
          400,
          () ->
              admin()
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.GET,
                      "/v1/ontologyConcepts/"
                          + fixture.type("Member").getId()
                          + "/shapeChecks?version=latest",
                      null));
    }
  }
}

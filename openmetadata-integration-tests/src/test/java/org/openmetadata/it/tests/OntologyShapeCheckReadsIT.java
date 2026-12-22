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
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.bound;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.checks;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.contributing;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.data;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declare;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.declareKey;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.identityTable;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.integer;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.joined;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.limit;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.literals;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.mapping;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.on;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.part;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.relation;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.table;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.targets;
import static org.openmetadata.it.tests.OntologyShapeCheckFixtures.text;
import static org.openmetadata.schema.api.data.OntologyShapeCheckReason.SUBCLASS_ON_JOIN_TABLE;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.DRAFT;
import static org.openmetadata.schema.api.data.OntologyStatementVersion.RELEASE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyAxiom;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.data.OntologyShapeCheckOutcome;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyExpression;
import org.openmetadata.schema.type.OntologyExpressionKind;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CachedReadBundle;
import org.openmetadata.service.cache.CachedRelationshipDao;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.ontology.OntologyCheckReconcileQueue;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyMappingShapes.TableSpec;

/**
 * How many statements {@code GET /v1/ontologyConcepts/{id}/shapeChecks} runs. Each kind of input is
 * read once for the answer, and the caller's right to view is checked once for the shapes, once
 * for the properties and once for the tables. So a class with eighty constraints is read in the
 * statements of a class with one, and a class of twelve tables in the statements of one of three.
 * No statement of a request locks the rows it reads.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyShapeCheckReadsIT extends BaseOntologyApprovalIT {
  private static final String SELECT = "select";
  private static final String CONCEPT = "from ontology_concept_entity";
  private static final String SHAPES = "from ontology_shape_entity";
  private static final String PROPERTIES = "from ontology_property_entity";
  private static final String BINDING_ROWS = "from ontology_concept_binding";
  private static final String RELEASE_MEMBERS = "from ontology_release_member";
  private static final String SETTINGS = "from openmetadata_settings";

  /** What a read that locks its rows ends with, on MySQL and on Postgres. */
  private static final List<String> LOCKS =
      List.of(
          " for update",
          " for share",
          " for no key update",
          " for key share",
          " lock in share mode");

  /** Every statement of one read of the draft, as an administrator, and of the active release. */
  private static final int DRAFT_STATEMENTS = 53;

  private static final int RELEASE_STATEMENTS = 62;

  /**
   * The same reads when the identity binding of every class a part names has a row filter. The
   * filter costs one statement that reads the binding rows of all those tables, and the count does
   * not depend on how many classes are named.
   */
  private static final int FILTERED_DRAFT_STATEMENTS = DRAFT_STATEMENTS + 1;

  private static final int FILTERED_RELEASE_STATEMENTS = RELEASE_STATEMENTS + 1;

  /**
   * A draft that finds classes sharing a filtered table reads those classes once and then walks the
   * subclass steps above them, one statement for each level of the hierarchy and one more that finds
   * nothing above the top. A release reads no more, because it is read through its cache.
   */
  private static final int SHARED_AT_DEPTH_ONE_DRAFT_STATEMENTS = FILTERED_DRAFT_STATEMENTS + 3;

  private static final int SHARED_AT_DEPTH_THREE_DRAFT_STATEMENTS = FILTERED_DRAFT_STATEMENTS + 5;

  /**
   * A walk asks for the axioms of a class once. A class that two chains reach is in the frontier of
   * the shorter chain's level, so the longer chain finds it read and the walk stops one level
   * sooner than a single chain of the same depth: the read of the sharing classes and three levels.
   */
  private static final int SHARED_BY_CHAINS_THAT_MEET_DRAFT_STATEMENTS =
      FILTERED_DRAFT_STATEMENTS + 4;

  /**
   * A class that another ontology binds on the table is no candidate. The draft reads the classes
   * that share the table and finds nothing to walk from.
   */
  private static final int SHARED_ONLY_BY_ANOTHER_ONTOLOGY_DRAFT_STATEMENTS =
      FILTERED_DRAFT_STATEMENTS + 1;

  private static final FilterSpec NOT_X =
      new FilterSpec("title", OntologyRowFilterOperator.NOT_EQUALS, "x");

  /** A shape holds at most this many of the constraints that a test declares. */
  private static final int CONSTRAINTS_OF_A_SHAPE = 5;

  /**
   * An order class that binds its identity table, a link table, and one more table for each note
   * property. Its relation arrives at one more table, so the mapping has {@code notes + 3} tables.
   */
  private static Shape orders(final String name, final int notes) {
    final List<TableSpec> tables =
        new ArrayList<>(
            List.of(
                table("orders", List.of(integer("id"), text("channel"))),
                table(
                    "order_items",
                    List.of(integer("order_id"), text("product_sku"), integer("quantity"))),
                table("products", List.of(text("sku"), text("title")))));
    final List<PropertySpec> properties =
        new ArrayList<>(
            List.of(
                data("orderChannel", "Order"),
                data("itemQuantity", "Order"),
                data("productTitle", "Product"),
                relation("contains", "Order", "Product")));
    final List<BindingSpec> bindings =
        new ArrayList<>(
            List.of(
                identityTable(
                    "Order", "orders", List.of("id"), null, bound("orderChannel", "channel")),
                identityTable(
                    "Product", "products", List.of("sku"), null, bound("productTitle", "title")),
                contributing(
                    "Order",
                    "order_items",
                    List.of("order_id"),
                    bound("itemQuantity", "quantity"),
                    joined("contains", "product_sku", "products", "sku"))));
    for (int note = 0; note < notes; note++) {
      tables.add(table("order_notes" + note, List.of(integer("order_id"), text("note"))));
      properties.add(data("orderNote" + note, "Order"));
      bindings.add(
          contributing(
              "Order",
              "order_notes" + note,
              List.of("order_id"),
              bound("orderNote" + note, "note")));
    }
    return mapping(
        name,
        tables,
        List.of("Order", "Product"),
        properties,
        bindings.toArray(BindingSpec[]::new));
  }

  /** Constraints that a shape on {@link #targets} holds, as many as the targets are asked to name. */
  private static final int CONSTRAINTS_ON_TARGETS = 8;

  /**
   * One shape of the order class with eight {@code class} constraints, which name {@code named}
   * distinct classes among them.
   */
  private static void declareClassParts(
      final Ontology ontology, final OntologyShapeFixture fixture, final int named) {
    declare(
        ontology,
        fixture,
        "Targets",
        "Order",
        IntStream.range(0, CONSTRAINTS_ON_TARGETS)
            .mapToObj(
                constraint ->
                    on(fixture, "class" + constraint, "reaches" + constraint % named)
                        .withClassIri(fixture.type("Target" + constraint % named).getIri()))
            .toArray(OntologyShapeConstraint[]::new));
  }

  /** The statements of one request, as the server rendered them. */
  private record Reads(OntologyShapeChecks answer, List<String> statements) {
    long of(final String fragment) {
      return statements.stream().filter(statement -> statement.contains(fragment)).count();
    }

    int constraints() {
      return answer.getShapes().stream().mapToInt(shape -> shape.getConstraints().size()).sum();
    }

    /** The tables that the tests of the answer read, the table a relation arrives at included. */
    Set<UUID> tables() {
      return answer.getShapes().stream()
          .flatMap(shape -> shape.getConstraints().stream())
          .flatMap(constraint -> constraint.getParts().stream())
          .filter(part -> part.getChecks() != null)
          .flatMap(part -> part.getChecks().stream())
          .flatMap(check -> check.getReadBindings().stream())
          .map(OntologyShapeCheckBinding::getAssetId)
          .filter(Objects::nonNull)
          .collect(Collectors.toSet());
    }

    String listed() {
      return String.join("\n", statements);
    }
  }

  /** A statement and the request that issued it. */
  private record Issued(RequestLatencyContext.RequestContext request, String statement) {}

  /**
   * Asks once to fill what the server caches between requests, then records two steady-state reads
   * and keeps the smaller one so an entity cache entry hitting its 30s write TTL right after setup
   * reloads on the first sample without skewing the steady-state statement count.
   */
  private static Reads reads(
      final OntologyShapeFixture fixture, final OntologyStatementVersion version) {
    settleReconcile();
    checks(admin(), fixture.type("Order"), version);
    Reads fewest = sampleReads(fixture, version);
    final Reads second = sampleReads(fixture, version);
    if (second.statements().size() < fewest.statements().size()) {
      fewest = second;
    }
    return fewest;
  }

  private static Reads sampleReads(
      final OntologyShapeFixture fixture, final OntologyStatementVersion version) {
    forgetCachedOwners(fixture.type("Order"));
    final List<Issued> issued = Collections.synchronizedList(new ArrayList<>());
    try (var ignored =
        SqlQueryCounter.forRequests(
            Entity.getJdbi(),
            SELECT,
            SqlQueryCounter.excludingSubjectCacheReloads()
                .and(
                    statement ->
                        issued.add(
                            new Issued(
                                RequestLatencyContext.getContext(),
                                plain(statement.getRenderedSql())))))) {
      final OntologyShapeChecks answer = checks(admin(), fixture.type("Order"), version);
      return new Reads(answer, ofTheRequestThatReadTheBindings(List.copyOf(issued)));
    }
  }

  /**
   * With the Redis cache on, the first ask leaves the class's owners in Redis, in its read bundle
   * and in its owners entry, and the next draft read takes them from there instead of the database.
   * Dropping both makes the counted request read them from the database, as it does without Redis.
   */
  private static void forgetCachedOwners(final OntologyConcept type) {
    final CachedReadBundle bundles = CacheBundle.getCachedReadBundle();
    final CachedRelationshipDao relations = CacheBundle.getCachedRelationshipDao();
    if (bundles != null) {
      bundles.invalidate(Entity.ONTOLOGY_CONCEPT, type.getId());
    }
    if (relations != null) {
      relations.invalidateOwners(Entity.ONTOLOGY_CONCEPT, type.getId());
    }
  }

  /**
   * The statements of the request that read the binding rows. Work that an earlier request left
   * running keeps the context of that request, and it reads no binding. A server setting or user
   * subject context is cached across requests, so a concurrent test invalidating {@code
   * SubjectCache} or a lapsed setting reload before the concept read is not part of the answer.
   */
  private static List<String> ofTheRequestThatReadTheBindings(final List<Issued> issued) {
    return ofTheAnsweringRequest(issued).stream()
        .takeWhile(statement -> !readsProposals(statement))
        .toList();
  }

  private static List<String> ofTheAnsweringRequest(final List<Issued> issued) {
    final RequestLatencyContext.RequestContext answering =
        issued.stream()
            .filter(read -> read.statement().contains(BINDING_ROWS))
            .map(Issued::request)
            .findFirst()
            .orElseThrow();
    return issued.stream()
        .filter(read -> read.request() == answering)
        .map(Issued::statement)
        .filter(statement -> statement.startsWith(SELECT) && !statement.contains(SETTINGS))
        .dropWhile(statement -> !statement.contains(CONCEPT))
        .toList();
  }

  /**
   * The statements the answering request runs from the lookup of the tests and the suggestions of
   * the checks on, which is what it reads for the proposal state of each check.
   */
  private static int statementsAfterTheLookup(final OntologyConcept account) {
    settleReconcile();
    checks(admin(), account, RELEASE);
    final int first = sampleStatementsAfterTheLookup(account);
    final int second = sampleStatementsAfterTheLookup(account);
    return Math.min(first, second);
  }

  private static int sampleStatementsAfterTheLookup(final OntologyConcept account) {
    final List<Issued> issued = Collections.synchronizedList(new ArrayList<>());
    try (var ignored =
        SqlQueryCounter.forRequests(
            Entity.getJdbi(),
            SELECT,
            SqlQueryCounter.excludingSubjectCacheReloads()
                .and(
                    statement ->
                        issued.add(
                            new Issued(
                                RequestLatencyContext.getContext(),
                                plain(statement.getRenderedSql())))))) {
      checks(admin(), account, RELEASE);
    }
    return (int)
        ofTheAnsweringRequest(List.copyOf(issued)).stream()
            .dropWhile(statement -> !readsProposals(statement))
            .count();
  }

  /**
   * One class with {@code constraints} checks on a table with no row, each proposed, or each
   * accepted. The statements after the lookup are the same for any number of checks.
   */
  private static int proposalReads(
      final TestNamespace ns, final int constraints, final boolean accepted) {
    final String size = "proposalReads" + constraints + (accepted ? "a" : "p");
    ns.setMethodId(size);
    final Ontology ontology = createOntology(ns, size);
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, OntologyShapeCheckProposalIT.ACCOUNTS).withRows()) {
      fixture.bindAll();
      declareKey(fixture, "accounts", List.of("id"), "email");
      declare(
          ontology,
          fixture,
          "AccountShape",
          "Account",
          IntStream.range(0, constraints)
              .mapToObj(
                  constraint ->
                      on(fixture, "c" + constraint, "accountEmail")
                          .withIn(literals("v" + constraint)))
              .toArray(OntologyShapeConstraint[]::new));
      OntologyShapeCheckProposalIT.release(ns, ontology);
      final OntologyConcept account = fixture.type("Account");
      assertEquals(constraints, OntologyShapeCheckProposalIT.openTasks(account).size());
      if (accepted) {
        OntologyShapeCheckProposalIT.openTasks(account)
            .forEach(task -> OntologyShapeCheckProposalIT.approve(task.path("id").asText()));
      }
      return statementsAfterTheLookup(account);
    }
  }

  @Test
  void theProposalsOfOneCheckAndOfFortyAreReadInTheSameStatementsWhetherProposedOrAccepted(
      final TestNamespace ns) {
    final List<Integer> counts =
        List.of(
            proposalReads(ns, 1, false),
            proposalReads(ns, 40, false),
            proposalReads(ns, 1, true),
            proposalReads(ns, 40, true));

    assertEquals(counts.getFirst(), counts.get(1), counts.toString());
    assertEquals(counts.get(2), counts.get(3), counts.toString());
    // An accepted check's test case is read with the reviewers its suite passes down. With Redis
    // on, the suite table's service and one relationship of it come from the cache.
    final int accepted = CacheBundle.getCachedReadBundle() == null ? 53 : 51;
    assertEquals(List.of(5, 5, accepted, accepted), counts);
  }

  /**
   * The first statement of the lookup of the tests and the suggestions of the checks. It comes
   * after the compile and is what the rest of the request reads for each proposal it finds.
   */
  private static boolean readsProposals(final String statement) {
    return statement.contains(" from test_case ") || statement.contains(" from task_entity ");
  }

  /** The reconcile that an activation starts reads the same rows, so a count waits for it. */
  private static void settleReconcile() {
    try {
      assertTrue(
          OntologyCheckReconcileQueue.instance()
              .awaitIdle(120, java.util.concurrent.TimeUnit.SECONDS));
    } catch (final InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  /** A statement in lower case, without the comment that names its method and on one line. */
  private static String plain(final String rendered) {
    return rendered
        .replaceAll("/\\*.*?\\*/", " ")
        .replaceAll("\\s+", " ")
        .trim()
        .toLowerCase(Locale.ROOT);
  }

  /**
   * Every constraint that a shape of a test can hold: seven on the three tables that every mapping
   * has, and two on each note table. Between them they rest on every table of the mapping.
   */
  private static List<OntologyShapeConstraint> stated(
      final OntologyShapeFixture fixture, final int notes) {
    final List<OntologyShapeConstraint> stated =
        new ArrayList<>(
            List.of(
                on(fixture, "product", "contains").withClassIri(fixture.type("Product").getIri()),
                on(fixture, "channel", "orderChannel").withIn(literals("web", "store")),
                on(fixture, "quantity", "itemQuantity").withMinInclusive(limit("1")),
                on(fixture, "some", "contains").withMinCount(1),
                on(fixture, "one", "contains").withMaxCount(1),
                on(fixture, "channelOnce", "orderChannel").withMaxCount(1),
                on(fixture, "quantityRequired", "itemQuantity").withMinCount(1)));
    for (int note = 0; note < notes; note++) {
      stated.add(on(fixture, "note" + note, "orderNote" + note).withMinCount(1));
      stated.add(
          on(fixture, "noteListed" + note, "orderNote" + note).withIn(literals("new", "gift")));
    }
    return stated;
  }

  /**
   * Declares shapes of the order class until it has {@code upTo} constraints, given that it has
   * {@code already}. Constraint {@code n} of the class is constraint {@code n} of {@link #stated},
   * which starts again when it runs out.
   */
  private static void declareUpTo(
      final Ontology ontology,
      final OntologyShapeFixture fixture,
      final int notes,
      final int already,
      final int upTo) {
    final List<OntologyShapeConstraint> stated = stated(fixture, notes);
    for (int first = already; first < upTo; first += CONSTRAINTS_OF_A_SHAPE) {
      final OntologyShapeConstraint[] held =
          IntStream.range(first, Math.min(first + CONSTRAINTS_OF_A_SHAPE, upTo))
              .mapToObj(constraint -> stated.get(constraint % stated.size()))
              .toArray(OntologyShapeConstraint[]::new);
      declare(ontology, fixture, "Shape" + first, "Order", held);
    }
  }

  private static List<Integer> sizes(final Reads reads) {
    return List.of(reads.answer().getShapes().size(), reads.constraints(), reads.tables().size());
  }

  @Test
  void aDraftOfSixTablesIsReadInTheSameStatementsForOneFortyAndEightyConstraints(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns, "shapeReads");
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, orders("sixTables", 3))) {
      fixture.bindAll();
      declareUpTo(ontology, fixture, 3, 0, 1);
      final Reads one = reads(fixture, DRAFT);
      declareUpTo(ontology, fixture, 3, 1, 40);
      final Reads forty = reads(fixture, DRAFT);
      declareUpTo(ontology, fixture, 3, 40, 80);
      final Reads eighty = reads(fixture, DRAFT);

      assertEquals(List.of(1, 1, 3), sizes(one));
      assertEquals(List.of(9, 40, 6), sizes(forty));
      assertEquals(List.of(17, 80, 6), sizes(eighty));
      assertEquals(
          List.of(DRAFT_STATEMENTS, DRAFT_STATEMENTS, DRAFT_STATEMENTS),
          List.of(one.statements().size(), forty.statements().size(), eighty.statements().size()),
          eighty::listed);
      assertDraftReads(one);
      assertDraftReads(eighty);
    }
  }

  @Test
  void aDraftOfThreeTablesWithFortyConstraintsIsReadInTheStatementsOfAnyDraft(
      final TestNamespace ns) {
    final Reads three = drafted(ns, "threeTables", 0, 40);

    assertEquals(List.of(8, 40, 3), sizes(three));
    assertEquals(DRAFT_STATEMENTS, three.statements().size(), three::listed);
    assertDraftReads(three);
  }

  @Test
  void aDraftOfTwelveTablesWithFortyConstraintsIsReadInTheStatementsOfAnyDraft(
      final TestNamespace ns) {
    final Reads twelve = drafted(ns, "twelveTables", 9, 40);

    assertEquals(List.of(8, 40, 12), sizes(twelve));
    assertEquals(DRAFT_STATEMENTS, twelve.statements().size(), twelve::listed);
    assertDraftReads(twelve);
  }

  @Test
  void aReleaseOfSixTablesWithOneConstraintIsReadInTheStatementsOfAnyRelease(
      final TestNamespace ns) {
    final Reads one = released(ns, "sixTables", 3, 1);

    assertEquals(List.of(1, 1, 3), sizes(one));
    assertReleaseReads(one);
  }

  @Test
  void aReleaseOfSixTablesWithFortyConstraintsIsReadInTheStatementsOfAnyRelease(
      final TestNamespace ns) {
    final Reads forty = released(ns, "sixTables", 3, 40);

    assertEquals(List.of(8, 40, 6), sizes(forty));
    assertReleaseReads(forty);
  }

  @Test
  void aReleaseOfSixTablesWithEightyConstraintsIsReadInTheStatementsOfAnyRelease(
      final TestNamespace ns) {
    final Reads eighty = released(ns, "sixTables", 3, 80);

    assertEquals(List.of(16, 80, 6), sizes(eighty));
    assertReleaseReads(eighty);
  }

  @Test
  void aReleaseOfThreeTablesWithFortyConstraintsIsReadInTheStatementsOfAnyRelease(
      final TestNamespace ns) {
    final Reads three = released(ns, "threeTables", 0, 40);

    assertEquals(List.of(8, 40, 3), sizes(three));
    assertReleaseReads(three);
  }

  @Test
  void aReleaseOfTwelveTablesWithFortyConstraintsIsReadInTheStatementsOfAnyRelease(
      final TestNamespace ns) {
    final Reads twelve = released(ns, "twelveTables", 9, 40);

    assertEquals(List.of(8, 40, 12), sizes(twelve));
    assertReleaseReads(twelve);
  }

  @Test
  void aDraftWhoseClassPartsNameOneClassIsReadInTheStatementsOfEight(final TestNamespace ns) {
    final Reads one = classParts(ns, "oneTarget", 1, DRAFT);

    assertEquals(List.of(1, 8, 3), sizes(one));
    assertEquals(DRAFT_STATEMENTS, one.statements().size(), one::listed);
    assertDraftReads(one);
  }

  @Test
  void aDraftWhoseClassPartsNameEightClassesIsReadInTheStatementsOfOne(final TestNamespace ns) {
    final Reads eight = classParts(ns, "eightTargets", 8, DRAFT);

    assertEquals(List.of(1, 8, 17), sizes(eight));
    assertEquals(DRAFT_STATEMENTS, eight.statements().size(), eight::listed);
    assertDraftReads(eight);
  }

  @Test
  void aReleaseWhoseClassPartsNameOneClassIsReadInTheStatementsOfEight(final TestNamespace ns) {
    final Reads one = classParts(ns, "oneTarget", 1, RELEASE);

    assertEquals(List.of(1, 8, 3), sizes(one));
    assertReleaseReads(one, RELEASE_STATEMENTS);
  }

  @Test
  void aReleaseWhoseClassPartsNameEightClassesIsReadInTheStatementsOfOne(final TestNamespace ns) {
    final Reads eight = classParts(ns, "eightTargets", 8, RELEASE);

    assertEquals(List.of(1, 8, 17), sizes(eight));
    assertReleaseReads(eight, RELEASE_STATEMENTS);
  }

  @Test
  void aDraftWhoseFilteredClassPartsNameOneClassIsReadInTheStatementsOfEight(
      final TestNamespace ns) {
    final Reads one = classParts(ns, "oneFiltered", 1, DRAFT, NOT_X);

    assertEquals(List.of(1, 8, 3), sizes(one));
    assertEquals(FILTERED_DRAFT_STATEMENTS, one.statements().size(), one::listed);
    assertDraftReads(one, 3);
  }

  @Test
  void aDraftWhoseFilteredClassPartsNameEightClassesIsReadInTheStatementsOfOne(
      final TestNamespace ns) {
    final Reads eight = classParts(ns, "eightFiltered", 8, DRAFT, NOT_X);

    assertEquals(List.of(1, 8, 17), sizes(eight));
    assertEquals(FILTERED_DRAFT_STATEMENTS, eight.statements().size(), eight::listed);
    assertDraftReads(eight, 3);
  }

  @Test
  void aReleaseWhoseFilteredClassPartsNameOneClassIsReadInTheStatementsOfEight(
      final TestNamespace ns) {
    final Reads one = classParts(ns, "oneFiltered", 1, RELEASE, NOT_X);

    assertEquals(List.of(1, 8, 3), sizes(one));
    assertReleaseReads(one, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aReleaseWhoseFilteredClassPartsNameEightClassesIsReadInTheStatementsOfOne(
      final TestNamespace ns) {
    final Reads eight = classParts(ns, "eightFiltered", 8, RELEASE, NOT_X);

    assertEquals(List.of(1, 8, 17), sizes(eight));
    assertReleaseReads(eight, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aDraftWithNoClassOnTheFilteredTableReadsNoSubclassStep(final TestNamespace ns) {
    final Reads none = sharing(ns, "none", 0, 1, true, DRAFT);

    assertEquals(FILTERED_DRAFT_STATEMENTS, none.statements().size(), none::listed);
    assertEquals(OntologyShapeCheckOutcome.CHECK, classPart(none).getOutcome());
    assertDraftReads(none, 3);
  }

  @Test
  void aDraftWithOneSharingClassOneStepBelowTheNamedClassWalksOneLevelAndASecond(
      final TestNamespace ns) {
    final Reads one = sharing(ns, "oneBelow", 1, 1, true, DRAFT);

    assertEquals(SHARED_AT_DEPTH_ONE_DRAFT_STATEMENTS, one.statements().size(), one::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(one).getReason());
    assertDraftReads(one, 3);
  }

  @Test
  void aDraftWithOneSharingClassThreeStepsBelowTheNamedClassWalksThreeLevelsAndASecond(
      final TestNamespace ns) {
    final Reads one = sharing(ns, "oneDeep", 1, 3, true, DRAFT);

    assertEquals(SHARED_AT_DEPTH_THREE_DRAFT_STATEMENTS, one.statements().size(), one::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(one).getReason());
    assertDraftReads(one, 3);
  }

  @Test
  void aDraftWithEightSharingClassesOneStepDeepIsReadInTheStatementsOfOne(final TestNamespace ns) {
    final Reads eight = sharing(ns, "eightBelow", 8, 1, true, DRAFT);

    assertEquals(SHARED_AT_DEPTH_ONE_DRAFT_STATEMENTS, eight.statements().size(), eight::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(eight).getReason());
    assertDraftReads(eight, 3);
  }

  @Test
  void aDraftWithEightSharingClassesThreeStepsDeepIsReadInTheStatementsOfOne(
      final TestNamespace ns) {
    final Reads eight = sharing(ns, "eightDeep", 8, 3, true, DRAFT);

    assertEquals(SHARED_AT_DEPTH_THREE_DRAFT_STATEMENTS, eight.statements().size(), eight::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(eight).getReason());
    assertDraftReads(eight, 3);
  }

  @Test
  void aDraftWhoseSharingClassesReachAnotherClassStillWalksThemInOneStatementPerLevel(
      final TestNamespace ns) {
    final Reads eight = sharing(ns, "eightElsewhere", 8, 3, false, DRAFT);

    assertEquals(SHARED_AT_DEPTH_THREE_DRAFT_STATEMENTS, eight.statements().size(), eight::listed);
    assertEquals(OntologyShapeCheckOutcome.CHECK, classPart(eight).getOutcome());
    assertDraftReads(eight, 3);
  }

  @Test
  void aDraftWithOneSharingClassThatReachesAnotherClassAnswersWithATest(final TestNamespace ns) {
    final Reads one = sharing(ns, "oneElsewhere", 1, 1, false, DRAFT);

    assertEquals(SHARED_AT_DEPTH_ONE_DRAFT_STATEMENTS, one.statements().size(), one::listed);
    assertEquals(OntologyShapeCheckOutcome.CHECK, classPart(one).getOutcome());
  }

  /**
   * The sharing class is a subclass of Product directly and also through two more classes. The
   * class that both chains reach is asked for once, so the walk reads three levels.
   */
  @Test
  void aDraftWhoseSharingClassReachesTheNamedClassDirectlyAndThroughALongerChainReadsEachClassOnce(
      final TestNamespace ns) {
    final Reads meeting =
        sharedBy(
            ns,
            "directAndLonger",
            DRAFT,
            (ontology, fixture) -> {
              final OntologyConcept sharer = sharesTable(fixture, "Sharer", "products");
              subclassOf(ontology, sharer, fixture.type("Product"));
              subclassOf(ontology, sharer, fixture.type("LongerOne"));
              subclassOf(ontology, fixture.type("LongerOne"), fixture.type("LongerTwo"));
              subclassOf(ontology, fixture.type("LongerTwo"), fixture.type("Product"));
            });

    assertEquals(
        SHARED_BY_CHAINS_THAT_MEET_DRAFT_STATEMENTS, meeting.statements().size(), meeting::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(meeting).getReason());
    assertDraftReads(meeting, 3);
  }

  /**
   * The sharing class has two named parents. The one that the walk reads first leads away from the
   * named class, and only the second leads to it. The axioms are read by name, so the first is the
   * one whose name sorts first.
   */
  @Test
  void aDraftWhoseSharingClassReachesTheNamedClassOnlyThroughItsSecondParentWalksBothParents(
      final TestNamespace ns) {
    final Reads second =
        sharedBy(
            ns,
            "secondParent",
            DRAFT,
            (ontology, fixture) -> {
              final OntologyConcept sharer = sharesTable(fixture, "Sharer", "products");
              subclassOf(ontology, sharer, fixture.type("FirstParent"));
              subclassOf(ontology, sharer, fixture.type("SecondParent"));
              subclassOf(ontology, fixture.type("FirstParent"), fixture.type("Elsewhere"));
              subclassOf(ontology, fixture.type("SecondParent"), fixture.type("Product"));
            });

    assertEquals(
        SHARED_BY_CHAINS_THAT_MEET_DRAFT_STATEMENTS, second.statements().size(), second::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(second).getReason());
    assertDraftReads(second, 3);
  }

  /**
   * The same two parents with the order reversed: the parent that leads to the named class has the
   * axiom whose name sorts first, so it is read first and the dead end second. The answer and the
   * statements are those of the case above, whichever parent is read first.
   */
  @Test
  void aDraftWhoseSharingClassReachesTheNamedClassThroughItsFirstParentAlsoWalksBothParents(
      final TestNamespace ns) {
    final Reads first =
        sharedBy(
            ns,
            "firstParent",
            DRAFT,
            (ontology, fixture) -> {
              final OntologyConcept sharer = sharesTable(fixture, "Sharer", "products");
              subclassOf(ontology, sharer, fixture.type("AParent"));
              subclassOf(ontology, sharer, fixture.type("BParent"));
              subclassOf(ontology, fixture.type("AParent"), fixture.type("Product"));
              subclassOf(ontology, fixture.type("BParent"), fixture.type("Elsewhere"));
            });

    assertEquals(
        SHARED_BY_CHAINS_THAT_MEET_DRAFT_STATEMENTS, first.statements().size(), first::listed);
    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(first).getReason());
    assertDraftReads(first, 3);
  }

  /**
   * A class of another ontology has the IRI of a subclass of Product and binds the filtered table.
   * It is no candidate, so the class part is checked.
   */
  @Test
  void aDraftWhoseFilteredTableIsSharedOnlyByAClassOfAnotherOntologyChecksTheClassPart(
      final TestNamespace ns) {
    final Reads foreign =
        sharedBy(
            ns,
            "foreign",
            DRAFT,
            (ontology, fixture) -> {
              final OntologyConcept near = fixture.type("Near");
              subclassOf(ontology, near, fixture.type("Product"));
              final OntologyConcept stranger =
                  declareClass(createOntology(ns, "otherDraft"), "Stranger", near.getIri());
              put(
                  admin(),
                  stranger,
                  binding(fixture.table("products"), OntologyBindingRole.IDENTITY, "sku"),
                  bindings(admin(), stranger).getRevision());
            });

    assertEquals(
        SHARED_ONLY_BY_ANOTHER_ONTOLOGY_DRAFT_STATEMENTS,
        foreign.statements().size(),
        foreign::listed);
    assertEquals(OntologyShapeCheckOutcome.CHECK, classPart(foreign).getOutcome());
    assertDraftReads(foreign, 3);
  }

  @Test
  void aReleaseWithNoClassOnTheFilteredTableIsReadInTheStatementsOfAnyFilteredRelease(
      final TestNamespace ns) {
    final Reads none = sharing(ns, "none", 0, 1, true, RELEASE);

    assertEquals(OntologyShapeCheckOutcome.CHECK, classPart(none).getOutcome());
    assertReleaseReads(none, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aReleaseWithOneSharingClassOneStepBelowIsReadInTheStatementsOfAnyFilteredRelease(
      final TestNamespace ns) {
    final Reads one = sharing(ns, "oneBelow", 1, 1, true, RELEASE);

    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(one).getReason());
    assertReleaseReads(one, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aReleaseWithOneSharingClassThreeStepsBelowIsReadInTheStatementsOfAnyFilteredRelease(
      final TestNamespace ns) {
    final Reads one = sharing(ns, "oneDeep", 1, 3, true, RELEASE);

    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(one).getReason());
    assertReleaseReads(one, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aReleaseWithEightSharingClassesOneStepBelowIsReadInTheStatementsOfAnyFilteredRelease(
      final TestNamespace ns) {
    final Reads eight = sharing(ns, "eightBelow", 8, 1, true, RELEASE);

    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(eight).getReason());
    assertReleaseReads(eight, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aReleaseWithEightSharingClassesThreeStepsBelowIsReadInTheStatementsOfAnyFilteredRelease(
      final TestNamespace ns) {
    final Reads eight = sharing(ns, "eightDeep", 8, 3, true, RELEASE);

    assertEquals(SUBCLASS_ON_JOIN_TABLE, classPart(eight).getReason());
    assertReleaseReads(eight, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aReleaseWhoseSharingClassesReachAnotherClassIsReadInTheStatementsOfAnyFilteredRelease(
      final TestNamespace ns) {
    final Reads eight = sharing(ns, "eightElsewhere", 8, 3, false, RELEASE);

    assertEquals(OntologyShapeCheckOutcome.CHECK, classPart(eight).getOutcome());
    assertReleaseReads(eight, FILTERED_RELEASE_STATEMENTS, 3);
  }

  @Test
  void aDraftNamingEightFilteredClassesWithOneSharingClassEachCostsWhatOneNamedClassCosts(
      final TestNamespace ns) {
    final Reads eight = namedWithSharers(ns, "eightNamed", DRAFT);

    assertEquals(List.of(1, 8, 0), sizes(eight));
    assertEquals(SHARED_AT_DEPTH_ONE_DRAFT_STATEMENTS, eight.statements().size(), eight::listed);
    assertEveryClassPartIsNotEnforceable(eight);
    assertDraftReads(eight, 3);
  }

  @Test
  void aReleaseNamingEightFilteredClassesWithOneSharingClassEachCostsWhatOneNamedClassCosts(
      final TestNamespace ns) {
    final Reads eight = namedWithSharers(ns, "eightNamed", RELEASE);

    assertEquals(List.of(1, 8, 0), sizes(eight));
    assertEveryClassPartIsNotEnforceable(eight);
    assertReleaseReads(eight, FILTERED_RELEASE_STATEMENTS, 3);
  }

  private static void assertEveryClassPartIsNotEnforceable(final Reads reads) {
    final List<OntologyCheckedPart> classParts =
        reads.answer().getShapes().stream()
            .flatMap(shape -> shape.getConstraints().stream())
            .flatMap(constraint -> constraint.getParts().stream())
            .filter(part -> part.getPart() == OntologyShapePart.CLASS)
            .toList();
    assertEquals(CONSTRAINTS_ON_TARGETS, classParts.size());
    classParts.forEach(
        part -> {
          assertEquals(OntologyShapeCheckOutcome.NOT_ENFORCEABLE, part.getOutcome());
          assertEquals(SUBCLASS_ON_JOIN_TABLE, part.getReason());
        });
  }

  private static OntologyCheckedPart classPart(final Reads reads) {
    return part(reads.answer(), "onProducts", OntologyShapePart.CLASS);
  }

  /**
   * Product's identity binding has a row filter and {@code sharers} classes bind the same table as
   * their identity table, each below a chain of {@code depth} subclass steps. With {@code
   * subclasses} the even ones are chained up to Product and the odd ones up to another class. With
   * it false every one is chained up to the other class.
   */
  private static Reads sharing(
      final TestNamespace ns,
      final String name,
      final int sharers,
      final int depth,
      final boolean subclasses,
      final OntologyStatementVersion version) {
    return sharedBy(
        ns,
        name,
        version,
        (ontology, fixture) -> {
          final OntologyConcept product = fixture.type("Product");
          final OntologyConcept elsewhere = fixture.type("Elsewhere");
          for (int sharer = 0; sharer < sharers; sharer++) {
            final String sharerName = "Sharer" + sharer;
            sharesTable(fixture, sharerName, "products");
            chain(
                ontology,
                fixture,
                fixture.type(sharerName),
                subclasses && sharer % 2 == 0 ? product : elsewhere,
                depth);
          }
        });
  }

  /**
   * Product's identity binding has a row filter, one class part of the order shape names Product,
   * and {@code declareSharers} adds the classes that share its table and their subclass axioms.
   */
  private static Reads sharedBy(
      final TestNamespace ns,
      final String name,
      final OntologyStatementVersion version,
      final BiConsumer<Ontology, OntologyShapeFixture> declareSharers) {
    final Ontology ontology = createOntology(ns, name + version.value());
    try (OntologyShapeFixture fixture = new OntologyShapeFixture(ns, ontology, LINK_TABLE)) {
      fixture.bindAll();
      fixture.bind(
          new BindingSpec(
              "Product",
              "products",
              OntologyBindingRole.IDENTITY,
              List.of("sku"),
              NOT_X,
              List.of(bound("productTitle", "title"))));
      final OntologyConcept product = fixture.type("Product");
      fixture.type("Elsewhere");
      declareSharers.accept(ontology, fixture);
      declare(
          ontology,
          fixture,
          "OrderShape",
          "Order",
          on(fixture, "onProducts", "contains").withClassIri(product.getIri()));
      if (version == RELEASE) {
        activate(ns, ontology);
      }
      return reads(fixture, version);
    }
  }

  /**
   * Eight filtered classes, each on a table of its own, with one class below it that binds the same
   * table as its identity table.
   */
  private static Reads namedWithSharers(
      final TestNamespace ns, final String name, final OntologyStatementVersion version) {
    final Ontology ontology = createOntology(ns, name + version.value());
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, targets(name, CONSTRAINTS_ON_TARGETS, NOT_X))) {
      fixture.bindAll();
      for (int target = 0; target < CONSTRAINTS_ON_TARGETS; target++) {
        final String sharerName = "Sharer" + target;
        sharesTable(fixture, sharerName, name + "_targets" + target);
        chain(ontology, fixture, fixture.type(sharerName), fixture.type("Target" + target), 1);
      }
      declareClassParts(ontology, fixture, CONSTRAINTS_ON_TARGETS);
      if (version == RELEASE) {
        activate(ns, ontology);
      }
      return reads(fixture, version);
    }
  }

  private static OntologyConcept sharesTable(
      final OntologyShapeFixture fixture, final String type, final String table) {
    fixture.bind(
        new BindingSpec(
            type, table, OntologyBindingRole.IDENTITY, List.of("sku"), null, List.of()));
    return fixture.type(type);
  }

  /** Declares {@code depth} subclass steps from {@code bottom} up to {@code top}. */
  private static void chain(
      final Ontology ontology,
      final OntologyShapeFixture fixture,
      final OntologyConcept bottom,
      final OntologyConcept top,
      final int depth) {
    OntologyConcept child = bottom;
    for (int step = 1; step < depth; step++) {
      final OntologyConcept middle = fixture.type(bottom.getName() + "Mid" + step);
      subclassOf(ontology, child, middle);
      child = middle;
    }
    subclassOf(ontology, child, top);
  }

  private static void subclassOf(
      final Ontology ontology, final OntologyConcept child, final OntologyConcept parent) {
    admin()
        .ontologyAxioms()
        .create(
            new CreateOntologyAxiom()
                .withName(child.getName() + "Is" + parent.getName())
                .withDisplayName(child.getName() + "Is" + parent.getName())
                .withDescription("A subclass step of the hierarchy a test walks")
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

  private static Reads classParts(
      final TestNamespace ns,
      final String name,
      final int named,
      final OntologyStatementVersion version) {
    return classParts(ns, name, named, version, null);
  }

  /** The statements of a read of an order class whose class parts name {@code named} classes. */
  private static Reads classParts(
      final TestNamespace ns,
      final String name,
      final int named,
      final OntologyStatementVersion version,
      final FilterSpec filter) {
    final Ontology ontology = createOntology(ns, name + version.value());
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, targets(name, 8, filter))) {
      fixture.bindAll();
      declareClassParts(ontology, fixture, named);
      if (version == RELEASE) {
        activate(ns, ontology);
      }
      return reads(fixture, version);
    }
  }

  /** The statements of a read of the draft of an order class with this many constraints. */
  private static Reads drafted(
      final TestNamespace ns, final String name, final int notes, final int constraints) {
    final Ontology ontology = createOntology(ns, name);
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, orders(name, notes))) {
      fixture.bindAll();
      declareUpTo(ontology, fixture, notes, 0, constraints);
      return reads(fixture, DRAFT);
    }
  }

  /** The statements of a read of the active release of an order class with this many constraints. */
  private static Reads released(
      final TestNamespace ns, final String name, final int notes, final int constraints) {
    final Ontology ontology = createOntology(ns, name);
    try (OntologyShapeFixture fixture =
        new OntologyShapeFixture(ns, ontology, orders(name, notes))) {
      fixture.bindAll();
      declareUpTo(ontology, fixture, notes, 0, constraints);
      activate(ns, ontology);
      return reads(fixture, RELEASE);
    }
  }

  /** A draft reads the shapes and the properties once, and authorizes the rows it read. */
  private static void assertDraftReads(final Reads reads) {
    assertDraftReads(reads, 2);
  }

  private static void assertDraftReads(final Reads reads, final int bindingReads) {
    assertEquals(1, reads.of(SHAPES), reads::listed);
    assertEquals(1, reads.of(PROPERTIES), reads::listed);
    assertEquals(bindingReads, reads.of(BINDING_ROWS), reads::listed);
    assertEquals(0, reads.of(RELEASE_MEMBERS), reads::listed);
    assertNoLock(reads);
  }

  private static void assertReleaseReads(final Reads reads) {
    assertReleaseReads(reads, RELEASE_STATEMENTS);
  }

  private static void assertReleaseReads(final Reads reads, final int statements) {
    assertReleaseReads(reads, statements, 2);
  }

  private static void assertReleaseReads(
      final Reads reads, final int statements, final int bindingReads) {
    assertEquals(statements, reads.statements().size(), reads::listed);
    assertEquals(0, reads.of(SHAPES), reads::listed);
    assertEquals(1, reads.of(PROPERTIES), reads::listed);
    assertEquals(bindingReads, reads.of(BINDING_ROWS), reads::listed);
    assertEquals(4, reads.of(RELEASE_MEMBERS), reads::listed);
    assertNoLock(reads);
  }

  /** A request only reads, so none of its statements may lock the rows it read. */
  private static void assertNoLock(final Reads reads) {
    LOCKS.forEach(lock -> assertEquals(0, reads.of(lock), reads::listed));
  }
}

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
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.api.data.OntologyCheckedConstraint;
import org.openmetadata.schema.api.data.OntologyCheckedPart;
import org.openmetadata.schema.api.data.OntologyShapeCheck;
import org.openmetadata.schema.api.data.OntologyShapeCheckBinding;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyShapePart;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyMappingShapes.TableSpec;

/**
 * What the tests of {@code GET /v1/ontologyConcepts/{id}/shapeChecks} share: a mapping written as
 * its tables, classes and bindings, the shapes of a class, the answer of the endpoint, and a check
 * run against the database of the suite as the test runner would send it.
 */
final class OntologyShapeCheckFixtures {
  static final String CUSTOM_SQL = "tableCustomSQLQuery";
  private static final String GOLDEN_CHECKS = "/ontology/shape-checks/%s/%s.sql";
  private static final String COUNT_OPENING = "SELECT COUNT(*) AS violations\nFROM (\n";
  private static final String COUNT_CLOSING = "\n) c";

  /** One table with no declared key, so its rows are not its records one for one. */
  static final Shape MEMBERS =
      mapping(
          "members",
          List.of(
              table(
                  "members",
                  List.of(integer("id"), text("email"), integer("age")),
                  row(1, "ada@example.org", 30),
                  row(2, "grace@example.org", 40))),
          List.of("Member"),
          List.of(data("memberEmail", "Member"), data("memberAge", "Member")),
          identityTable(
              "Member",
              "members",
              List.of("id"),
              null,
              bound("memberEmail", "email"),
              bound("memberAge", "age")));

  /** People and organizations share one table, and an order names the person who placed it. */
  static final Shape PARTIES =
      mapping(
          "parties",
          List.of(
              table(
                  "parties",
                  List.of(integer("id"), text("kind"), text("name")),
                  row(1, "person", "Ada"),
                  row(2, "person", "Grace"),
                  row(10, "org", "Initech")),
              table(
                  "orders",
                  List.of(integer("id"), integer("party_id"), decimal("total")),
                  row(100, 1, new BigDecimal("10.00")),
                  row(101, 1, new BigDecimal("20.00")),
                  row(102, 2, new BigDecimal("5.00")))),
          List.of("Person", "Organization", "Order"),
          List.of(
              data("personName", "Person"),
              data("organizationName", "Organization"),
              relation("placedBy", "Order", "Person")),
          identityTable(
              "Person",
              "parties",
              List.of("id"),
              new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "person"),
              bound("personName", "name")),
          identityTable(
              "Organization",
              "parties",
              List.of("id"),
              new FilterSpec("kind", OntologyRowFilterOperator.EQUALS, "org"),
              bound("organizationName", "name")),
          identityTable(
              "Order",
              "orders",
              List.of("id"),
              null,
              joined("placedBy", "party_id", "parties", "id")));

  private OntologyShapeCheckFixtures() {}

  /**
   * An order class that reaches {@code classes} other classes, each through a table of its own and
   * each with an identity table of its own, so every relation can state a {@code class} part.
   */
  static Shape targets(final String name, final int classes, final FilterSpec filter) {
    final List<TableSpec> tables =
        new ArrayList<>(List.of(table(name + "_orders", List.of(integer("id"), text("channel")))));
    final List<String> types = new ArrayList<>(List.of("Order"));
    final List<PropertySpec> properties = new ArrayList<>(List.of(data("orderChannel", "Order")));
    final List<BindingSpec> bindings =
        new ArrayList<>(
            List.of(
                identityTable(
                    "Order",
                    name + "_orders",
                    List.of("id"),
                    null,
                    bound("orderChannel", "channel"))));
    for (int target = 0; target < classes; target++) {
      tables.add(table(name + "_targets" + target, List.of(text("sku"), text("title"))));
      tables.add(table(name + "_links" + target, List.of(integer("order_id"), text("sku"))));
      types.add("Target" + target);
      properties.add(data("title" + target, "Target" + target));
      properties.add(relation("reaches" + target, "Order", "Target" + target));
      bindings.add(
          identityTable(
              "Target" + target,
              name + "_targets" + target,
              List.of("sku"),
              filter,
              bound("title" + target, "title")));
      bindings.add(
          contributing(
              "Order",
              name + "_links" + target,
              List.of("order_id"),
              joined("reaches" + target, "sku", name + "_targets" + target, "sku")));
    }
    return mapping(name, tables, types, properties, bindings.toArray(BindingSpec[]::new));
  }

  static ColumnSpec integer(final String name) {
    return new ColumnSpec(name, ColumnDataType.INT);
  }

  static ColumnSpec text(final String name) {
    return new ColumnSpec(name, ColumnDataType.VARCHAR);
  }

  static ColumnSpec decimal(final String name) {
    return new ColumnSpec(name, ColumnDataType.DECIMAL);
  }

  @SafeVarargs
  static TableSpec table(
      final String name, final List<ColumnSpec> columns, final List<Object>... rows) {
    return new TableSpec(name, columns, List.of(rows));
  }

  /** A row that may hold nulls, which {@code List.of} refuses. */
  static List<Object> row(final Object... values) {
    return Arrays.asList(values);
  }

  static PropertySpec data(final String name, final String domain) {
    return new PropertySpec(name, false, domain, null);
  }

  static PropertySpec relation(final String name, final String domain, final String range) {
    return new PropertySpec(name, false, domain, range);
  }

  static ColumnBindingSpec bound(final String property, final String column) {
    return new ColumnBindingSpec(property, column, null);
  }

  /** A relation held in one column, with a confirmed join onto one column of the target. */
  static ColumnBindingSpec joined(
      final String property, final String column, final String target, final String parent) {
    return joined(property, target, List.of(column), List.of(parent));
  }

  /** A relation with a confirmed join of several columns. The binding names the first of them. */
  static ColumnBindingSpec joined(
      final String property,
      final String target,
      final List<String> child,
      final List<String> parent) {
    return new ColumnBindingSpec(
        property,
        child.getFirst(),
        new JoinSpec(target, OntologyJoinStatus.CONFIRMED, child, parent));
  }

  static BindingSpec identityTable(
      final String type,
      final String table,
      final List<String> key,
      final FilterSpec filter,
      final ColumnBindingSpec... columns) {
    return new BindingSpec(
        type, table, OntologyBindingRole.IDENTITY, key, filter, List.of(columns));
  }

  static BindingSpec contributing(
      final String type,
      final String table,
      final List<String> key,
      final ColumnBindingSpec... columns) {
    return new BindingSpec(
        type, table, OntologyBindingRole.CONTRIBUTING, key, null, List.of(columns));
  }

  /** A mapping with no statement to ask of it. */
  static Shape mapping(
      final String name,
      final List<TableSpec> tables,
      final List<String> classes,
      final List<PropertySpec> properties,
      final BindingSpec... bindings) {
    return new Shape(name, tables, classes, properties, List.of(bindings), List.of());
  }

  /** A literal with no datatype, as a bound of a range or a member of a list. */
  static OntologyLiteral limit(final String value) {
    return new OntologyLiteral().withValue(value);
  }

  static List<OntologyShapeValue> literals(final String... values) {
    return Arrays.stream(values)
        .map(value -> new OntologyShapeValue().withLiteral(limit(value)))
        .toList();
  }

  /** A constraint on one property of the mapping, ready for the parts a test states. */
  static OntologyShapeConstraint on(
      final OntologyShapeFixture fixture, final String id, final String property) {
    return new OntologyShapeConstraint().withId(id).withPath(fixture.property(property).getIri());
  }

  /** Saves a shape that targets one class of the mapping in the working draft. */
  static OntologyShape declare(
      final Ontology ontology,
      final OntologyShapeFixture fixture,
      final String name,
      final String type,
      final OntologyShapeConstraint... constraints) {
    return admin()
        .ontologyShapes()
        .create(
            new CreateOntologyShape()
                .withName(name)
                .withDisplayName(name)
                .withDescription("What a record of " + type + " must satisfy")
                .withOntology(ontology.getFullyQualifiedName())
                .withTargetConcept(fixture.type(type).getIri())
                .withSeverity(OntologyShapeSeverity.VIOLATION)
                .withConstraints(List.of(constraints)));
  }

  /** The catalog declares a primary key of the table, and the columns that never hold a null. */
  static void declareKey(
      final OntologyShapeFixture fixture,
      final String tableName,
      final List<String> key,
      final String... neverNull) {
    final String id = fixture.table(tableName).getId().toString();
    final Table table = admin().tables().get(id, "tableConstraints");
    table.getColumns().stream()
        .filter(column -> List.of(neverNull).contains(column.getName()))
        .forEach(column -> column.setConstraint(ColumnConstraint.NOT_NULL));
    admin()
        .tables()
        .update(
            id,
            table.withTableConstraints(
                List.of(
                    new TableConstraint()
                        .withConstraintType(TableConstraint.ConstraintType.PRIMARY_KEY)
                        .withColumns(key))));
  }

  /** Adds rows to a table that the fixture created in the database of the suite. */
  @SafeVarargs
  static void addRows(
      final OntologyShapeFixture fixture, final String tableName, final List<Object>... rows) {
    final int width = fixture.shape().table(tableName).columns().size();
    final String insert =
        "INSERT INTO "
            + fixture.from(tableName)
            + " VALUES ("
            + String.join(", ", Collections.nCopies(width, "?"))
            + ")";
    TestSuiteBootstrap.getJdbi()
        .useHandle(
            handle -> {
              try (PreparedStatement row = handle.getConnection().prepareStatement(insert)) {
                for (final List<Object> values : rows) {
                  for (int column = 0; column < width; column++) {
                    row.setObject(column + 1, values.get(column));
                  }
                  row.executeUpdate();
                }
              } catch (final SQLException failed) {
                throw new IllegalStateException(insert, failed);
              }
            });
  }

  private static String path(final OntologyConcept type, final OntologyStatementVersion version) {
    return "/v1/ontologyConcepts/"
        + type.getId()
        + "/shapeChecks"
        + (version == null ? "" : "?version=" + version.value());
  }

  /**
   * Asks how the shapes of a class are checked, as {@code client}.
   *
   * @param version the version to read, or null to name none
   */
  static OntologyShapeChecks checks(
      final OpenMetadataClient client,
      final OntologyConcept type,
      final OntologyStatementVersion version) {
    return client
        .getHttpClient()
        .execute(HttpMethod.GET, path(type, version), null, OntologyShapeChecks.class);
  }

  /**
   * The body of an answer without the {@code proposal} of each check. A proposal follows the
   * reconcile that an activation starts, and these answers are compared for what the compile says.
   */
  static JsonNode withoutProposals(final String body) {
    final JsonNode tree = JsonUtils.readTree(body);
    tree.findParents("proposal").forEach(parent -> ((ObjectNode) parent).remove("proposal"));
    return tree;
  }

  static JsonNode withoutProposals(final Object answer) {
    return withoutProposals(JsonUtils.pojoToJson(answer));
  }

  /** The body of the answer to {@link #checks}, as the server wrote it. */
  static String answer(
      final OpenMetadataClient client,
      final OntologyConcept type,
      final OntologyStatementVersion version) {
    return client.getHttpClient().executeForString(HttpMethod.GET, path(type, version), null);
  }

  /** The entries of one part of the constraint with this id, in the first shape that holds it. */
  static List<OntologyCheckedPart> parts(
      final OntologyShapeChecks checks, final String constraintId, final OntologyShapePart part) {
    return checks.getShapes().stream()
        .flatMap(shape -> shape.getConstraints().stream())
        .filter(constraint -> constraint.getId().equals(constraintId))
        .findFirst()
        .map(OntologyCheckedConstraint::getParts)
        .orElseThrow()
        .stream()
        .filter(entry -> entry.getPart() == part)
        .toList();
  }

  /** The one entry of a part that every table answers alike. */
  static OntologyCheckedPart part(
      final OntologyShapeChecks checks, final String constraintId, final OntologyShapePart part) {
    final List<OntologyCheckedPart> entries = parts(checks, constraintId, part);
    assertEquals(1, entries.size(), () -> constraintId + " " + part + " " + entries);
    return entries.getFirst();
  }

  /** The one test of a part that one table checks. */
  static OntologyShapeCheck check(
      final OntologyShapeChecks checks, final String constraintId, final OntologyShapePart part) {
    final OntologyCheckedPart entry = part(checks, constraintId, part);
    assertEquals(1, entry.getChecks() == null ? 0 : entry.getChecks().size(), entry::toString);
    return entry.getChecks().getFirst();
  }

  static String parameter(final OntologyShapeCheck check, final String name) {
    return check.getParameterValues().stream()
        .filter(parameter -> parameter.getName().equals(name))
        .map(TestCaseParameterValue::getValue)
        .findFirst()
        .orElseThrow();
  }

  static TestCaseParameterValue parameter(final String name, final String value) {
    return new TestCaseParameterValue().withName(name).withValue(value);
  }

  /** The parameters of a generated test around its statement. */
  static List<TestCaseParameterValue> countParameters(final String sqlExpression) {
    return List.of(
        parameter("sqlExpression", sqlExpression),
        parameter("strategy", "COUNT"),
        parameter("operator", "<="),
        parameter("threshold", "0"));
  }

  /**
   * The number a generated test returns on the rows the tables hold now. The runner hands the
   * statement to a reader of {@code :name} parameters, which reads {@code \:} as a colon, so the
   * database gets the statement with its colons back.
   */
  static String violations(final OntologyShapeCheck check) {
    final List<List<String>> rows =
        OntologyShapeFixture.run(parameter(check, "sqlExpression").replace("\\:", ":"));
    assertEquals(1, rows.size(), rows::toString);
    assertEquals(1, rows.getFirst().size(), rows::toString);
    return rows.getFirst().getFirst();
  }

  /** The keys of the records in violation on the rows the tables hold now, in key order. */
  static List<List<String>> keys(final OntologyShapeCheck check) {
    return OntologyShapeFixture.run(check.getInspectionQuery()).stream()
        .sorted(Comparator.comparing(List::toString))
        .toList();
  }

  /** The test counts this many records in violation, and its list of keys names exactly them. */
  static void assertCounts(
      final String expected,
      final List<List<String>> expectedKeys,
      final OntologyShapeCheck check) {
    assertEquals(expected, violations(check), check::getInspectionQuery);
    assertEquals(expectedKeys, keys(check), check::getInspectionQuery);
  }

  static OntologyShapeCheckBinding read(
      final OntologyShapeFixture fixture,
      final String type,
      final String tableName,
      final long revision) {
    return new OntologyShapeCheckBinding()
        .withConceptId(fixture.type(type).getId())
        .withAssetId(fixture.table(tableName).getId())
        .withRevision(revision);
  }

  /**
   * The name of a check: the SHA-256 of what it checks, each part kept from the next by a
   * character that none of them holds.
   *
   * @param holder the binding of the table the check belongs to
   */
  static String identity(
      final OntologyShape shape,
      final String constraintId,
      final OntologyShapePart part,
      final OntologyShapeCheckBinding holder,
      final List<String> columnPath) {
    return DigestUtils.sha256Hex(
        String.join(
            "\u001f",
            shape.getId().toString(),
            constraintId,
            part.value(),
            holder.getConceptId().toString(),
            holder.getAssetId().toString(),
            String.join("\u001e", columnPath)));
  }

  /** The table as an answer names it. */
  static EntityReference reference(final OntologyShapeFixture fixture, final String tableName) {
    return admin().tables().get(fixture.table(tableName).getId().toString()).getEntityReference();
  }

  /**
   * The golden count statement of one part of a mapping shape of the service module, as the engine
   * family of this database writes it, with the tables of this fixture in place of the tables of
   * the golden schema.
   *
   * @param name the file name without its extension, as {@code linkTable-contains-class}
   */
  static String goldenCount(final OntologyShapeFixture fixture, final String name) {
    final String resource = String.format(GOLDEN_CHECKS, fixture.family(), name);
    String text;
    try (InputStream file = OntologyShapeCheckFixtures.class.getResourceAsStream(resource)) {
      text = new String(file.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
    } catch (final IOException unread) {
      throw new UncheckedIOException(resource, unread);
    }
    final List<String> tables =
        fixture.shape().tables().stream()
            .map(TableSpec::name)
            .sorted(Comparator.comparing(String::length).reversed())
            .toList();
    for (final String table : tables) {
      text = text.replace(goldenName(fixture, table), fixture.from(table));
    }
    return text;
  }

  private static String goldenName(final OntologyShapeFixture fixture, final String table) {
    return "mysql".equals(fixture.family()) ? "`shop`.`" + table + "`" : "shop." + table;
  }

  /** The list of keys that a count statement counts: its inner statement, one level out. */
  static String keyList(final String count) {
    final String inner =
        count.substring(COUNT_OPENING.length(), count.length() - COUNT_CLOSING.length());
    return inner.lines().map(line -> line.substring(2)).reduce((a, b) -> a + "\n" + b).orElse("");
  }
}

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

import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jdbi.v3.core.Handle;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.OntologyAggregateStatementRequest;
import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.schema.api.data.OntologyExpandStatementRequest;
import org.openmetadata.schema.api.data.OntologyFindStatementRequest;
import org.openmetadata.schema.api.data.OntologyOpenStatementRequest;
import org.openmetadata.schema.api.data.OntologyStatementBindingRevision;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyConceptBindingsResponse;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.ontology.OntologyMappingShapes;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.JoinSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.PropertySpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.OntologyMappingShapes.TableSpec;

/**
 * One mapping shape of {@link OntologyMappingShapes} made through the API over the database this
 * suite runs on: a database service of the type of that database, and a table entry for each table
 * of the shape. A class or a property is created the first time a binding names it, so a test
 * decides what a release of the ontology holds by what it binds before it activates one.
 *
 * <p>{@link #withRows} also creates the tables in the database with the rows of the shape, so a
 * generated statement can run. Every shape names its tables as a shop would and the suite has one
 * database, so each fixture gives its tables a prefix of its own.
 */
final class OntologyShapeFixture implements AutoCloseable {
  private static final URI XSD_STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");
  private static final Pattern GOLDEN_TABLE =
      Pattern.compile("(?:FROM|JOIN) `?" + OntologyMappingShapes.GOLDEN_SCHEMA + "`?\\.`?(\\w+)");
  private static final Map<ColumnDataType, String> COLUMN_TYPES =
      Map.of(
          ColumnDataType.INT, "INT",
          ColumnDataType.VARCHAR, "VARCHAR(64)",
          ColumnDataType.DECIMAL, "DECIMAL(10,2)",
          ColumnDataType.JSON, "JSON");

  private final Shape shape;
  private final Ontology ontology;
  private final boolean mysql = TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
  private final String prefix = "s" + UUID.randomUUID().toString().substring(0, 8) + "_";
  private final String schemaName;
  private final DatabaseService service;
  private final Map<String, Table> tables = new HashMap<>();
  private final Map<String, OntologyConcept> classes = new HashMap<>();
  private final Map<String, OntologyProperty> properties = new HashMap<>();
  private final List<String> created = new ArrayList<>();

  OntologyShapeFixture(final TestNamespace ns, final Ontology ontology, final Shape shape) {
    this.shape = shape;
    this.ontology = ontology;
    this.schemaName =
        TestSuiteBootstrap.getJdbi()
            .withHandle(
                handle ->
                    handle
                        .createQuery(mysql ? "SELECT DATABASE()" : "SELECT current_schema()")
                        .mapTo(String.class)
                        .one());
    this.service =
        ns.trackRoot(
            Entity.DATABASE_SERVICE,
            admin()
                .databaseServices()
                .create(
                    new CreateDatabaseService()
                        .withName(ns.prefix("shapes"))
                        .withServiceType(
                            mysql ? DatabaseServiceType.Mysql : DatabaseServiceType.Postgres)));
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.create(
            DatabaseTestFactory.create(ns, service.getFullyQualifiedName()).getFullyQualifiedName(),
            schemaName);
    for (final TableSpec spec : shape.tables()) {
      tables.put(
          spec.name(),
          OntologyMappingFixtures.table(
              schema,
              prefix + spec.name(),
              spec.columns().stream()
                  .map(column -> OntologyMappingFixtures.column(column.name(), column.type()))
                  .toArray(Column[]::new)));
    }
  }

  /** Creates the tables in the database of the suite and fills them with the rows of the shape. */
  OntologyShapeFixture withRows() {
    TestSuiteBootstrap.getJdbi()
        .useTransaction(handle -> shape.tables().forEach(spec -> create(handle, spec)));
    return this;
  }

  private void create(final Handle handle, final TableSpec spec) {
    final String name = prefix + spec.name();
    handle.execute(
        "CREATE TABLE "
            + name
            + " ("
            + spec.columns().stream()
                .map(column -> column.name() + " " + COLUMN_TYPES.get(column.type()))
                .collect(Collectors.joining(", "))
            + ")");
    created.add(name);
    final String marks =
        spec.columns().stream()
            .map(column -> column.type() == ColumnDataType.JSON ? "CAST(? AS JSON)" : "?")
            .collect(Collectors.joining(", "));
    final String insert = "INSERT INTO " + name + " VALUES (" + marks + ")";
    try (PreparedStatement row = handle.getConnection().prepareStatement(insert)) {
      for (final List<Object> values : spec.rows()) {
        for (int column = 0; column < values.size(); column++) {
          row.setObject(column + 1, values.get(column));
        }
        row.executeUpdate();
      }
    } catch (final SQLException failed) {
      throw new IllegalStateException(insert, failed);
    }
  }

  Shape shape() {
    return shape;
  }

  DatabaseService service() {
    return service;
  }

  /** The engine family of the database of the suite, as a plan and a golden directory name it. */
  String family() {
    return mysql ? "mysql" : "postgres";
  }

  OntologyConceptQueryDialect dialect() {
    return mysql ? OntologyConceptQueryDialect.MYSQL : OntologyConceptQueryDialect.ANSI;
  }

  /** A column or a table name as a statement for this database writes it. */
  String name(final String plain) {
    return mysql ? "`" + plain + "`" : plain;
  }

  /** A table of the shape as a statement names it after {@code FROM} or {@code JOIN}. */
  String from(final String tableName) {
    return name(schemaName) + "." + name(prefix + tableName);
  }

  Table table(final String name) {
    return tables.get(name);
  }

  /** The class of the shape with this name, declared in the working draft on first use. */
  OntologyConcept type(final String name) {
    return classes.computeIfAbsent(
        name, term -> BaseOntologyApprovalIT.declareClass(ontology, term, shape.iri(term)));
  }

  /** The property of the shape with this name, declared in the working draft on first use. */
  OntologyProperty property(final String name) {
    final OntologyProperty declared = properties.get(name);
    if (declared != null) {
      return declared;
    }
    final PropertySpec spec = shape.property(name);
    final CreateOntologyProperty request =
        new CreateOntologyProperty()
            .withName(name)
            .withIri(shape.iri(name))
            .withOntology(ontology.getFullyQualifiedName())
            .withKind(spec.kind())
            .withDomain(List.of(type(spec.domain()).getIri()))
            .withRange(List.of(spec.range() == null ? XSD_STRING : type(spec.range()).getIri()));
    final OntologyProperty created =
        admin()
            .ontologyProperties()
            .create(spec.displayName() ? request.withIsDisplayName(true) : request);
    properties.put(name, created);
    return created;
  }

  /** Writes every binding of the shape, in the order the shape lists them. */
  OntologyShapeFixture bindAll() {
    return bindAll(admin());
  }

  /**
   * Writes every binding of the shape as {@code writer}. Each write answers with its class's new
   * revision, so only a class's first write reads the revision it writes over.
   */
  OntologyShapeFixture bindAll(final OpenMetadataClient writer) {
    final Map<UUID, Long> revisions = new HashMap<>();
    shape
        .bindings()
        .forEach(
            spec -> {
              final OntologyConcept type = type(spec.type());
              final long revision =
                  revisions.computeIfAbsent(
                      type.getId(), ignored -> bindings(writer, type).getRevision());
              revisions.put(type.getId(), put(writer, type, asset(spec), revision).getRevision());
            });
    return this;
  }

  /** Writes one binding of the shape, or a changed copy of one, over what the class binds now. */
  OntologyConceptBindingsResponse bind(final BindingSpec spec) {
    return bind(admin(), spec);
  }

  private OntologyConceptBindingsResponse bind(
      final OpenMetadataClient writer, final BindingSpec spec) {
    final OntologyConcept type = type(spec.type());
    return put(writer, type, asset(spec), bindings(writer, type).getRevision());
  }

  private OntologyAssetBinding asset(final BindingSpec spec) {
    final Table table = tables.get(spec.table());
    final OntologyAssetBinding asset =
        spec.role() == null
            ? binding(table)
            : binding(table, spec.role(), spec.key().toArray(String[]::new));
    asset.withColumns(spec.columns().stream().map(this::column).toList());
    if (spec.filter() != null) {
      asset.withRowFilter(
          filter(spec.filter().column(), spec.filter().operator(), spec.filter().value()));
    }
    return asset;
  }

  private OntologyColumnBinding column(final ColumnBindingSpec spec) {
    final OntologyColumnBinding bound =
        OntologyMappingFixtures.column(property(spec.property()), spec.column());
    return spec.join() == null ? bound : bound.withJoin(join(spec.join()));
  }

  private OntologyColumnJoin join(final JoinSpec spec) {
    return new OntologyColumnJoin()
        .withTargetAssetId(tables.get(spec.target()).getId())
        .withStatus(spec.status())
        .withOn(
            IntStream.range(0, spec.child().size())
                .mapToObj(
                    pair ->
                        new OntologyJoinColumnPair()
                            .withChild(List.of(spec.child().get(pair)))
                            .withParent(List.of(spec.parent().get(pair))))
                .toList());
  }

  /** Makes {@code reader} the owner of the named tables, which a rule on ownership then shows. */
  void ownedBy(final OpenMetadataClient reader, final String... names) {
    final EntityReference owner = OntologyBindingFixtures.readerReference(reader);
    for (final String name : names) {
      final String id = tables.get(name).getId().toString();
      admin().tables().update(id, admin().tables().get(id, "owners").withOwners(List.of(owner)));
    }
  }

  /** What a plan says about the bindings of one class: its id, its IRI and its revision now. */
  OntologyStatementBindingRevision revisionOf(final String typeName) {
    return revision(typeName, bindings(admin(), type(typeName)).getRevision());
  }

  OntologyStatementBindingRevision revision(final String typeName, final long revision) {
    final OntologyConcept type = type(typeName);
    return new OntologyStatementBindingRevision()
        .withConceptId(type.getId())
        .withClassIri(type.getIri())
        .withRevision(revision);
  }

  /**
   * Asks the endpoint of one statement, as {@code client}.
   *
   * @param version the version to read, or null to name none
   */
  OntologyStatementPlan ask(
      final OpenMetadataClient client, final Ask ask, final OntologyStatementVersion version) {
    return client
        .getHttpClient()
        .execute(HttpMethod.POST, path(ask), request(ask, version), OntologyStatementPlan.class);
  }

  /** The body of the answer to {@link #ask}, as the server wrote it. */
  String answer(
      final OpenMetadataClient client, final Ask ask, final OntologyStatementVersion version) {
    return client
        .getHttpClient()
        .executeForString(HttpMethod.POST, path(ask), request(ask, version));
  }

  private String path(final Ask ask) {
    return "/v1/ontologyConcepts/" + type(ask.type()).getId() + "/statements/" + ask.kind();
  }

  private Object request(final Ask ask, final OntologyStatementVersion version) {
    final UUID relation = ask.relation() == null ? null : property(ask.relation()).getId();
    return switch (ask.kind()) {
      case FIND -> new OntologyFindStatementRequest()
          .withVersion(version)
          .withMatchText(ask.matchText());
      case OPEN -> new OntologyOpenStatementRequest().withVersion(version).withKey(ask.key());
      case EXPAND -> new OntologyExpandStatementRequest()
          .withVersion(version)
          .withKey(ask.key())
          .withAfter(ask.after())
          .withRelation(relation)
          .withDirection(ask.direction());
      case AGGREGATE -> new OntologyAggregateStatementRequest()
          .withVersion(version)
          .withRelation(relation)
          .withDirection(ask.direction())
          .withMeasure(ask.measure());
    };
  }

  /**
   * The golden text of a statement of the shape, as the engine family of this database writes it,
   * with the tables of this fixture in place of the tables of the golden schema.
   */
  String golden(final Ask ask) {
    final String shop = OntologyMappingShapes.GOLDEN_SCHEMA;
    return mysql
        ? goldenText(ask).replace("`" + shop + "`.`", "`" + schemaName + "`.`" + prefix)
        : goldenText(ask).replace(shop + ".", schemaName + "." + prefix);
  }

  /** The tables that the golden text of a statement reads, in join order, by full name. */
  List<String> tablesOf(final Ask ask) {
    return GOLDEN_TABLE
        .matcher(goldenText(ask))
        .results()
        .map(named -> tables.get(named.group(1)).getFullyQualifiedName())
        .toList();
  }

  private String goldenText(final Ask ask) {
    final String resource = "/" + shape.golden(family(), ask);
    try (InputStream file = OntologyShapeFixture.class.getResourceAsStream(resource)) {
      return new String(file.readAllBytes(), StandardCharsets.UTF_8);
    } catch (final IOException unread) {
      throw new UncheckedIOException(resource, unread);
    }
  }

  /** Runs a statement as a driver sends it and returns its rows, each value as text. */
  static List<List<String>> run(final String sql) {
    try (Handle handle = TestSuiteBootstrap.getJdbi().open();
        Statement statement = handle.getConnection().createStatement()) {
      statement.setEscapeProcessing(false);
      try (ResultSet rows = statement.executeQuery(sql)) {
        final int width = rows.getMetaData().getColumnCount();
        final List<List<String>> read = new ArrayList<>();
        while (rows.next()) {
          final List<String> row = new ArrayList<>();
          for (int column = 1; column <= width; column++) {
            row.add(rows.getString(column));
          }
          read.add(row);
        }
        return read;
      }
    } catch (final SQLException failed) {
      throw new IllegalStateException(sql, failed);
    }
  }

  @Override
  public void close() {
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> created.forEach(name -> handle.execute("DROP TABLE " + name)));
  }
}

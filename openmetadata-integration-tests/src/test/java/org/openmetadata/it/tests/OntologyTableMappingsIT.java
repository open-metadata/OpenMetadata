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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.dataProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.join;
import static org.openmetadata.it.tests.OntologyMappingFixtures.objectProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import jakarta.ws.rs.ClientErrorException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.jdbi.v3.core.statement.SqlLogger;
import org.jdbi.v3.core.statement.StatementContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.JdbiSqlLoggerRegistry;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyTableMapping;
import org.openmetadata.service.ontology.OntologyTableMapping.ClassMapping;
import org.openmetadata.service.ontology.OntologyTableMapping.TableBinding;
import org.openmetadata.service.ontology.OntologyTableMappings;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.slf4j.LoggerFactory;

/**
 * The table mapping of a whole version of an ontology, read in the server as three callers read it:
 * an administrator, a reader who may not view some of the tables, classes or properties, and a
 * person who may not read the working draft. It also counts the statements of a read of 300 classes
 * with 600 bindings, and changes a binding while the read is in flight.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class OntologyTableMappingsIT extends BaseOntologyApprovalIT {
  private static final URI CUSTOMER = URI.create("urn:Customer");
  private static final URI ORDER = URI.create("urn:Order");
  private static final URI PRODUCT = URI.create("urn:Product");
  private static final String NOT_THE_OWNER = "!isOwner()";
  private static final String EVERY_RESOURCE = "All";
  private static final int CLASSES = 300;

  /** The statements of a warm read without a cache; the Redis cache can answer some of them. */
  private static final int MAX_RELEASE_STATEMENTS = 45;

  private static final int MAX_DRAFT_STATEMENTS = 46;

  /** Three classes and a relation: Customer with a contributing table, Order, and Product. */
  private record Scene(
      Ontology ontology,
      OntologyConcept customer,
      OntologyConcept order,
      OntologyConcept product,
      OntologyProperty name,
      OntologyProperty total,
      OntologyProperty placedBy,
      Table customers,
      Table notes,
      Table orders,
      Table products) {}

  private static Scene scene(final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept order = declareClass(ontology, "Order", ORDER);
    final OntologyConcept product = declareClass(ontology, "Product", PRODUCT);
    final DatabaseSchema schema = schema(ns);
    final Table customers =
        table(
            schema,
            "customers",
            column("id", ColumnDataType.BIGINT),
            column("name", ColumnDataType.VARCHAR));
    final Table notes =
        table(
            schema,
            "customer_notes",
            column("customer_id", ColumnDataType.BIGINT),
            column("note", ColumnDataType.VARCHAR));
    final Table orders =
        table(
            schema,
            "orders",
            column("id", ColumnDataType.BIGINT),
            column("customer_id", ColumnDataType.BIGINT),
            column("total", ColumnDataType.DECIMAL));
    final Table products =
        table(
            schema,
            "products",
            column("sku", ColumnDataType.VARCHAR),
            column("alias", ColumnDataType.VARCHAR));
    final OntologyProperty name = dataProperty(ontology, "name", customer);
    final OntologyProperty total = dataProperty(ontology, "total", order);
    final OntologyProperty placedBy = objectProperty(ontology, "placedBy", order, customer);
    put(
        admin(),
        customer,
        binding(customers, OntologyBindingRole.IDENTITY, "id")
            .withColumns(List.of(column(name, "name"))),
        0L);
    put(admin(), customer, binding(notes, OntologyBindingRole.CONTRIBUTING, "customer_id"), 1L);
    put(
        admin(),
        order,
        binding(orders, OntologyBindingRole.IDENTITY, "id")
            .withColumns(
                List.of(
                    column(total, "total"),
                    column(placedBy, "customer_id")
                        .withJoin(
                            join(customers, OntologyJoinStatus.CONFIRMED, "customer_id", "id")))),
        0L);
    put(admin(), product, binding(products, OntologyBindingRole.IDENTITY, "sku"), 0L);
    return new Scene(
        ontology, customer, order, product, name, total, placedBy, customers, notes, orders,
        products);
  }

  private static OntologyTableMappings service() {
    final var dao = Entity.getCollectionDAO();
    final Authorizer authorizer = Entity.getAuthorizer();
    return new OntologyTableMappings(
        new OntologyConceptBindingStore(dao, OntologyConceptBindingStore.registeredAssetTables()),
        dao,
        authorizer,
        Entity::getEntityRepository,
        (context, ontologyId) ->
            authorizer.authorize(
                context,
                new OperationContext(Entity.ONTOLOGY, MetadataOperation.EDIT_ALL),
                new ResourceContext<>(Entity.ONTOLOGY, ontologyId, null)));
  }

  private static Access as(final String user) {
    return new Access(null, new CatalogSecurityContext(() -> user, "https", "JWT", Set.of()));
  }

  private static OntologyTableMapping read(
      final String user, final Ontology ontology, final OntologyStatementVersion version) {
    return service().read(as(user), ontology.getId(), version);
  }

  /** A caller who holds every right but one: the right to view what they do not own. */
  private static String readerWhoViewsOnlyWhatTheyOwn(
      final RdfAccessFixtures fixtures, final String resource) {
    final var everything = fixtures.allowRole(MetadataOperation.ALL, EVERY_RESOURCE);
    final var denied = fixtures.denyRole(MetadataOperation.VIEW_BASIC, resource, NOT_THE_OWNER);
    final OpenMetadataClient client =
        OntologyBindingFixtures.client(
            fixtures.userToken("reader", List.of(everything.getId(), denied.getId())));
    return OntologyBindingFixtures.readerReference(client).getName();
  }

  private static EntityReference user(final String name) {
    return admin().users().getByName(name).getEntityReference();
  }

  private static void owns(final String reader, final Table table) {
    final String id = table.getId().toString();
    admin()
        .tables()
        .update(id, admin().tables().get(id, "owners").withOwners(List.of(user(reader))));
  }

  private static void owns(final String reader, final OntologyConcept type) {
    final String id = type.getId().toString();
    admin()
        .ontologyConcepts()
        .update(id, admin().ontologyConcepts().get(id, "owners").withOwners(List.of(user(reader))));
  }

  private static void owns(final String reader, final OntologyProperty property) {
    final String id = property.getId().toString();
    admin()
        .ontologyProperties()
        .update(
            id, admin().ontologyProperties().get(id, "owners").withOwners(List.of(user(reader))));
  }

  private static List<String> iris(final OntologyTableMapping mapping) {
    return mapping.classes().stream().map(type -> type.iri().toString()).toList();
  }

  private static List<String> tableNames(final ClassMapping type) {
    return type.tables().stream()
        .map(bound -> bound.table().fullyQualifiedName())
        .map(fqn -> fqn.substring(fqn.lastIndexOf('.') + 1))
        .toList();
  }

  private static ClassMapping of(final OntologyTableMapping mapping, final URI iri) {
    return mapping.classes().stream()
        .filter(type -> type.iri().equals(iri))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void anAdministratorReadsTheWholeMappingOfTheReleaseAndOfTheDraft(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());

    final OntologyTableMapping release = read("admin", scene.ontology(), null);
    final OntologyTableMapping draft =
        read("admin", scene.ontology(), OntologyStatementVersion.DRAFT);

    for (final OntologyTableMapping mapping : List.of(release, draft)) {
      assertEquals(List.of("urn:Customer", "urn:Order", "urn:Product"), iris(mapping));
      assertEquals(List.of("customers", "customer_notes"), tableNames(of(mapping, CUSTOMER)));
      assertEquals(List.of("orders"), tableNames(of(mapping, ORDER)));
      assertEquals(List.of("products"), tableNames(of(mapping, PRODUCT)));
      assertEquals(0, mapping.hiddenTables());
      assertEquals(0, mapping.hiddenClasses());
      assertEquals(0, mapping.hiddenProperties());
    }
    assertEquals(OntologyStatementVersion.RELEASE, release.version().getKind());
    assertEquals(OntologyStatementVersion.DRAFT, draft.version().getKind());
    final TableBinding orders = of(release, ORDER).tables().getFirst();
    assertEquals(OntologyBindingRole.IDENTITY, orders.role());
    assertEquals(List.of(List.of("id")), orders.subjectKey());
    assertNull(orders.rowFilter());
    assertEquals(1, orders.dataColumns().size());
    assertEquals(List.of("total"), orders.dataColumns().getFirst().columnPath());
    assertEquals(1, orders.relationColumns().size());
    final var relation = orders.relationColumns().getFirst();
    assertEquals(scene.placedBy().getIri(), relation.relationIri());
    assertEquals(List.of("customer_id"), relation.columnPath());
    assertEquals(OntologyJoinStatus.CONFIRMED, relation.join().status());
    assertEquals(scene.customers().getId(), relation.join().targetTableId());
    assertEquals(
        List.of(List.of("customer_id")),
        relation.join().on().stream().map(p -> p.child()).toList());
    assertEquals(
        List.of(List.of("id")), relation.join().on().stream().map(p -> p.parent()).toList());
    assertEquals(
        List.of("urn:Customer"),
        relation.join().objectClasses().stream().map(URI::toString).toList());
    assertEquals(List.of(), orders.absentFromVersion());
    assertEquals(List.of(), orders.missingColumns());
  }

  @Test
  void aReleaseNeedsAnActiveReleaseAndAnOntologyWithNoneIs404(final TestNamespace ns) {
    final Scene scene = scene(ns);

    final EntityNotFoundException none =
        assertThrows(EntityNotFoundException.class, () -> read("admin", scene.ontology(), null));
    assertEquals(
        "Ontology " + scene.ontology().getFullyQualifiedName() + " has no active release",
        none.getMessage());
    assertEquals(
        3, read("admin", scene.ontology(), OntologyStatementVersion.DRAFT).classes().size());
  }

  @Test
  void aReaderWhoMayNotViewATableReadsTheRestAndOneHiddenTable(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    try (var fixtures = new RdfAccessFixtures("mapTb" + ns.shortPrefix())) {
      final String reader = readerWhoViewsOnlyWhatTheyOwn(fixtures, Entity.TABLE);
      for (final Table table : List.of(scene.customers(), scene.orders(), scene.products())) {
        owns(reader, table);
      }

      final OntologyTableMapping seen = read(reader, scene.ontology(), null);

      assertEquals(List.of("urn:Customer", "urn:Order", "urn:Product"), iris(seen));
      assertEquals(List.of("customers"), tableNames(of(seen, CUSTOMER)));
      assertEquals(List.of("orders"), tableNames(of(seen, ORDER)));
      assertEquals(List.of("products"), tableNames(of(seen, PRODUCT)));
      assertEquals(1, seen.hiddenTables());
      assertEquals(0, seen.hiddenClasses());
      assertEquals(0, seen.hiddenProperties());
      assertNamesNothingOf(seen, scene.notes().getId().toString(), "customer_notes");
    }
  }

  @Test
  void aReaderWhoMayNotViewTheJoinTargetCountsItAndSeesNoRelationColumn(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    try (var fixtures = new RdfAccessFixtures("mapJn" + ns.shortPrefix())) {
      final String reader = readerWhoViewsOnlyWhatTheyOwn(fixtures, Entity.TABLE);
      owns(reader, scene.orders());
      owns(reader, scene.products());
      owns(reader, scene.notes());

      final OntologyTableMapping seen = read(reader, scene.ontology(), null);

      assertEquals(List.of(), of(seen, ORDER).tables().getFirst().relationColumns());
      assertEquals(List.of("customer_notes"), tableNames(of(seen, CUSTOMER)));
      assertEquals(1, seen.hiddenTables());
      assertNamesNothingOf(seen, scene.customers().getId().toString(), "\"customers\"");
    }
  }

  @Test
  void aReaderWhoMayNotViewAClassReadsTheOthersAndOneHiddenClass(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    try (var fixtures = new RdfAccessFixtures("mapCl" + ns.shortPrefix())) {
      final String reader = readerWhoViewsOnlyWhatTheyOwn(fixtures, Entity.ONTOLOGY_CONCEPT);
      owns(reader, scene.customer());
      owns(reader, scene.order());

      final OntologyTableMapping seen = read(reader, scene.ontology(), null);

      assertEquals(List.of("urn:Customer", "urn:Order"), iris(seen));
      assertEquals(1, seen.hiddenClasses());
      assertEquals(0, seen.hiddenTables());
      assertEquals(0, seen.hiddenProperties());
      assertNamesNothingOf(seen, scene.product().getId().toString(), "Product", "products");
    }
  }

  @Test
  void aReaderWhoMayNotViewAPropertyReadsTheOthersAndOneHiddenProperty(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    try (var fixtures = new RdfAccessFixtures("mapPr" + ns.shortPrefix())) {
      final String reader = readerWhoViewsOnlyWhatTheyOwn(fixtures, Entity.ONTOLOGY_PROPERTY);
      owns(reader, scene.total());
      owns(reader, scene.placedBy());

      final OntologyTableMapping seen = read(reader, scene.ontology(), null);

      assertEquals(List.of(), of(seen, CUSTOMER).tables().getFirst().dataColumns());
      assertEquals(1, of(seen, ORDER).tables().getFirst().dataColumns().size());
      assertEquals(1, of(seen, ORDER).tables().getFirst().relationColumns().size());
      assertEquals(1, seen.hiddenProperties());
      assertEquals(0, seen.hiddenTables());
      assertEquals(0, seen.hiddenClasses());
      assertNamesNothingOf(seen, scene.name().getId().toString(), "urn:name");
    }
  }

  private static void assertNamesNothingOf(
      final OntologyTableMapping mapping, final String... hidden) {
    final String text = mapping.toString();
    final String json = org.openmetadata.schema.utils.JsonUtils.pojoToJson(mapping);
    for (final String name : hidden) {
      assertFalse(text.contains(name), name);
      assertFalse(json.contains(name), name);
    }
  }

  @Test
  void theDraftNeedsTheRightToReadTheWorkingDraftAndTheReleaseDoesNot(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    try (var fixtures = new RdfAccessFixtures("mapDr" + ns.shortPrefix())) {
      final var everything = fixtures.allowRole(MetadataOperation.ALL, EVERY_RESOURCE);
      final var noEdit = fixtures.denyRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY);
      final var viewer =
          OntologyBindingFixtures.client(
              fixtures.userToken("viewer", List.of(everything.getId(), noEdit.getId())));
      final String user = OntologyBindingFixtures.readerReference(viewer).getName();
      final var editor =
          OntologyBindingFixtures.client(fixtures.userToken("editor", List.of(everything.getId())));
      final String editorName = OntologyBindingFixtures.readerReference(editor).getName();

      assertThrows(
          AuthorizationException.class,
          () -> read(user, scene.ontology(), OntologyStatementVersion.DRAFT));
      assertEquals(3, read(user, scene.ontology(), null).classes().size());
      assertEquals(
          3, read(editorName, scene.ontology(), OntologyStatementVersion.DRAFT).classes().size());
    }
  }

  @Test
  void aReadLogsOnlyCountsAndNeverAHiddenName(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    final Logger logger = (Logger) LoggerFactory.getLogger(OntologyTableMappings.class);
    final Level before = logger.getLevel();
    final Thread callingThread = Thread.currentThread();
    final List<String> captured = new CopyOnWriteArrayList<>();
    // Filter to the calling thread with a thread-safe list so concurrent reads in sibling methods
    // cannot pollute the captured log lines or race on an unsynchronized ArrayList.
    final AppenderBase<ILoggingEvent> lines =
        new AppenderBase<>() {
          @Override
          protected void append(final ILoggingEvent event) {
            if (Thread.currentThread() == callingThread) {
              captured.add(event.getFormattedMessage());
            }
          }
        };
    lines.start();
    logger.addAppender(lines);
    logger.setLevel(Level.DEBUG);
    try (var fixtures = new RdfAccessFixtures("mapLg" + ns.shortPrefix())) {
      final String reader = readerWhoViewsOnlyWhatTheyOwn(fixtures, Entity.TABLE);
      owns(reader, scene.customers());
      owns(reader, scene.orders());
      owns(reader, scene.products());

      read(reader, scene.ontology(), null);

      assertEquals(1, captured.size());
      assertEquals(
          "Read the table mapping of ontology "
              + scene.ontology().getId()
              + ": 3 classes, 1 hidden tables, 0 hidden classes, 0 hidden properties",
          captured.getFirst());
    } finally {
      logger.detachAppender(lines);
      lines.stop();
      logger.setLevel(before);
    }
  }

  /** Counts the table row reads of the reading thread and writes a binding after each. */
  private static final class WriteAfterBindingRows implements SqlLogger {
    private final Thread reader = Thread.currentThread();
    private final AtomicInteger writes = new AtomicInteger();
    private final int most;
    private final Runnable write;

    WriteAfterBindingRows(final int most, final Runnable write) {
      this.most = most;
      this.write = write;
    }

    @Override
    public void logAfterExecution(final StatementContext context) {
      final String sql = context.getRenderedSql().toLowerCase(java.util.Locale.ROOT);
      if (Thread.currentThread() == reader
          && sql.contains("from ontology_concept_binding")
          && sql.contains("bindingorder")
          && writes.get() < most) {
        writes.incrementAndGet();
        write.run();
      }
    }
  }

  private static Runnable flipProductKey(final Scene scene) {
    final AtomicInteger flips = new AtomicInteger();
    return () -> {
      final String key = flips.getAndIncrement() % 2 == 0 ? "alias" : "sku";
      put(
          admin(),
          scene.product(),
          binding(scene.products(), OntologyBindingRole.IDENTITY, key),
          bindings(admin(), scene.product()).getRevision());
    };
  }

  @Test
  void aBindingChangedWhileTheRowsAreReadGivesTheNewMappingAndNeverAMix(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    final var changing = new WriteAfterBindingRows(1, flipProductKey(scene));
    final OntologyTableMapping seen;
    try (var ignored = JdbiSqlLoggerRegistry.register(Entity.getJdbi(), changing)) {
      seen = read("admin", scene.ontology(), null);
    }

    assertEquals(1, changing.writes.get());
    assertEquals(List.of(List.of("alias")), of(seen, PRODUCT).tables().getFirst().subjectKey());
    assertEquals(List.of(List.of("id")), of(seen, ORDER).tables().getFirst().subjectKey());
  }

  /** Writes once, after the first statement of the reading thread that holds {@code fragment}. */
  private static final class WriteAfterStatement implements SqlLogger {
    private final Thread reader = Thread.currentThread();
    private final AtomicInteger writes = new AtomicInteger();
    private final String fragment;
    private final Runnable write;

    WriteAfterStatement(final String fragment, final Runnable write) {
      this.fragment = fragment;
      this.write = write;
    }

    @Override
    public void logAfterExecution(final StatementContext context) {
      final String sql = context.getRenderedSql().toLowerCase(java.util.Locale.ROOT);
      if (Thread.currentThread() == reader
          && sql.contains(fragment)
          && writes.getAndIncrement() == 0) {
        write.run();
      }
    }
  }

  @Test
  void aClassBoundForTheFirstTimeWhileTheDraftIsReadGivesBothClassesWithTheirNewKeysNeverAMix(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept bound = declareClass(ontology, "Bound", URI.create("urn:Bound"));
    final OntologyConcept later = declareClass(ontology, "Later", URI.create("urn:Later"));
    final DatabaseSchema schema = schema(ns);
    final Table boundRows =
        table(
            schema,
            "bound_rows",
            column("id", ColumnDataType.BIGINT),
            column("alt", ColumnDataType.BIGINT));
    final Table laterRows = table(schema, "later_rows", column("id", ColumnDataType.BIGINT));
    put(admin(), bound, binding(boundRows, OntologyBindingRole.IDENTITY, "id"), 0L);
    final Runnable bindsThenRekeys =
        () -> {
          put(admin(), later, binding(laterRows, OntologyBindingRole.IDENTITY, "id"), 0L);
          put(
              admin(),
              bound,
              binding(boundRows, OntologyBindingRole.IDENTITY, "alt"),
              bindings(admin(), bound).getRevision());
        };
    final var changing = new WriteAfterStatement("assetcount", bindsThenRekeys);
    OntologyTableMapping seen = null;
    ClientErrorException refused = null;
    try (var ignored = JdbiSqlLoggerRegistry.register(Entity.getJdbi(), changing)) {
      seen = read("admin", ontology, OntologyStatementVersion.DRAFT);
    } catch (final ClientErrorException conflict) {
      refused = conflict;
    }

    assertTrue(changing.writes.get() >= 1);
    if (refused != null) {
      assertEquals(409, refused.getResponse().getStatus());
    } else {
      assertEquals(List.of("urn:Bound", "urn:Later"), iris(seen));
      assertEquals(
          List.of(List.of("alt")),
          of(seen, URI.create("urn:Bound")).tables().getFirst().subjectKey());
      assertEquals(
          List.of(List.of("id")),
          of(seen, URI.create("urn:Later")).tables().getFirst().subjectKey());
    }
  }

  @Test
  void aBindingThatKeepsChangingIsA409AfterThreeReads(final TestNamespace ns) {
    final Scene scene = scene(ns);
    activate(ns, scene.ontology());
    final var changing = new WriteAfterBindingRows(Integer.MAX_VALUE, flipProductKey(scene));
    final ClientErrorException refused;
    try (var ignored = JdbiSqlLoggerRegistry.register(Entity.getJdbi(), changing)) {
      refused =
          assertThrows(ClientErrorException.class, () -> read("admin", scene.ontology(), null));
    }

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "The table bindings changed while the mapping was read. Ask again", refused.getMessage());
    assertEquals(3, changing.writes.get());
  }

  @Test
  void aVersionOf300ClassesAndFilteredBindingsCostsTheSameStatementsAsOneOfThree(
      final TestNamespace ns) {
    final Scene small = scene(ns);
    activate(ns, small.ontology());
    final Ontology ontology = createOntology(ns, "wide");
    final DatabaseSchema schema = schema(ns);
    final Table rows =
        table(
            schema,
            "rows",
            column("id", ColumnDataType.BIGINT),
            column("kind", ColumnDataType.VARCHAR));
    final Table extras =
        table(
            schema,
            "extras",
            column("row_id", ColumnDataType.BIGINT),
            column("note", ColumnDataType.VARCHAR));
    final List<OntologyConcept> classes = new ArrayList<>();
    IntStream.range(0, CLASSES)
        .forEach(
            index -> {
              final OntologyConcept type =
                  declareClass(ontology, "Kind" + index, URI.create("urn:Kind" + index));
              classes.add(type);
              put(
                  admin(),
                  type,
                  binding(rows, OntologyBindingRole.IDENTITY, "id")
                      .withRowFilter(filter("kind", OntologyRowFilterOperator.EQUALS, "k" + index)),
                  0L);
              put(admin(), type, binding(extras, OntologyBindingRole.CONTRIBUTING, "row_id"), 1L);
            });
    final OntologyProperty follows =
        objectProperty(ontology, "follows", classes.get(0), classes.get(1));
    put(
        admin(),
        classes.get(0),
        binding(rows, OntologyBindingRole.IDENTITY, "id")
            .withRowFilter(filter("kind", OntologyRowFilterOperator.EQUALS, "k0"))
            .withColumns(
                List.of(
                    column(follows, "id")
                        .withJoin(join(rows, OntologyJoinStatus.CONFIRMED, "id", "id")))),
        2L);
    activate(ns, ontology);

    final int threeRelease = statements(small.ontology(), null);
    final int threeDraft = statements(small.ontology(), OntologyStatementVersion.DRAFT);
    final int release = statements(ontology, null);
    final int draft = statements(ontology, OntologyStatementVersion.DRAFT);

    System.out.printf(
        "TABLE-MAPPING-COST threeRelease=%d threeDraft=%d release300=%d draft300=%d%n",
        threeRelease, threeDraft, release, draft);
    assertEquals(CLASSES, read("admin", ontology, null).classes().size());
    assertEquals(
        2 * CLASSES,
        read("admin", ontology, null).classes().stream()
            .mapToInt(type -> type.tables().size())
            .sum());
    assertTrue(threeRelease <= MAX_RELEASE_STATEMENTS, "release read of 3 classes " + threeRelease);
    assertTrue(threeDraft <= MAX_DRAFT_STATEMENTS, "draft read of 3 classes " + threeDraft);
    assertTrue(
        release <= threeRelease,
        "release read: %d for 300, %d for 3".formatted(release, threeRelease));
    assertTrue(
        draft <= threeDraft, "draft read: %d for 300, %d for 3".formatted(draft, threeDraft));
  }

  private static int statements(final Ontology ontology, final OntologyStatementVersion version) {
    read("admin", ontology, version);
    final SqlQueryCounter counter = new SqlQueryCounter(Entity.getJdbi(), "");
    try {
      read("admin", ontology, version);
      return counter.count();
    } finally {
      counter.close();
    }
  }
}

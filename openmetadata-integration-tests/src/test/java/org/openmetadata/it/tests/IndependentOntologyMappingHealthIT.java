package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.health;
import static org.openmetadata.it.tests.OntologyMappingFixtures.join;
import static org.openmetadata.it.tests.OntologyMappingFixtures.objectProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.setMappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.summary;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntry;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntryType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The mapping health read lists what the table bindings of an ontology's classes still need,
 * from catalog metadata alone.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyMappingHealthIT extends BaseOntologyApprovalIT {
  @Test
  void bindingsWrittenWithoutARoleAreUnassignedAndTheirClassHasNoIdentityTable(
      final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    final Table customers = customers(schema);
    put(admin(), order, binding(orders), 0L);
    put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "id"), 0L);

    final var report = health(admin(), ontology, "");

    assertEquals(
        List.of("noIdentityTable Order -", "unassignedBinding Order orders"),
        summary(report.getEntries()));
    assertEquals(order.getId(), report.getEntries().getFirst().getConcept().getId());
    assertEquals(orders.getId(), report.getEntries().getLast().getAsset().getId());
    assertNull(report.getMappingSource());
    assertNull(report.getAfter());
  }

  @Test
  void bindingsAcrossTwoDatabasesAreReportedAndLeftAsTheyAre(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var sales = schema(ns);
    final var marketing = schema(ns);
    final Table orders = orders(sales);
    final Table customers = customers(marketing);
    put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 0L);
    put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "id"), 0L);
    final var ordersBefore = bindings(admin(), order);
    final var customersBefore = bindings(admin(), customer);

    final var spanning = health(admin(), ontology, "").getEntries();

    assertEquals(List.of("multipleDatabases - -"), summary(spanning));
    assertEquals(
        Set.of(sales.getDatabase().getId(), marketing.getDatabase().getId()),
        spanning.getFirst().getDatabases().stream()
            .map(EntityReference::getId)
            .collect(Collectors.toSet()));

    setMappingSource(admin(), ontology, sales.getDatabase());
    final var report = health(admin(), ontology, "");

    assertEquals(sales.getDatabase().getId(), report.getMappingSource().getId());
    assertEquals(List.of("outsideMappingSource Customer customers"), summary(report.getEntries()));
    assertEquals(
        List.of(marketing.getDatabase().getId()),
        report.getEntries().getFirst().getDatabases().stream()
            .map(EntityReference::getId)
            .toList());
    assertEquals(ordersBefore, bindings(admin(), order));
    assertEquals(customersBefore, bindings(admin(), customer));
  }

  @Test
  void aContributingKeyThatDoesNotPairWithTheIdentityKeyIsReported(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    final Table shipments =
        table(
            schema,
            "shipments",
            column("tenant_code", ColumnDataType.INT),
            column("order_ref", ColumnDataType.INT));
    final Table refunds = table(schema, "refunds", column("order_ref", ColumnDataType.BIGINT));
    put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "tenant", "order_id"), 0L);
    put(
        admin(),
        order,
        binding(shipments, OntologyBindingRole.CONTRIBUTING, "tenant_code", "order_ref"),
        1L);
    put(admin(), order, binding(refunds, OntologyBindingRole.CONTRIBUTING, "order_ref"), 2L);

    final var entries = health(admin(), ontology, "").getEntries();

    assertEquals(
        Set.of("keyTypeMismatch Order shipments", "keyLengthMismatch Order refunds"),
        Set.copyOf(summary(entries)));
    final var types = entry(entries, OntologyMappingHealthEntryType.KEY_TYPE_MISMATCH);
    assertEquals(orders.getId(), types.getRelatedAsset().getId());
    assertEquals(List.of("tenant_code"), types.getColumnPath());
    assertEquals(ColumnDataType.INT, types.getDataType());
    assertEquals(List.of("tenant"), types.getRelatedColumnPath());
    assertEquals(ColumnDataType.VARCHAR, types.getRelatedDataType());
    final var lengths = entry(entries, OntologyMappingHealthEntryType.KEY_LENGTH_MISMATCH);
    assertEquals(orders.getId(), lengths.getRelatedAsset().getId());
    assertEquals(1, lengths.getKeyLength());
    assertEquals(2, lengths.getRelatedKeyLength());
  }

  @Test
  void anUnconfirmedJoinAndJoinColumnsOfDifferentKindsAreReported(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    final Table customers = customers(schema);
    final var placedBy = objectProperty(ontology, "placedBy", order, customer);
    final var soldIn = objectProperty(ontology, "soldIn", order, customer);
    put(
        admin(),
        order,
        binding(orders, OntologyBindingRole.IDENTITY, "order_id")
            .withColumns(
                List.of(
                    column(placedBy, "customer_id")
                        .withJoin(
                            join(customers, OntologyJoinStatus.INFERRED, "customer_id", "id")),
                    column(soldIn, "tenant")
                        .withJoin(join(customers, OntologyJoinStatus.CONFIRMED, "tenant", "id")))),
        0L);

    final var entries = health(admin(), ontology, "").getEntries();

    assertEquals(
        Set.of("joinNotConfirmed Order orders", "joinTypeMismatch Order orders"),
        Set.copyOf(summary(entries)));
    final var inferred = entry(entries, OntologyMappingHealthEntryType.JOIN_NOT_CONFIRMED);
    assertEquals(placedBy.getId(), inferred.getProperty().getId());
    assertEquals(List.of("customer_id"), inferred.getColumnPath());
    assertEquals(customers.getId(), inferred.getRelatedAsset().getId());
    final var mismatch = entry(entries, OntologyMappingHealthEntryType.JOIN_TYPE_MISMATCH);
    assertEquals(soldIn.getId(), mismatch.getProperty().getId());
    assertEquals(List.of("tenant"), mismatch.getColumnPath());
    assertEquals(ColumnDataType.VARCHAR, mismatch.getDataType());
    assertEquals(List.of("id"), mismatch.getRelatedColumnPath());
    assertEquals(ColumnDataType.BIGINT, mismatch.getRelatedDataType());
    assertEquals(customers.getId(), mismatch.getRelatedAsset().getId());
  }

  @Test
  void aRelationColumnStoredWithoutAJoinIsReported(final TestNamespace ns) {
    assumeFalse(OssTestServer.isExternalMode(), "Seeds a row as it was written before joins");
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final Table orders = orders(schema(ns));
    final var placedBy = objectProperty(ontology, "placedBy", order, customer);
    try {
      insertRelationColumnWithoutJoin(order, orders, placedBy);

      final var entries = health(admin(), ontology, "").getEntries();

      assertEquals(
          List.of(
              "noIdentityTable Order -",
              "unassignedBinding Order orders",
              "relationColumnWithoutJoin Order orders"),
          summary(entries));
      assertEquals(placedBy.getId(), entries.getLast().getProperty().getId());
      assertEquals(List.of("customer_id"), entries.getLast().getColumnPath());
      final var stored = bindings(admin(), order).getAssets().getFirst();
      assertNull(stored.getRole());
      assertNull(stored.getSubjectKey());
      assertNull(stored.getColumns().getFirst().getJoin());
    } finally {
      Entity.getCollectionDAO().ontologyConceptBindingDAO().deleteConcept(order.getId());
    }
  }

  @Test
  void anUnmappedRelationBetweenTwoMappedClassesIsReported(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    final Table customers = customers(schema);
    final var placedBy = objectProperty(ontology, "placedBy", order, customer);
    setMappingSource(admin(), ontology, schema.getDatabase());
    put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 0L);
    put(admin(), customer, binding(customers, OntologyBindingRole.IDENTITY, "id"), 0L);

    final var entries = health(admin(), ontology, "").getEntries();

    assertEquals(List.of("relationWithoutJoin Order orders"), summary(entries));
    assertEquals(placedBy.getId(), entries.getFirst().getProperty().getId());
    assertEquals(customers.getId(), entries.getFirst().getRelatedAsset().getId());
  }

  @Test
  void pagesReportAClassOnceAndASpanOfDatabasesWheneverAPageFindsANewOne(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final Table first = table(schema(ns), "orders_a", column("order_id", ColumnDataType.BIGINT));
    final Table second = table(schema(ns), "orders_b", column("order_id", ColumnDataType.BIGINT));
    final Table third = table(schema(ns), "orders_c", column("order_id", ColumnDataType.BIGINT));
    put(admin(), order, binding(first), 0L);
    put(admin(), order, binding(second), 1L);
    put(admin(), order, binding(third), 2L);
    final List<String> names =
        List.of(first, second, third).stream()
            .sorted(Comparator.comparing(table -> table.getId().toString()))
            .map(Table::getName)
            .toList();

    final List<List<OntologyMappingHealthEntry>> pages = new ArrayList<>();
    String after = "";
    do {
      final var page = health(admin(), ontology, "?limit=1" + after);
      pages.add(page.getEntries());
      after = page.getAfter() == null ? null : "&after=" + page.getAfter();
    } while (after != null);

    assertEquals(
        List.of(
            List.of("noIdentityTable Order -", "unassignedBinding Order " + names.get(0)),
            List.of("unassignedBinding Order " + names.get(1), "multipleDatabases - -"),
            List.of("unassignedBinding Order " + names.get(2), "multipleDatabases - -")),
        pages.stream().map(OntologyMappingFixtures::summary).toList());
    assertEquals(2, pages.get(1).getLast().getDatabases().size());
    assertEquals(3, pages.get(2).getLast().getDatabases().size());
    assertEquals(
        List.of(
            "noIdentityTable Order -",
            "unassignedBinding Order " + names.get(0),
            "unassignedBinding Order " + names.get(1),
            "unassignedBinding Order " + names.get(2),
            "multipleDatabases - -"),
        summary(health(admin(), ontology, "?limit=100").getEntries()));
  }

  @Test
  void aReaderGetsNoFindingForATableTheyCannotView(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    put(admin(), order, binding(orders(schema)), 0L);
    try (var fixtures = new RdfAccessFixtures("mappingHealth" + ns.shortPrefix())) {
      final var reader = OntologyBindingFixtures.ownerReader(fixtures, Entity.TABLE);
      final Table owned =
          OntologyMappingFixtures.ownedTable(
              schema,
              "owned_orders",
              OntologyBindingFixtures.readerReference(reader),
              column("order_id", ColumnDataType.BIGINT));

      assertEquals(List.of(), health(reader, ontology, "").getEntries());

      put(admin(), order, binding(owned), 1L);
      assertEquals(
          List.of("noIdentityTable Order -", "unassignedBinding Order owned_orders"),
          summary(health(reader, ontology, "").getEntries()));
      assertEquals(3, health(admin(), ontology, "").getEntries().size());
    }
  }

  @Test
  void aReaderWhoCannotViewTheIdentityTableSeesNeitherAMissingIdentityNorItsName(
      final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "tenant", "order_id"), 0L);
    try (var fixtures = new RdfAccessFixtures("hiddenIdentity" + ns.shortPrefix())) {
      final var reader = OntologyBindingFixtures.ownerReader(fixtures, Entity.TABLE);
      final Table shipments =
          OntologyMappingFixtures.ownedTable(
              schema,
              "owned_shipments",
              OntologyBindingFixtures.readerReference(reader),
              column("order_ref", ColumnDataType.BIGINT));
      put(admin(), order, binding(shipments, OntologyBindingRole.CONTRIBUTING, "order_ref"), 1L);

      final var seen = health(reader, ontology, "");

      assertEquals(List.of(), seen.getEntries());
      final String body = JsonUtils.pojoToJson(seen);
      assertFalse(body.contains(orders.getName()), body);
      assertFalse(body.contains(orders.getId().toString()), body);
      assertEquals(
          List.of("keyLengthMismatch Order owned_shipments"),
          summary(health(admin(), ontology, "").getEntries()));
    }
  }

  @Test
  void aCallerWhoCannotViewTheOntologyIsRefusedAndABadCursorIsRejected(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    assertStatus(400, () -> health(admin(), ontology, "?after=not-a-cursor"));
    assertStatus(400, () -> health(admin(), ontology, "?limit=101"));
    assertNotNull(health(admin(), ontology, "?limit=100").getEntries());
    try (var fixtures = new RdfAccessFixtures("mappingHealthDenied" + ns.shortPrefix())) {
      final var hidden = fixtures.denyRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY);
      final var stranger =
          OntologyBindingFixtures.client(fixtures.userToken("stranger", List.of(hidden.getId())));

      assertStatus(403, () -> health(stranger, ontology, ""));
    }
  }

  /** A row as the binding API wrote it before a relation column needed a join. */
  private static void insertRelationColumnWithoutJoin(
      final OntologyConcept concept, final Table table, final OntologyProperty property) {
    Entity.getCollectionDAO()
        .ontologyConceptBindingDAO()
        .upsert(
            new StoredBinding(
                concept.getId().toString(),
                table.getId().toString(),
                Entity.TABLE,
                FullyQualifiedName.buildHash(table.getFullyQualifiedName()),
                "[{\"propertyId\":\"%s\",\"columnPath\":[\"customer_id\"]}]"
                    .formatted(property.getId()),
                null,
                null,
                null));
  }

  private static OntologyMappingHealthEntry entry(
      final List<OntologyMappingHealthEntry> entries, final OntologyMappingHealthEntryType type) {
    return entries.stream().filter(entry -> entry.getType() == type).findFirst().orElseThrow();
  }

  private static Table orders(final DatabaseSchema schema) {
    return table(
        schema,
        "orders",
        column("tenant", ColumnDataType.VARCHAR),
        column("order_id", ColumnDataType.BIGINT),
        column("customer_id", ColumnDataType.BIGINT));
  }

  private static Table customers(final DatabaseSchema schema) {
    return table(schema, "customers", column("id", ColumnDataType.BIGINT));
  }

  private static void assertStatus(final int status, final Runnable request) {
    assertEquals(status, assertThrows(OpenMetadataException.class, request::run).getStatusCode());
  }
}

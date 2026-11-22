package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyMappingFixtures.bindingsPath;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.conceptsBoundTo;
import static org.openmetadata.it.tests.OntologyMappingFixtures.dataProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.join;
import static org.openmetadata.it.tests.OntologyMappingFixtures.objectProperty;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ownedTable;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.setMappingSource;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;
import static org.openmetadata.it.tests.OntologyMappingFixtures.unbind;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * What a table binding may carry and what each write of one must satisfy: a role with its subject
 * key, one row filter, and a join on every column bound to an OBJECT property.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyTableBindingIT extends BaseOntologyApprovalIT {
  private static final String SECOND_IDENTITY_TABLE =
      "A class has at most one identity table. Change the role of the current one or remove its binding first";
  private static final String OUTSIDE_MAPPING_SOURCE =
      "Once an ontology names a mapping source, every table binding must sit in that database";

  @Test
  void aTableBindingKeepsItsRoleKeyFilterAndJoinAndReadsThemBack(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final Table customers = customers(schema);
    final Table orders = orders(schema);
    final var placedBy = objectProperty(ontology, "placedBy", order, customer);
    final var total = dataProperty(ontology, "total", order);
    final var asset =
        binding(orders, OntologyBindingRole.IDENTITY, "tenant", "order_id")
            .withRowFilter(filter("status", OntologyRowFilterOperator.NOT_EQUALS, "DELETED"))
            .withColumns(
                List.of(
                    column(total, "total"),
                    column(placedBy, "customer_id")
                        .withJoin(
                            join(customers, OntologyJoinStatus.INFERRED, "customer_id", "id"))));

    final var saved = put(admin(), order, asset, 0L);

    assertEquals(1L, saved.getRevision());
    assertEquals(saved, bindings(admin(), order));
    final var stored = saved.getAssets().getFirst();
    assertEquals(OntologyBindingRole.IDENTITY, stored.getRole());
    assertEquals(List.of(List.of("tenant"), List.of("order_id")), stored.getSubjectKey());
    assertEquals(List.of("status"), stored.getRowFilter().getColumn());
    assertEquals(OntologyRowFilterOperator.NOT_EQUALS, stored.getRowFilter().getOperator());
    assertEquals("DELETED", stored.getRowFilter().getValue());
    final var relation =
        stored.getColumns().stream()
            .filter(column -> column.getPropertyId().equals(placedBy.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(customers.getId(), relation.getJoin().getTargetAssetId());
    assertEquals(OntologyJoinStatus.INFERRED, relation.getJoin().getStatus());
    assertEquals(List.of("customer_id"), relation.getJoin().getOn().getFirst().getChild());
    assertEquals(List.of("id"), relation.getJoin().getOn().getFirst().getParent());
    assertEquals(
        customers.getFullyQualifiedName(), relation.getJoinTarget().getFullyQualifiedName());
    final var linked =
        conceptsBoundTo(admin(), orders).getLinks().getFirst().getColumns().stream()
            .filter(column -> column.getPropertyId().equals(placedBy.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(customers.getId(), linked.getJoin().getTargetAssetId());
    assertEquals(customers.getId(), linked.getJoinTarget().getId());
    assertEquals(1L, put(admin(), order, asset, 1L).getRevision());
  }

  @Test
  void aBindingWrittenWithoutARoleReadsBackWithNoRoleNoKeyAndNoFilter(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));

    put(admin(), order, binding(orders).withColumns(List.of()), 0L);

    final String body =
        admin().getHttpClient().executeForString(HttpMethod.GET, bindingsPath(order), null);
    assertTrue(body.contains(orders.getId().toString()));
    for (final String field : List.of("\"role\"", "\"subjectKey\"", "\"rowFilter\"")) {
      assertFalse(body.contains(field), field);
    }
    final var stored = bindings(admin(), order).getAssets().getFirst();
    assertNull(stored.getRole());
    assertNull(stored.getSubjectKey());
    assertNull(stored.getRowFilter());
  }

  @Test
  void aSecondIdentityTableForOneClassIsRejectedWithTheRule(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    final Table archive =
        table(schema, "orders_archive", column("order_id", ColumnDataType.BIGINT));
    put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 0L);

    assertRejected(
        SECOND_IDENTITY_TABLE,
        () -> put(admin(), order, binding(archive, OntologyBindingRole.IDENTITY, "order_id"), 1L));

    assertEquals(1L, bindings(admin(), order).getRevision());
    put(admin(), order, binding(archive, OntologyBindingRole.CONTRIBUTING, "order_id"), 1L);
    put(admin(), order, binding(orders, OntologyBindingRole.CONTRIBUTING, "order_id"), 2L);
    assertEquals(
        4L,
        put(admin(), order, binding(archive, OntologyBindingRole.IDENTITY, "order_id"), 3L)
            .getRevision());
    assertEquals(
        1L,
        put(admin(), customer, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 0L)
            .getRevision());
  }

  @Test
  void aClassWhoseIdentityTableWasDeletedTakesAnotherIdentityTable(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final Table orders = orders(schema);
    final Table archive =
        table(schema, "orders_archive", column("order_id", ColumnDataType.BIGINT));
    put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 0L);

    admin().tables().delete(orders.getId());

    final var saved =
        put(admin(), order, binding(archive, OntologyBindingRole.IDENTITY, "order_id"), 1L);
    assertEquals(2L, saved.getRevision());
    assertEquals(
        List.of(archive.getId()),
        saved.getAssets().stream().map(asset -> asset.getAssetId()).toList());
    assertEquals(OntologyBindingRole.IDENTITY, saved.getAssets().getFirst().getRole());
  }

  @Test
  void aRoleNeedsKeyColumnsOfTheBoundTable(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));

    assertRejected(
        "A role and a subject key are set together",
        () -> put(admin(), order, binding(orders).withRole(OntologyBindingRole.IDENTITY), 0L));
    assertRejected(
        "A role and a subject key are set together",
        () ->
            put(admin(), order, binding(orders).withSubjectKey(List.of(List.of("order_id"))), 0L));
    assertRejected(
        "Every subject key column must exist in the bound table",
        () -> put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "missing"), 0L));
    assertEquals(List.of(), bindings(admin(), order).getAssets());
  }

  @Test
  void onlyATableBindingTakesARole(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var topic = TopicTestFactory.createSimple(ns);
    final var asset =
        new OntologyAssetBinding()
            .withAssetType(OntologyBindingAssetType.TOPIC)
            .withAssetId(topic.getId())
            .withRole(OntologyBindingRole.IDENTITY)
            .withSubjectKey(List.of(List.of("order_id")));

    assertRejected(
        "Only table bindings take a role, a subject key or a row filter",
        () -> put(admin(), order, asset, 0L));
  }

  @Test
  void aRowFilterWriteNeedsViewSampleDataOnTheTable(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));
    final var open = filter("status", OntologyRowFilterOperator.EQUALS, "OPEN");
    final var closed = filter("status", OntologyRowFilterOperator.EQUALS, "CLOSED");
    try (var fixtures = new RdfAccessFixtures("rowFilter" + ns.shortPrefix())) {
      final var noSamples = fixtures.denyRole(MetadataOperation.VIEW_SAMPLE_DATA, Entity.TABLE);
      final var editor = fixtures.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CONCEPT);
      final var client =
          OntologyBindingFixtures.client(
              fixtures.userToken("editor", List.of(noSamples.getId(), editor.getId())));

      assertStatus(403, () -> put(client, order, binding(orders).withRowFilter(open), 0L));
      assertEquals(List.of(), bindings(admin(), order).getAssets());
      assertEquals(1L, put(client, order, binding(orders), 0L).getRevision());

      final var filtered = put(admin(), order, binding(orders).withRowFilter(open), 1L);
      assertEquals(open, filtered.getAssets().getFirst().getRowFilter());
      assertEquals(open, bindings(client, order).getAssets().getFirst().getRowFilter());

      assertStatus(403, () -> put(client, order, binding(orders).withRowFilter(closed), 2L));
      final var keyed =
          put(
              client,
              order,
              binding(orders, OntologyBindingRole.IDENTITY, "order_id").withRowFilter(open),
              2L);
      assertEquals(open, keyed.getAssets().getFirst().getRowFilter());
      assertEquals(OntologyBindingRole.IDENTITY, keyed.getAssets().getFirst().getRole());
      final var cleared =
          put(client, order, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 3L);
      assertNull(cleared.getAssets().getFirst().getRowFilter());
    }
  }

  @Test
  void aWriterSetsARowFilterOnATableWhoseSampleDataTheyMayViewAndOnNoOther(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final var open = filter("status", OntologyRowFilterOperator.EQUALS, "OPEN");
    try (var fixtures = new RdfAccessFixtures("ownFilter" + ns.shortPrefix())) {
      final var ownedOnly =
          fixtures.denyRole(MetadataOperation.VIEW_SAMPLE_DATA, Entity.TABLE, "!isOwner()");
      final var editor = fixtures.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CONCEPT);
      final var client =
          OntologyBindingFixtures.client(
              fixtures.userToken("editor", List.of(ownedOnly.getId(), editor.getId())));
      final Table owned =
          ownedTable(
              schema,
              "orders",
              OntologyBindingFixtures.readerReference(client),
              column("order_id", ColumnDataType.BIGINT),
              column("status", ColumnDataType.VARCHAR));
      final Table other =
          table(
              schema,
              "orders_archive",
              column("order_id", ColumnDataType.BIGINT),
              column("status", ColumnDataType.VARCHAR));

      final var saved = put(client, order, binding(owned).withRowFilter(open), 0L);

      assertEquals(1L, saved.getRevision());
      assertEquals(open, bindings(client, order).getAssets().getFirst().getRowFilter());
      assertStatus(403, () -> put(client, order, binding(other).withRowFilter(open), 1L));
      assertEquals(1L, bindings(admin(), order).getRevision());
      assertEquals(2L, put(client, order, binding(other), 1L).getRevision());
    }
  }

  @Test
  void aRowFilterNamesAColumnOfTheTableAndAValueItsOperatorTakes(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final Table orders = orders(schema(ns));

    assertRejected(
        "A row filter column must exist in the bound table",
        () ->
            put(
                admin(),
                order,
                binding(orders)
                    .withRowFilter(filter("missing", OntologyRowFilterOperator.IS_NULL, null)),
                0L));
    assertRejected(
        "A row filter compares with a string of at most 1024 characters",
        () ->
            put(
                admin(),
                order,
                binding(orders)
                    .withRowFilter(filter("status", OntologyRowFilterOperator.IS_NULL, "OPEN")),
                0L));
    final var listed =
        put(
            admin(),
            order,
            binding(orders)
                .withRowFilter(
                    filter("status", OntologyRowFilterOperator.IN, List.of("OPEN", "HELD"))),
            0L);
    assertEquals(List.of("OPEN", "HELD"), listed.getAssets().getFirst().getRowFilter().getValue());
  }

  @Test
  void aColumnBoundToAnObjectPropertyNeedsAJoinToATableInTheSameDatabase(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final Table customers = customers(schema);
    final Table orders = orders(schema);
    final Table elsewhere = customers(schema(ns));
    final var placedBy = objectProperty(ontology, "placedBy", order, customer);
    final var total = dataProperty(ontology, "total", order);
    final var relation = column(placedBy, "customer_id");

    assertRejected(
        "A column bound to an OBJECT property requires a join",
        () -> put(admin(), order, binding(orders).withColumns(List.of(relation)), 0L));
    assertRejected(
        "A join target must be a table in the same database as the bound table",
        () ->
            put(
                admin(),
                order,
                binding(orders)
                    .withColumns(
                        List.of(
                            column(placedBy, "customer_id")
                                .withJoin(
                                    join(
                                        elsewhere,
                                        OntologyJoinStatus.CONFIRMED,
                                        "customer_id",
                                        "id")))),
                0L));
    assertRejected(
        "Join columns must exist",
        () ->
            put(
                admin(),
                order,
                binding(orders)
                    .withColumns(
                        List.of(
                            column(placedBy, "customer_id")
                                .withJoin(
                                    join(
                                        customers,
                                        OntologyJoinStatus.CONFIRMED,
                                        "customer_id",
                                        "missing")))),
                0L));
    assertRejected(
        "Only a column bound to an OBJECT property takes a join",
        () ->
            put(
                admin(),
                order,
                binding(orders)
                    .withColumns(
                        List.of(
                            column(total, "total")
                                .withJoin(
                                    join(
                                        customers,
                                        OntologyJoinStatus.CONFIRMED,
                                        "customer_id",
                                        "id")))),
                0L));
    assertEquals(List.of(), bindings(admin(), order).getAssets());

    final var saved =
        put(
            admin(),
            order,
            binding(orders)
                .withColumns(
                    List.of(
                        column(placedBy, "customer_id")
                            .withJoin(
                                join(
                                    customers,
                                    OntologyJoinStatus.CONFIRMED,
                                    "customer_id",
                                    "id")))),
            0L);
    final var stored = saved.getAssets().getFirst().getColumns().getFirst();
    assertEquals(customers.getId(), stored.getJoin().getTargetAssetId());
    assertEquals(OntologyJoinStatus.CONFIRMED, stored.getJoin().getStatus());
    assertEquals(customers.getId(), stored.getJoinTarget().getId());
    assertEquals(saved, bindings(admin(), order));
  }

  @Test
  void aWriterJoinsToATableTheyMayViewAndAReaderDeniedTheTargetSeesNoTarget(
      final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var customer = declareClass(ontology, "Customer", CUSTOMER);
    final var order = declareClass(ontology, "Order", ORDER);
    final var schema = schema(ns);
    final Table customers = customers(schema);
    final var placedBy = objectProperty(ontology, "placedBy", order, customer);
    try (var fixtures = new RdfAccessFixtures("joinTarget" + ns.shortPrefix())) {
      final var ownedOnly =
          fixtures.denyRole(MetadataOperation.VIEW_BASIC, Entity.TABLE, "!isOwner()");
      final var editor = fixtures.allowRole(MetadataOperation.EDIT_ALL, Entity.ONTOLOGY_CONCEPT);
      final var client =
          OntologyBindingFixtures.client(
              fixtures.userToken("editor", List.of(ownedOnly.getId(), editor.getId())));
      final var owner = OntologyBindingFixtures.readerReference(client);
      final Table orders =
          ownedTable(
              schema,
              "orders",
              owner,
              column("order_id", ColumnDataType.BIGINT),
              column("customer_id", ColumnDataType.BIGINT));
      final Table partners =
          ownedTable(schema, "partners", owner, column("id", ColumnDataType.BIGINT));
      final var hidden = joined(orders, placedBy, customers);

      assertStatus(403, () -> put(client, order, hidden, 0L));
      assertEquals(List.of(), bindings(admin(), order).getAssets());

      final var own = put(client, order, joined(orders, placedBy, partners), 0L);
      assertEquals(1L, own.getRevision());
      final var written = bindings(client, order).getAssets().getFirst().getColumns().getFirst();
      assertEquals(partners.getId(), written.getJoin().getTargetAssetId());
      assertEquals(partners.getId(), written.getJoinTarget().getId());
      final var linked =
          conceptsBoundTo(client, orders).getLinks().getFirst().getColumns().getFirst();
      assertEquals(partners.getId(), linked.getJoinTarget().getId());

      put(admin(), order, hidden, 1L);
      final var seen = bindings(client, order).getAssets().getFirst().getColumns().getFirst();
      assertEquals(customers.getId(), seen.getJoin().getTargetAssetId());
      assertNull(seen.getJoinTarget());
      final var relinked =
          conceptsBoundTo(client, orders).getLinks().getFirst().getColumns().getFirst();
      assertEquals(customers.getId(), relinked.getJoin().getTargetAssetId());
      assertNull(relinked.getJoinTarget());
    }
  }

  @Test
  void onceAnOntologyNamesAMappingSourceATableOutsideItIsRejected(final TestNamespace ns) {
    final var ontology = createOntology(ns);
    final var order = declareClass(ontology, "Order", ORDER);
    final var inside = schema(ns);
    final var outside = schema(ns);
    final Table earlier = table(outside, "orders_2019", column("order_id", ColumnDataType.BIGINT));
    final Table later = table(outside, "orders_2020", column("order_id", ColumnDataType.BIGINT));
    final Table orders = orders(inside);
    put(admin(), order, binding(earlier), 0L);

    setMappingSource(admin(), ontology, inside.getDatabase());

    assertRejected(OUTSIDE_MAPPING_SOURCE, () -> put(admin(), order, binding(later), 1L));
    assertEquals(1L, put(admin(), order, binding(earlier), 1L).getRevision());
    assertRejected(
        OUTSIDE_MAPPING_SOURCE,
        () -> put(admin(), order, binding(earlier, OntologyBindingRole.IDENTITY, "order_id"), 1L));
    assertEquals(
        2L,
        put(admin(), order, binding(orders, OntologyBindingRole.IDENTITY, "order_id"), 1L)
            .getRevision());
    unbind(admin(), order, earlier, 2L);
    assertEquals(
        List.of(orders.getId()),
        bindings(admin(), order).getAssets().stream().map(asset -> asset.getAssetId()).toList());
  }

  private static Table orders(final DatabaseSchema schema) {
    return table(
        schema,
        "orders",
        column("tenant", ColumnDataType.VARCHAR),
        column("order_id", ColumnDataType.BIGINT),
        column("customer_id", ColumnDataType.BIGINT),
        column("status", ColumnDataType.VARCHAR),
        column("total", ColumnDataType.DECIMAL));
  }

  private static Table customers(final DatabaseSchema schema) {
    return table(
        schema,
        "customers",
        column("tenant", ColumnDataType.VARCHAR),
        column("id", ColumnDataType.BIGINT));
  }

  /** A binding of {@code table} whose {@code customer_id} column joins to {@code target.id}. */
  private static OntologyAssetBinding joined(
      final Table table, final OntologyProperty relation, final Table target) {
    return binding(table)
        .withColumns(
            List.of(
                column(relation, "customer_id")
                    .withJoin(join(target, OntologyJoinStatus.CONFIRMED, "customer_id", "id"))));
  }

  private static OntologyRowFilter filter(
      final String column, final OntologyRowFilterOperator operator, final Object value) {
    return new OntologyRowFilter()
        .withColumn(List.of(column))
        .withOperator(operator)
        .withValue(value);
  }

  private static void assertStatus(final int status, final Runnable request) {
    assertEquals(status, assertThrows(OpenMetadataException.class, request::run).getStatusCode());
  }

  /** A 400 whose message names the rule that refused the write. */
  private static void assertRejected(final String rule, final Runnable request) {
    final var failure = assertThrows(OpenMetadataException.class, request::run);
    assertEquals(400, failure.getStatusCode());
    assertTrue(failure.getMessage().contains(rule), failure.getMessage());
  }
}

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyBindingFixtures.admin;
import static org.openmetadata.it.tests.OntologyBindingFixtures.assertRefused;
import static org.openmetadata.it.tests.OntologyBindingFixtures.bind;
import static org.openmetadata.it.tests.OntologyBindingFixtures.bindings;
import static org.openmetadata.it.tests.OntologyBindingFixtures.client;
import static org.openmetadata.it.tests.OntologyBindingFixtures.ownerReader;
import static org.openmetadata.it.tests.OntologyBindingFixtures.readerReference;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;
import static org.openmetadata.schema.api.data.OntologyConceptQueryDirection.INCOMING;
import static org.openmetadata.schema.api.data.OntologyConceptQueryDirection.OUTGOING;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.OntologyConceptQuery;
import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.schema.api.data.OntologyConceptQueryDirection;
import org.openmetadata.schema.api.data.OntologyConceptQueryHop;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@ExtendWith(TestNamespaceExtension.class)
class OntologyConceptQueryIT extends BaseOntologyApprovalIT {
  private static final URI TRANSFER = URI.create("urn:payments:FundsTransfer");
  private static final URI CUSTOMER = URI.create("urn:payments:Customer");
  private static final URI ACCOUNT = URI.create("urn:payments:Account");
  private static final URI EMPLOYEE = URI.create("urn:payments:Employee");
  private static final URI XSD_STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");
  private static final String NO_VIEWABLE_TABLE =
      " has no bound table you can view among its first 100 table bindings";
  private static final String PICK_IDENTITY_TABLE =
      "Class urn:payments:FundsTransfer binds several tables and none is its identity table."
          + " Pick its identity table";
  private static final String HIDDEN_IDENTITY_TABLE =
      "The identity table of class urn:payments:FundsTransfer is not visible to you";

  private record Payments(
      Ontology ontology,
      DatabaseSchema schema,
      DatabaseService service,
      OntologyConcept transfer,
      OntologyConcept customer,
      OntologyConcept account,
      OntologyProperty partOf,
      OntologyProperty holds) {}

  @Test
  void theSqlSelectsTheBoundColumnsAndJoinsEachHopOnForeignKeys(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "fkPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table customers = table(payments, "customers", List.of("customer_id", "name"));
    final Table transfers =
        table(
            payments,
            "transfers",
            List.of("transfer_id", "amount_usd", "customer_id"),
            foreignKey("customer_id", customers, "customer_id"));
    final Table accounts =
        table(
            payments,
            "accounts",
            List.of("account_id", "owner_id"),
            foreignKey("owner_id", customers, "customer_id"));
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id", "amount_usd");
    bindData(payments.customer(), customers, payments.ontology(), "name");
    bindData(payments.account(), accounts, payments.ontology(), "account_id");

    final OntologyConceptQuery root = query(admin(), payments.transfer());
    final OntologyConceptQuery twoHops =
        query(
            admin(),
            payments.transfer(),
            hop(payments.partOf(), OUTGOING, payments.customer()),
            hop(payments.holds(), OUTGOING, payments.account()));

    final String schema = payments.schema().getName();
    assertEquals(
        "SELECT transfer_id, amount_usd\nFROM " + schema + ".transfers\nLIMIT 50", root.getSql());
    assertEquals(OntologyConceptQueryDialect.ANSI, root.getDialect());
    assertEquals(payments.service().getName(), root.getService());
    assertEquals("Postgres", root.getServiceType());
    assertEquals(List.of(transfers.getFullyQualifiedName()), root.getTables());
    assertEquals(
        String.join(
            "\n",
            "SELECT t2.account_id",
            "FROM " + schema + ".transfers t0",
            "JOIN " + schema + ".customers t1 ON t0.customer_id = t1.customer_id",
            "JOIN " + schema + ".accounts t2 ON t1.customer_id = t2.owner_id",
            "LIMIT 50"),
        twoHops.getSql());
    assertEquals(List.of("part of", "holds"), labels(twoHops));
  }

  @Test
  void aHopWithoutAConstraintJoinsAnObjectPropertyBindingToTheTargetIdentifier(
      final TestNamespace ns) {
    final Payments payments =
        payments(ns, "bindingPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table customers = table(payments, "customers", List.of("customer_id", "name"));
    final Table transfers = table(payments, "transfers", List.of("transfer_id", "payer_id"));
    final OntologyProperty transferId =
        dataProperty(payments.ontology(), "transferId", payments.transfer(), false);
    final OntologyProperty customerId =
        dataProperty(payments.ontology(), "customerId", payments.customer(), true);
    bind(
        payments.transfer(),
        transfers,
        List.of(
            column(transferId, "transfer_id"),
            relation(payments.partOf(), "payer_id", customers, "customer_id")),
        0L);
    bind(payments.customer(), customers, List.of(column(customerId, "customer_id")), 0L);

    final OntologyConceptQuery joined =
        query(admin(), payments.transfer(), hop(payments.partOf(), OUTGOING, payments.customer()));

    assertEquals(
        "SELECT t1.customer_id\nFROM "
            + payments.schema().getName()
            + ".transfers t0\nJOIN "
            + payments.schema().getName()
            + ".customers t1 ON t0.payer_id = t1.customer_id\nLIMIT 50",
        joined.getSql());
  }

  @Test
  void snowflakeQuotesEveryIdentifierAsStored(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "snowflakePayments", DatabaseServiceTestFactory.createSnowflake(ns));
    final Table transfers = table(payments, "transfers", List.of("transfer_id", "Amount USD"));
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id", "Amount USD");

    final OntologyConceptQuery snowflake = query(admin(), payments.transfer());

    assertEquals(OntologyConceptQueryDialect.SNOWFLAKE, snowflake.getDialect());
    assertEquals(
        "SELECT \"transfer_id\", \"Amount USD\"\nFROM \""
            + payments.schema().getName()
            + "\".\"transfers\"\nLIMIT 50",
        snowflake.getSql());
  }

  @Test
  void missingBindingsAndJoinsAreNamedBadRequests(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "unboundPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table transfers = table(payments, "transfers", List.of("transfer_id"));
    final Table customers = table(payments, "customers", List.of("customer_id"));

    assertBadRequest(
        "Concept FundsTransfer has no bound table you can view among its first 100 table bindings",
        () -> query(admin(), payments.transfer()));
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id");
    assertBadRequest(
        "Hop 1 (part of) reaches concept Customer, which has no bound table you can view"
            + " among its first 100 table bindings",
        () ->
            query(
                admin(),
                payments.transfer(),
                hop(payments.partOf(), OUTGOING, payments.customer())));
    bindData(payments.customer(), customers, payments.ontology(), "customer_id");
    assertBadRequest(
        "Hop 1 (part of): no foreign key or object-property binding joins "
            + transfers.getFullyQualifiedName()
            + " to a table bound to Customer",
        () ->
            query(
                admin(),
                payments.transfer(),
                hop(payments.partOf(), OUTGOING, payments.customer())));
    final OntologyProperty dataProperty =
        dataProperty(payments.ontology(), "reference", payments.transfer(), false);
    assertBadRequest(
        "query param direction must not be null",
        () ->
            query(
                admin(),
                payments.transfer(),
                new OntologyConceptQueryHop()
                    .withProperty(payments.partOf().getId())
                    .withTarget(payments.customer().getId())));
    assertBadRequest(
        "Search-around property reference is not an object property of this ontology",
        () ->
            query(admin(), payments.transfer(), hop(dataProperty, OUTGOING, payments.customer())));
  }

  @Test
  void aTableTheReaderMayNotViewIsUnboundAndItsColumnsStayHidden(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "hiddenPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table transfers = table(payments, "transfers", List.of("secret_amount"));
    bindData(payments.transfer(), transfers, payments.ontology(), "secret_amount");
    try (var fixtures = new RdfAccessFixtures("conceptQuery" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerReader(fixtures, Entity.TABLE);

      final OpenMetadataException hidden =
          assertThrows(OpenMetadataException.class, () -> query(reader, payments.transfer()));

      assertEquals(400, hidden.getStatusCode());
      assertTrue(hidden.getMessage().contains("has no bound table you can view"));
      assertFalse(hidden.getMessage().contains("secret_amount"));
      assertFalse(hidden.getMessage().contains("transfers"));
      assertTrue(query(admin(), payments.transfer()).getSql().contains("secret_amount"));
    }
  }

  @Test
  void aClassWithOneTableBindingStartsFromThatTableWhateverItsRole(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "oneTablePayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table transfers = table(payments, "transfers", List.of("transfer_id"));
    final Table customers = table(payments, "customers", List.of("customer_id"));
    final Table accounts = table(payments, "accounts", List.of("account_id"));
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id");
    bindAs(
        OntologyBindingRole.CONTRIBUTING,
        payments.customer(),
        customers,
        payments.ontology(),
        "customer_id");
    bindIdentity(payments.account(), accounts, payments.ontology(), "account_id");
    try (var fixtures = new RdfAccessFixtures("conceptQueryOne" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerReader(fixtures, Entity.TABLE);
      final String schema = payments.schema().getName();

      assertEquals(
          "SELECT transfer_id\nFROM " + schema + ".transfers\nLIMIT 50",
          query(admin(), payments.transfer()).getSql());
      assertEquals(
          "SELECT customer_id\nFROM " + schema + ".customers\nLIMIT 50",
          query(admin(), payments.customer()).getSql());
      assertEquals(
          "SELECT account_id\nFROM " + schema + ".accounts\nLIMIT 50",
          query(admin(), payments.account()).getSql());
      assertRefused(
          400,
          "Concept FundsTransfer" + NO_VIEWABLE_TABLE,
          () -> query(reader, payments.transfer()));
      assertRefused(
          400, "Concept Customer" + NO_VIEWABLE_TABLE, () -> query(reader, payments.customer()));
      assertRefused(
          400, "Concept Account" + NO_VIEWABLE_TABLE, () -> query(reader, payments.account()));
    }
  }

  @Test
  void aClassWithSeveralTableBindingsIsRefusedUntilItsIdentityTableIsPicked(
      final TestNamespace ns) {
    final Payments payments =
        payments(ns, "severalPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table customers = table(payments, "customers", List.of("customer_id"));
    final Table transfers =
        table(
            payments,
            "transfers",
            List.of("transfer_id", "customer_id"),
            foreignKey("customer_id", customers, "customer_id"));
    final Table ledger = table(payments, "ledger", List.of("entry_id"));
    bindData(payments.customer(), customers, payments.ontology(), "customer_id");
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id");
    bindAs(
        OntologyBindingRole.CONTRIBUTING,
        payments.transfer(),
        ledger,
        payments.ontology(),
        "entry_id");
    try (var fixtures = new RdfAccessFixtures("conceptQuerySeveral" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerReader(fixtures, Entity.TABLE);
      own(ledger, reader);

      assertRefused(409, PICK_IDENTITY_TABLE, () -> query(admin(), payments.transfer()));
      assertRefused(409, PICK_IDENTITY_TABLE, () -> query(reader, payments.transfer()));
      bindIdentity(payments.transfer(), transfers, payments.ontology(), "transfer_id");
      assertRefused(403, HIDDEN_IDENTITY_TABLE, () -> query(reader, payments.transfer()));
      assertEquals(
          String.join(
              "\n",
              "SELECT t1.customer_id",
              "FROM " + payments.schema().getName() + ".transfers t0",
              "JOIN "
                  + payments.schema().getName()
                  + ".customers t1 ON t0.customer_id = t1.customer_id",
              "LIMIT 50"),
          query(admin(), payments.transfer(), hop(payments.partOf(), OUTGOING, payments.customer()))
              .getSql());
    }
  }

  @Test
  void aBindingWhoseTableWasDeletedIsNoTableBindingOfItsClass(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "deletedPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table transfers = table(payments, "transfers", List.of("transfer_id"));
    final Table ledger = table(payments, "ledger", List.of("entry_id"));
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id");
    bindData(payments.transfer(), ledger, payments.ontology(), "entry_id");

    assertRefused(409, PICK_IDENTITY_TABLE, () -> query(admin(), payments.transfer()));
    admin().tables().delete(ledger.getId());

    assertEquals(
        "SELECT transfer_id\nFROM " + payments.schema().getName() + ".transfers\nLIMIT 50",
        query(admin(), payments.transfer()).getSql());
  }

  @Test
  void theSqlStartsFromTheIdentityTableWhoeverAsks(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "identityPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final List<Table> tables =
        IntStream.range(0, 3)
            .mapToObj(index -> table(payments, "transfers_" + index, List.of("amount_" + index)))
            .sorted(Comparator.comparing(table -> table.getId().toString()))
            .toList();
    final Table identity = tables.getLast();
    final String column = identity.getColumns().getFirst().getName();
    for (final Table other : tables.subList(0, 2)) {
      bindData(
          payments.transfer(), other, payments.ontology(), other.getColumns().getFirst().getName());
    }
    bindIdentity(payments.transfer(), identity, payments.ontology(), column);
    try (var fixtures = new RdfAccessFixtures("conceptQueryRoot" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerReader(fixtures, Entity.TABLE);
      own(tables.getFirst(), reader);

      assertRefused(403, HIDDEN_IDENTITY_TABLE, () -> query(reader, payments.transfer()));
      own(identity, reader);
      final OntologyConceptQuery asReader = query(reader, payments.transfer());
      final OntologyConceptQuery asAdmin = query(admin(), payments.transfer());

      assertEquals(
          "SELECT "
              + column
              + "\nFROM "
              + payments.schema().getName()
              + "."
              + identity.getName()
              + "\nLIMIT 50",
          asReader.getSql());
      assertEquals(asReader.getSql(), asAdmin.getSql());
      assertEquals(List.of(identity.getFullyQualifiedName()), asReader.getTables());
      assertEquals(List.of(identity.getFullyQualifiedName()), asAdmin.getTables());
    }
  }

  @Test
  void aReaderWhoMayViewOnlyTheTwelfthTableOfAHopTargetGetsSqlOverIt(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "twelfthPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table customers = table(payments, "customers", List.of("customer_id"));
    final List<Table> tables =
        IntStream.range(0, 12)
            .mapToObj(
                index ->
                    table(
                        payments,
                        "transfers_" + index,
                        List.of("amount_" + index, "customer_id"),
                        foreignKey("customer_id", customers, "customer_id")))
            .sorted(Comparator.comparing(table -> table.getId().toString()))
            .toList();
    final Table twelfth = tables.getLast();
    bindIdentity(payments.customer(), customers, payments.ontology(), "customer_id");
    for (final Table table : tables) {
      bindData(
          payments.transfer(), table, payments.ontology(), table.getColumns().getFirst().getName());
    }
    try (var fixtures = new RdfAccessFixtures("conceptQuery12" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerReader(fixtures, Entity.TABLE);
      own(customers, reader);
      own(twelfth, reader);
      final OntologyConceptQueryHop toTransfers =
          hop(payments.partOf(), INCOMING, payments.transfer());

      final OntologyConceptQuery visible = query(reader, payments.customer(), toTransfers);

      assertEquals(
          String.join(
              "\n",
              "SELECT t1." + twelfth.getColumns().getFirst().getName(),
              "FROM " + payments.schema().getName() + ".customers t0",
              "JOIN "
                  + payments.schema().getName()
                  + "."
                  + twelfth.getName()
                  + " t1 ON t0.customer_id = t1.customer_id",
              "LIMIT 50"),
          visible.getSql());
      assertEquals(
          List.of(customers.getFullyQualifiedName(), twelfth.getFullyQualifiedName()),
          visible.getTables());
      assertEquals(
          List.of(customers.getFullyQualifiedName(), tables.getFirst().getFullyQualifiedName()),
          query(admin(), payments.customer(), toTransfers).getTables());
    }
  }

  @Test
  void anInverseTheReaderMayViewAsItsOwnerLabelsAnIncomingHop(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "ownedInversePayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table customers = table(payments, "customers", List.of("customer_id", "name"));
    final Table accounts =
        table(
            payments,
            "accounts",
            List.of("account_id", "customer_id"),
            foreignKey("customer_id", customers, "customer_id"));
    bindData(payments.account(), accounts, payments.ontology(), "account_id");
    bindData(payments.customer(), customers, payments.ontology(), "name");
    try (var fixtures = new RdfAccessFixtures("conceptQueryInverse" + ns.shortPrefix())) {
      final OpenMetadataClient reader = ownerOnlyPropertyReader(fixtures);
      final List<EntityReference> owners = List.of(readerReference(reader));
      final URI keptBy = URI.create("urn:payments:keptBy");
      objectProperty(payments.ontology(), "keptBy", ACCOUNT, CUSTOMER, null, owners);
      final OntologyProperty keeps =
          objectProperty(payments.ontology(), "keeps", CUSTOMER, ACCOUNT, keptBy, owners);

      final OntologyConceptQuery incoming =
          query(reader, payments.account(), hop(keeps, INCOMING, payments.customer()));

      assertEquals(
          "SELECT t1.name\nFROM "
              + payments.schema().getName()
              + ".accounts t0\nJOIN "
              + payments.schema().getName()
              + ".customers t1 ON t0.customer_id = t1.customer_id\nLIMIT 50",
          incoming.getSql());
      assertEquals(List.of("kept by"), labels(incoming));
    }
  }

  @Test
  void aBoundInverseOrientsAKeyFromATableToItself(final TestNamespace ns) {
    final SelfKey fixture = selfKeyEmployees(ns, "selfKeyPayments");
    final OntologyConcept employee = fixture.employee();

    assertEquals(
        fixture.manages().getIri(),
        admin().ontologyProperties().get(fixture.managedBy().getId().toString()).getInverse());
    assertEquals(
        fixture.managedBy().getIri(),
        admin().ontologyProperties().get(fixture.manages().getId().toString()).getInverse());
    final OntologyConceptQuery overManages =
        query(admin(), employee, hop(fixture.manages(), OUTGOING, employee));
    final OntologyConceptQuery overManagedBy =
        query(admin(), employee, hop(fixture.managedBy(), OUTGOING, employee));
    assertEquals(fixture.joinedOn("t0.employee_id = t1.manager_id"), overManages.getSql());
    assertEquals(List.of("manages"), labels(overManages));
    assertEquals(fixture.joinedOn("t0.manager_id = t1.employee_id"), overManagedBy.getSql());
    assertEquals(List.of("managed by"), labels(overManagedBy));
  }

  @Test
  void twoHopsThatDifferOnlyInDirectionJoinTheWayEachChipReads(final TestNamespace ns) {
    final SelfKey fixture = selfKeyEmployees(ns, "directionPayments");
    final OntologyConcept employee = fixture.employee();

    final OntologyConceptQuery outgoing =
        query(admin(), employee, hop(fixture.managedBy(), OUTGOING, employee));
    final OntologyConceptQuery incoming =
        query(admin(), employee, hop(fixture.managedBy(), INCOMING, employee));

    assertEquals(fixture.joinedOn("t0.manager_id = t1.employee_id"), outgoing.getSql());
    assertEquals(List.of("managed by"), labels(outgoing));
    assertEquals(fixture.joinedOn("t0.employee_id = t1.manager_id"), incoming.getSql());
    assertEquals(List.of("manages"), labels(incoming));
  }

  private record SelfKey(
      OntologyConcept employee,
      OntologyProperty managedBy,
      OntologyProperty manages,
      String schema) {
    String joinedOn(final String on) {
      return "SELECT t1.employee_id, t1.manager_id\nFROM "
          + schema
          + ".employees t0\nJOIN "
          + schema
          + ".employees t1 ON "
          + on
          + "\nLIMIT 50";
    }
  }

  private SelfKey selfKeyEmployees(final TestNamespace ns, final String name) {
    final Payments payments = payments(ns, name, DatabaseServiceTestFactory.createPostgres(ns));
    final OntologyConcept employee = declareClass(payments.ontology(), "Employee", EMPLOYEE);
    final Table created = table(payments, "employees", List.of("employee_id", "manager_id"));
    final Table employees =
        admin()
            .tables()
            .update(
                created.getId().toString(),
                admin()
                    .tables()
                    .get(created.getId().toString(), "tableConstraints")
                    .withTableConstraints(
                        List.of(foreignKey("manager_id", created, "employee_id"))));
    final OntologyProperty managedBy =
        objectProperty(payments.ontology(), "managedBy", EMPLOYEE, EMPLOYEE);
    final OntologyProperty manages =
        objectProperty(
            payments.ontology(), "manages", EMPLOYEE, EMPLOYEE, managedBy.getIri(), null);
    final OntologyProperty employeeId =
        dataProperty(payments.ontology(), "employeeId", employee, true);
    bind(
        employee,
        employees,
        List.of(
            column(employeeId, "employee_id"),
            relation(managedBy, "manager_id", employees, "employee_id")),
        0L);
    return new SelfKey(employee, managedBy, manages, payments.schema().getName());
  }

  private static OpenMetadataClient ownerOnlyPropertyReader(final RdfAccessFixtures fixtures) {
    final var role = fixtures.denyRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_PROPERTY);
    final var policy =
        admin().policies().get(role.getPolicies().getFirst().getId().toString(), "rules");
    policy.getRules().getFirst().setCondition("!isOwner()");
    policy
        .getRules()
        .getFirst()
        .setOperations(List.of(MetadataOperation.VIEW_BASIC, MetadataOperation.VIEW_ALL));
    admin().policies().update(policy.getId(), policy);
    return client(fixtures.userToken("propertyOwner", List.of(role.getId())));
  }

  @Test
  void theSqlKeepsOnlyTheRowsThatTheRowFilterOfATableKeeps(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "filteredPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table transfers = table(payments, "transfers", List.of("transfer_id", "status"));
    bindFiltered(payments, transfers, "status", OntologyRowFilterOperator.NOT_EQUALS, "a'b\\c:d");

    final OntologyConceptQuery filtered = query(admin(), payments.transfer());

    final String selected =
        "SELECT transfer_id\nFROM " + payments.schema().getName() + ".transfers\n";
    assertEquals(selected + "WHERE status <> E'a''b\\\\c:d'\nLIMIT 50", filtered.getSql());
    assertEquals(selected + "WHERE status <> E'a''b\\\\c\\:d'\nLIMIT 50", filtered.getEscapedSql());
  }

  @Test
  void aStoredRowFilterWhoseValueNoLongerParsesIsABadRequestThatNamesTheTable(
      final TestNamespace ns) {
    final Payments payments =
        payments(ns, "retypedPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table transfers = table(payments, "transfers", List.of("transfer_id", "qty"));
    bindFiltered(payments, transfers, "qty", OntologyRowFilterOperator.EQUALS, "abc");
    admin()
        .tables()
        .createOrUpdate(
            new CreateTable()
                .withName(transfers.getName())
                .withDatabaseSchema(payments.schema().getFullyQualifiedName())
                .withColumns(
                    List.of(
                        new Column().withName("transfer_id").withDataType(ColumnDataType.STRING),
                        new Column().withName("qty").withDataType(ColumnDataType.INT))));

    assertBadRequest(
        "The row filter of "
            + transfers.getFullyQualifiedName()
            + " no longer applies. The value for column qty does not parse as INT: a whole number"
            + " is written in ASCII digits, with a leading minus sign when negative and no leading"
            + " zeros",
        () -> query(admin(), payments.transfer()));
  }

  /** Binds {@code transfer_id} of the table to the transfer class, under a row filter. */
  private static void bindFiltered(
      final Payments payments,
      final Table transfers,
      final String column,
      final OntologyRowFilterOperator operator,
      final String value) {
    final OntologyProperty transferId =
        dataProperty(payments.ontology(), "transferId", payments.transfer(), false);
    put(
        admin(),
        payments.transfer(),
        binding(transfers)
            .withColumns(List.of(column(transferId, "transfer_id")))
            .withRowFilter(filter(column, operator, value)),
        0L);
  }

  @Test
  void generatingSqlWritesNothing(final TestNamespace ns) {
    final Payments payments =
        payments(ns, "readOnlyPayments", DatabaseServiceTestFactory.createPostgres(ns));
    final Table customers = table(payments, "customers", List.of("customer_id"));
    final Table transfers =
        table(
            payments,
            "transfers",
            List.of("transfer_id", "customer_id"),
            foreignKey("customer_id", customers, "customer_id"));
    bindData(payments.transfer(), transfers, payments.ontology(), "transfer_id");
    bindData(payments.customer(), customers, payments.ontology(), "customer_id");
    final List<Object> before = observedState(payments, transfers);

    for (int call = 0; call < 10; call++) {
      query(admin(), payments.transfer(), hop(payments.partOf(), OUTGOING, payments.customer()));
    }

    assertEquals(before, observedState(payments, transfers));
  }

  private static List<Object> observedState(final Payments payments, final Table transfers) {
    final String ontology = encoded(payments.ontology().getFullyQualifiedName());
    return List.of(
        total(
            "/v1/tables?limit=1&include=all&databaseSchema="
                + encoded(payments.schema().getFullyQualifiedName())),
        total("/v1/ontologyConcepts?limit=1&include=all&ontology=" + ontology),
        total("/v1/ontologyProperties?limit=1&include=all&ontology=" + ontology),
        total("/v1/ontologyAxioms?limit=1&include=all&ontologyId=" + payments.ontology().getId()),
        bindings(payments.transfer(), "").getRevision(),
        bindings(payments.customer(), "").getRevision(),
        admin().ontologyConcepts().get(payments.transfer().getId().toString()).getVersion(),
        admin().tables().get(transfers.getId().toString()).getVersion());
  }

  private static String encoded(final String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static int total(final String path) {
    final String body = admin().getHttpClient().executeForString(HttpMethod.GET, path, null);
    return JsonUtils.readTree(body).get("paging").get("total").asInt();
  }

  private Payments payments(
      final TestNamespace ns, final String name, final DatabaseService service) {
    final Ontology ontology = createOntology(ns, name);
    final String schemaName =
        "payments_" + UUID.randomUUID().toString().substring(0, 8).toLowerCase(Locale.ROOT);
    final var database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    final var schema =
        DatabaseSchemaTestFactory.create(database.getFullyQualifiedName(), schemaName);
    final OntologyConcept transfer = declareClass(ontology, "FundsTransfer", TRANSFER);
    final OntologyConcept customer = declareClass(ontology, "Customer", CUSTOMER);
    final OntologyConcept account = declareClass(ontology, "Account", ACCOUNT);
    return new Payments(
        ontology,
        schema,
        service,
        transfer,
        customer,
        account,
        objectProperty(ontology, "partOf", TRANSFER, CUSTOMER),
        objectProperty(ontology, "holds", CUSTOMER, ACCOUNT));
  }

  private static Table table(
      final Payments payments,
      final String name,
      final List<String> columns,
      final TableConstraint... constraints) {
    return admin()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(payments.schema().getFullyQualifiedName())
                .withColumns(
                    columns.stream()
                        .map(
                            column ->
                                new Column().withName(column).withDataType(ColumnDataType.STRING))
                        .toList())
                .withTableConstraints(List.of(constraints)));
  }

  private static TableConstraint foreignKey(
      final String column, final Table referred, final String referredColumn) {
    return new TableConstraint()
        .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
        .withColumns(List.of(column))
        .withReferredColumns(List.of(referred.getFullyQualifiedName() + "." + referredColumn));
  }

  private static void bindData(
      final OntologyConcept concept,
      final Table table,
      final Ontology ontology,
      final String... columns) {
    bind(
        concept,
        table,
        dataColumns(concept, ontology, columns),
        bindings(concept, "").getRevision());
  }

  /** Binds the table as the identity table of the concept, keyed by the first of the columns. */
  private static void bindIdentity(
      final OntologyConcept concept,
      final Table table,
      final Ontology ontology,
      final String... columns) {
    bindAs(OntologyBindingRole.IDENTITY, concept, table, ontology, columns);
  }

  /** Binds the table to the concept in a role, keyed by the first of the columns. */
  private static void bindAs(
      final OntologyBindingRole role,
      final OntologyConcept concept,
      final Table table,
      final Ontology ontology,
      final String... columns) {
    bind(
        concept,
        binding(table, role, columns[0]).withColumns(dataColumns(concept, ontology, columns)),
        bindings(concept, "").getRevision());
  }

  /** Each column bound to a data property of its own. */
  private static List<OntologyColumnBinding> dataColumns(
      final OntologyConcept concept, final Ontology ontology, final String... columns) {
    return List.of(columns).stream()
        .map(
            name ->
                column(
                    dataProperty(
                        ontology,
                        "p" + UUID.randomUUID().toString().substring(0, 8),
                        concept,
                        false),
                    name))
        .toList();
  }

  /** Makes the reader the owner of the table, which a rule on ownership then shows them. */
  private static void own(final Table table, final OpenMetadataClient reader) {
    final var current = admin().tables().get(table.getId().toString(), "owners");
    admin()
        .tables()
        .update(table.getId().toString(), current.withOwners(List.of(readerReference(reader))));
  }

  private static OntologyColumnBinding column(final OntologyProperty property, final String name) {
    return new OntologyColumnBinding()
        .withPropertyId(property.getId())
        .withColumnPath(List.of(name));
  }

  /** A column bound to an OBJECT property, joined to the key of the table it points at. */
  private static OntologyColumnBinding relation(
      final OntologyProperty property, final String name, final Table target, final String key) {
    return column(property, name)
        .withJoin(
            new OntologyColumnJoin()
                .withTargetAssetId(target.getId())
                .withStatus(OntologyJoinStatus.CONFIRMED)
                .withOn(
                    List.of(
                        new OntologyJoinColumnPair()
                            .withChild(List.of(name))
                            .withParent(List.of(key)))));
  }

  private static OntologyProperty dataProperty(
      final Ontology ontology,
      final String name,
      final OntologyConcept domain,
      final boolean isIdentifier) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.DATA)
                .withIri(URI.create("urn:payments:" + name))
                .withIsIdentifier(isIdentifier)
                .withDomain(List.of(domain.getIri()))
                .withRange(List.of(XSD_STRING)));
  }

  private static OntologyProperty objectProperty(
      final Ontology ontology, final String name, final URI domain, final URI range) {
    return objectProperty(ontology, name, domain, range, null, null);
  }

  private static OntologyProperty objectProperty(
      final Ontology ontology,
      final String name,
      final URI domain,
      final URI range,
      final URI inverse,
      final List<EntityReference> owners) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.OBJECT)
                .withIri(URI.create("urn:payments:" + name))
                .withDomain(List.of(domain))
                .withRange(List.of(range))
                .withInverse(inverse)
                .withOwners(owners));
  }

  private static OntologyConceptQueryHop hop(
      final OntologyProperty property,
      final OntologyConceptQueryDirection direction,
      final OntologyConcept target) {
    return new OntologyConceptQueryHop()
        .withProperty(property.getId())
        .withTarget(target.getId())
        .withDirection(direction);
  }

  private static OntologyConceptQuery query(
      final OpenMetadataClient client,
      final OntologyConcept concept,
      final OntologyConceptQueryHop... hops) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/ontologyConcepts/" + concept.getId() + "/query",
            new OntologyConceptQuery().withHops(List.of(hops)),
            OntologyConceptQuery.class);
  }

  /** The relation label of each hop, which the response carries beside the SQL. */
  private static List<String> labels(final OntologyConceptQuery query) {
    return query.getHops().stream().map(OntologyConceptQueryHop::getLabel).toList();
  }

  private static void assertBadRequest(final String message, final Runnable request) {
    final OpenMetadataException failure = assertThrows(OpenMetadataException.class, request::run);
    assertEquals(400, failure.getStatusCode());
    assertTrue(
        failure.getMessage().contains(message),
        () -> "expected '" + message + "' in " + failure.getMessage());
  }
}

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.schema.api.data.OntologyConceptQueryDirection.INCOMING;
import static org.openmetadata.schema.api.data.OntologyConceptQueryDirection.OUTGOING;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundConcept;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundTable;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.Hop;

class OntologyConceptQueryServiceTest {
  private static final UUID TRANSFER = new UUID(0xa1, 0);
  private static final UUID CUSTOMER = new UUID(0xa2, 0);
  private static final URI EMPLOYEE_IRI = URI.create("urn:hr:Employee");
  private static final URI MANAGER_IRI = URI.create("urn:hr:Manager");
  private static final URI MANAGES_IRI = URI.create("urn:hr:manages");
  private static final URI MANAGED_BY_IRI = URI.create("urn:hr:managedBy");
  private static final OntologyProperty TRANSFER_ID =
      new OntologyProperty()
          .withId(UUID.randomUUID())
          .withName("transferId")
          .withKind(OntologyPropertyKind.DATA);

  @Test
  void aReaderWhoMayViewOnlyTheTwelfthBoundTableGetsSqlOverIt() {
    final List<BindingRow> rows = rows(TRANSFER, 12);
    final UUID twelfth = asset(TRANSFER, 12);

    final Map<UUID, List<BindingRow>> visible =
        OntologyConceptQueryService.firstVisibleTables(rows, twelfth::equals);

    assertEquals(Map.of(TRANSFER, List.of(twelfth)), assetIds(visible));
    assertEquals(
        "SELECT transfer_id\nFROM payments.transfers_12\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                new BoundConcept(
                    "Funds Transfer",
                    visible.get(TRANSFER).stream()
                        .map(OntologyConceptQueryServiceTest::transfersTable)
                        .toList()),
                List.of())
            .sql());
  }

  @Test
  void eachConceptKeepsItsFirstTenVisibleTablesAndNoHiddenOne() {
    final List<BindingRow> rows =
        List.of(rows(TRANSFER, 14), rows(CUSTOMER, 3)).stream().flatMap(List::stream).toList();
    final Set<UUID> hidden =
        Set.of(asset(TRANSFER, 2), asset(TRANSFER, 5), asset(CUSTOMER, 1), asset(CUSTOMER, 3));

    final Map<UUID, List<BindingRow>> visible =
        OntologyConceptQueryService.firstVisibleTables(rows, id -> !hidden.contains(id));

    assertEquals(
        Map.of(
            TRANSFER,
            IntStream.of(1, 3, 4, 6, 7, 8, 9, 10, 11, 12)
                .mapToObj(index -> asset(TRANSFER, index))
                .toList(),
            CUSTOMER,
            List.of(asset(CUSTOMER, 2))),
        assetIds(visible));
  }

  @Test
  void aHopFollowedBackAgainstItsRelationReadsAsTheDeclaredInverse() {
    final URI transferIri = URI.create("urn:payments:FundsTransfer");
    final URI customerIri = URI.create("urn:payments:Customer");
    final URI hasPartIri = URI.create("urn:payments:hasPart");
    final OntologyProperty partOf =
        new OntologyProperty()
            .withName("partOf")
            .withKind(OntologyPropertyKind.OBJECT)
            .withDomain(List.of(transferIri))
            .withRange(List.of(customerIri))
            .withInverse(hasPartIri);
    final OntologyProperty hasPart =
        new OntologyProperty()
            .withName("hasPart")
            .withKind(OntologyPropertyKind.OBJECT)
            .withIri(hasPartIri);
    final BoundTable customers =
        new BoundTable(
            "finance.warehouse.payments.customers",
            "Postgres",
            List.of(List.of("name")),
            Map.of(),
            List.of(),
            List.of());
    final BoundTable transfers =
        new BoundTable(
            "finance.warehouse.payments.transfers",
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(),
            List.of(),
            List.of(
                new TableConstraint()
                    .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                    .withColumns(List.of("customer_id"))
                    .withReferredColumns(
                        List.of("finance.warehouse.payments.customers.customer_id"))));

    assertEquals("part of", OntologyConceptQueryService.hopLabel(OUTGOING, partOf, hasPart));
    assertEquals("part of", OntologyConceptQueryService.hopLabel(INCOMING, partOf, null));
    assertEquals(
        "SELECT t1.transfer_id\nFROM payments.customers t0\n"
            + "JOIN payments.transfers t1 ON t0.customer_id = t1.customer_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                new BoundConcept("Customer", List.of(customers)),
                List.of(
                    new Hop(
                        UUID.randomUUID(),
                        null,
                        OntologyConceptQueryService.hopLabel(INCOMING, partOf, hasPart),
                        new BoundConcept("Funds Transfer", List.of(transfers)))))
            .sql());
  }

  @Test
  void anInverseTheReaderMayNotViewStillOrientsASelfRelationAndNamesNothing() {
    final URI employeeIri = URI.create("urn:hr:Employee");
    final URI managesIri = URI.create("urn:hr:manages");
    final URI managedByIri = URI.create("urn:hr:managedBy");
    final OntologyProperty manages =
        new OntologyProperty()
            .withId(UUID.randomUUID())
            .withName("manages")
            .withKind(OntologyPropertyKind.OBJECT)
            .withIri(managesIri)
            .withDomain(List.of(employeeIri))
            .withRange(List.of(employeeIri))
            .withInverse(managedByIri);
    final OntologyProperty managedBy =
        new OntologyProperty()
            .withId(UUID.randomUUID())
            .withName("managedBy")
            .withKind(OntologyPropertyKind.OBJECT)
            .withIri(managedByIri)
            .withDomain(List.of(employeeIri))
            .withRange(List.of(employeeIri))
            .withInverse(managesIri);
    final BoundConcept employees =
        new BoundConcept(
            "Employee",
            List.of(
                new BoundTable(
                    "finance.warehouse.payments.employees",
                    "Postgres",
                    List.of(List.of("employee_id"), List.of("manager_id")),
                    Map.of(managedBy.getId(), List.of("manager_id")),
                    List.of(),
                    List.of(
                        new TableConstraint()
                            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                            .withColumns(List.of("manager_id"))
                            .withReferredColumns(
                                List.of("finance.warehouse.payments.employees.employee_id"))))));

    final Hop hop =
        OntologyConceptQueryService.hop(
            manages,
            OUTGOING,
            OntologyConceptQueryService.Inverses.of(List.of(managedBy), property -> false),
            employees);

    assertEquals("manages", hop.label());
    assertEquals(
        "SELECT t1.employee_id, t1.manager_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.employee_id = t1.manager_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(employees, List.of(hop)).sql());
  }

  @Test
  void anIncomingHopJoinsTheWayItsLabelReads() {
    final OntologyProperty manages = manages();
    final OntologyProperty managedBy = managedBy(manages);
    final OntologyConceptQueryService.Inverses inverses =
        OntologyConceptQueryService.Inverses.of(List.of(manages, managedBy), property -> true);
    final BoundConcept employees = managerBoundEmployees("Employee", managedBy);
    final BoundConcept managers = managerBoundEmployees("Manager", managedBy);

    assertAll(
        () ->
            assertEquals(
                List.of("managed by", employeesJoinedOn("t0.manager_id = t1.employee_id")),
                labelAndSql(
                    employees,
                    OntologyConceptQueryService.hop(managedBy, OUTGOING, inverses, managers)),
                "Employee to Manager over managed by"),
        () ->
            assertEquals(
                List.of("managed by", employeesJoinedOn("t0.manager_id = t1.employee_id")),
                labelAndSql(
                    employees,
                    OntologyConceptQueryService.hop(manages, INCOMING, inverses, managers)),
                "Employee to Manager over manages, incoming"),
        () ->
            assertEquals(
                List.of("manages", employeesJoinedOn("t0.employee_id = t1.manager_id")),
                labelAndSql(
                    managers,
                    OntologyConceptQueryService.hop(manages, OUTGOING, inverses, employees)),
                "Manager to Employee over manages"),
        () ->
            assertEquals(
                List.of("manages", employeesJoinedOn("t0.employee_id = t1.manager_id")),
                labelAndSql(
                    managers,
                    OntologyConceptQueryService.hop(managedBy, INCOMING, inverses, employees)),
                "Manager to Employee over managed by, incoming"));
  }

  @Test
  void anIncomingHopOverAHiddenInverseJoinsTheSameWayAndNamesOnlyItsOwnProperty() {
    final OntologyProperty manages = manages();
    final OntologyProperty managedBy = managedBy(manages);
    final BoundConcept employees = managerBoundEmployees("Employee", managedBy);

    final Hop hop =
        OntologyConceptQueryService.hop(
            manages,
            INCOMING,
            OntologyConceptQueryService.Inverses.of(
                List.of(manages, managedBy), property -> property == manages),
            managerBoundEmployees("Manager", managedBy));

    assertEquals("manages", hop.label());
    assertEquals(employeesJoinedOn("t0.manager_id = t1.employee_id"), sql(employees, hop));
  }

  @Test
  void anOutgoingChipFromAConceptOnlyInTheRangeFollowsItsOwnProperty() {
    final OntologyProperty manages = manages();
    final OntologyProperty managedBy = managedBy(manages);
    final BoundConcept managers = managerBoundEmployees("Manager", managedBy);

    final Hop hop =
        OntologyConceptQueryService.hop(
            managedBy,
            OUTGOING,
            OntologyConceptQueryService.Inverses.of(List.of(manages, managedBy), property -> true),
            managers);

    assertEquals("managed by", hop.label());
    assertEquals(employeesJoinedOn("t0.manager_id = t1.employee_id"), sql(managers, hop));
  }

  @Test
  void anIncomingChipToAConceptOutsideTheDomainRunsOverTheInverse() {
    final OntologyProperty manages = manages();
    final OntologyProperty managedBy = managedBy(manages);

    final Hop hop =
        OntologyConceptQueryService.hop(
            managedBy,
            INCOMING,
            OntologyConceptQueryService.Inverses.of(List.of(manages, managedBy), property -> true),
            managerBoundEmployees("Director", managedBy));

    assertEquals("manages", hop.label());
    assertEquals(
        employeesJoinedOn("t0.employee_id = t1.manager_id"),
        sql(managerBoundEmployees("Manager", managedBy), hop));
  }

  @Test
  void aHiddenInverseBoundInSeveralCompositeKeysNamesTheBoundColumn() {
    final OntologyProperty manages = manages();
    final OntologyProperty managedBy = managedBy(manages);
    final List<TableConstraint> keys =
        List.of(
            compositeSelfKey("manager_id", "tenant_id", "employee_id", "tenant_id"),
            compositeSelfKey("manager_id", "region", "employee_id", "region"));

    final Hop hop =
        OntologyConceptQueryService.hop(
            manages,
            INCOMING,
            OntologyConceptQueryService.Inverses.of(
                List.of(manages, managedBy), property -> property == manages),
            managerBoundEmployees("Manager", managedBy, keys));

    assertEquals(
        "Hop 1 (manages): manager_id is in several foreign keys between "
            + "finance.warehouse.payments.employees and finance.warehouse.payments.employees",
        assertThrows(
                BadRequestException.class,
                () -> sql(managerBoundEmployees("Employee", managedBy, keys), hop))
            .getMessage());
  }

  @Test
  void aHopWhosePropertyDeclaresNoInverseKeepsItsPropertyAndLabel() {
    final OntologyProperty reportsTo =
        new OntologyProperty()
            .withId(UUID.randomUUID())
            .withName("reportsTo")
            .withKind(OntologyPropertyKind.OBJECT)
            .withDomain(List.of(MANAGER_IRI))
            .withRange(List.of(EMPLOYEE_IRI));

    final Hop hop =
        OntologyConceptQueryService.hop(
            reportsTo,
            INCOMING,
            OntologyConceptQueryService.Inverses.NONE,
            new BoundConcept("Manager", List.of()));

    assertEquals(reportsTo.getId(), hop.property());
    assertNull(hop.inverse());
    assertEquals("reports to", hop.label());
  }

  @Test
  void aStoredRowFilterIsParsedAsTheColumnsTypeAndAppliedByTheStatement() {
    final BindingRow stored = filteredTransfers("void' OR '1'='1");

    final BoundTable bound =
        OntologyBoundTables.of(
            transfers(ColumnDataType.VARCHAR), stored, Map.of(TRANSFER_ID.getId(), TRANSFER_ID));

    assertEquals(
        "SELECT `transfer_id`\nFROM `payments`.`transfers`\n"
            + "WHERE `status` <> 'void'' OR ''1''=''1'\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                new BoundConcept("Funds Transfer", List.of(bound)), List.of())
            .sql());
  }

  @Test
  void aStoredRowFilterThatNoLongerParsesIsABadRequestThatNamesTheTable() {
    final BindingRow stored = filteredTransfers("void");
    final Table retyped = transfers(ColumnDataType.INT);
    final Table withoutTheColumn =
        transfers(ColumnDataType.VARCHAR).withColumns(List.of(column("transfer_id")));

    assertEquals(
        "The row filter of finance.warehouse.payments.transfers no longer applies. The value for"
            + " column status does not parse as INT: a whole number is written in ASCII digits,"
            + " with a leading minus sign when negative and no leading zeros",
        assertThrows(BadRequestException.class, () -> statementOver(retyped, stored)).getMessage());
    assertEquals(
        "The row filter of finance.warehouse.payments.transfers no longer applies. A row filter"
            + " column must exist in the bound table",
        assertThrows(BadRequestException.class, () -> statementOver(withoutTheColumn, stored))
            .getMessage());
  }

  @Test
  void theRowFilterOfATableTheStatementDoesNotReadIsNeverParsed() {
    final BoundTable stale =
        OntologyBoundTables.of(transfers(ColumnDataType.INT), filteredTransfers("void"), Map.of());
    final BoundTable customers =
        new BoundTable(
            "finance.warehouse.payments.customers",
            "Mysql",
            List.of(List.of("customer_id")),
            Map.of(),
            List.of(),
            List.of());
    final BoundTable settled =
        new BoundTable(
            "finance.warehouse.payments.settled_transfers",
            "Mysql",
            List.of(List.of("transfer_id")),
            Map.of(),
            List.of(),
            List.of(
                new TableConstraint()
                    .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                    .withColumns(List.of("customer_id"))
                    .withReferredColumns(
                        List.of("finance.warehouse.payments.customers.customer_id"))));

    assertEquals(
        "SELECT t1.`transfer_id`\nFROM `payments`.`customers` t0\n"
            + "JOIN `payments`.`settled_transfers` t1 ON t0.`customer_id` = t1.`customer_id`\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                new BoundConcept("Customer", List.of(customers)),
                List.of(
                    new Hop(
                        UUID.randomUUID(),
                        null,
                        "sent",
                        new BoundConcept("Funds Transfer", List.of(stale, settled)))))
            .sql());
  }

  private static String statementOver(final Table table, final BindingRow stored) {
    return OntologyConceptSqlGenerator.generate(
            new BoundConcept(
                "Funds Transfer", List.of(OntologyBoundTables.of(table, stored, Map.of()))),
            List.of())
        .sql();
  }

  private static BindingRow filteredTransfers(final String value) {
    return new BindingRow(
        TRANSFER,
        asset(TRANSFER, 1),
        OntologyBindingAssetType.TABLE,
        "hash1",
        List.of(
            new OntologyColumnBinding()
                .withPropertyId(TRANSFER_ID.getId())
                .withColumnPath(List.of("transfer_id"))),
        null,
        null,
        new OntologyRowFilter()
            .withColumn(List.of("status"))
            .withOperator(OntologyRowFilterOperator.NOT_EQUALS)
            .withValue(value));
  }

  private static Table transfers(final ColumnDataType statusType) {
    return new Table()
        .withFullyQualifiedName("finance.warehouse.payments.transfers")
        .withServiceType(DatabaseServiceType.Mysql)
        .withColumns(List.of(column("transfer_id"), column("status").withDataType(statusType)));
  }

  private static Column column(final String name) {
    return new Column().withName(name).withDataType(ColumnDataType.INT);
  }

  private static OntologyProperty manages() {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName("manages")
        .withKind(OntologyPropertyKind.OBJECT)
        .withIri(MANAGES_IRI)
        .withDomain(List.of(MANAGER_IRI))
        .withRange(List.of(EMPLOYEE_IRI))
        .withInverse(MANAGED_BY_IRI);
  }

  private static OntologyProperty managedBy(final OntologyProperty manages) {
    return new OntologyProperty()
        .withId(UUID.randomUUID())
        .withName("managedBy")
        .withKind(OntologyPropertyKind.OBJECT)
        .withIri(MANAGED_BY_IRI)
        .withDomain(List.of(EMPLOYEE_IRI))
        .withRange(List.of(MANAGER_IRI))
        .withInverse(manages.getIri());
  }

  private static BoundConcept managerBoundEmployees(
      final String label, final OntologyProperty managedBy) {
    return managerBoundEmployees(
        label,
        managedBy,
        List.of(
            new TableConstraint()
                .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                .withColumns(List.of("manager_id"))
                .withReferredColumns(List.of("finance.warehouse.payments.employees.employee_id"))));
  }

  private static BoundConcept managerBoundEmployees(
      final String label, final OntologyProperty managedBy, final List<TableConstraint> keys) {
    return new BoundConcept(
        label,
        List.of(
            new BoundTable(
                "finance.warehouse.payments.employees",
                "Postgres",
                List.of(List.of("employee_id"), List.of("manager_id")),
                Map.of(managedBy.getId(), List.of("manager_id")),
                List.of(),
                keys)));
  }

  private static TableConstraint compositeSelfKey(
      final String column, final String other, final String referred, final String otherReferred) {
    return new TableConstraint()
        .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
        .withColumns(List.of(column, other))
        .withReferredColumns(
            List.of(
                "finance.warehouse.payments.employees." + referred,
                "finance.warehouse.payments.employees." + otherReferred));
  }

  private static String employeesJoinedOn(final String on) {
    return "SELECT t1.employee_id, t1.manager_id\nFROM payments.employees t0\n"
        + "JOIN payments.employees t1 ON "
        + on
        + "\nLIMIT 50";
  }

  private static String sql(final BoundConcept from, final Hop hop) {
    return OntologyConceptSqlGenerator.generate(from, List.of(hop)).sql();
  }

  /** The label a hop is returned with and the statement over it. The label is no part of the SQL. */
  private static List<String> labelAndSql(final BoundConcept from, final Hop hop) {
    return List.of(hop.label(), sql(from, hop));
  }

  private static List<BindingRow> rows(final UUID concept, final int count) {
    return IntStream.rangeClosed(1, count)
        .mapToObj(
            index ->
                new BindingRow(
                    concept,
                    asset(concept, index),
                    OntologyBindingAssetType.TABLE,
                    "hash" + index,
                    List.of()))
        .toList();
  }

  private static UUID asset(final UUID concept, final int index) {
    return new UUID(concept.getMostSignificantBits(), index);
  }

  private static Map<UUID, List<UUID>> assetIds(final Map<UUID, List<BindingRow>> rows) {
    return rows.entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                entry -> entry.getValue().stream().map(BindingRow::assetId).toList()));
  }

  private static BoundTable transfersTable(final BindingRow row) {
    return new BoundTable(
        "finance.warehouse.payments.transfers_" + row.assetId().getLeastSignificantBits(),
        "Postgres",
        List.of(List.of("transfer_id")),
        Map.of(),
        List.of(),
        List.of());
  }
}

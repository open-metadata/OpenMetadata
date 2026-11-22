package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.data.OntologyConceptQueryDialect;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundConcept;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.BoundTable;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.Generated;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.Hop;
import org.openmetadata.service.ontology.sql.TypedValues;

class OntologyConceptSqlGeneratorTest {
  private static final String TRANSFERS = "finance.warehouse.payments.transfers";
  private static final String CUSTOMERS = "finance.warehouse.payments.customers";
  private static final String ACCOUNTS = "finance.warehouse.payments.accounts";
  private static final String LEDGER = "finance.warehouse.payments.ledger";
  private static final String EMPLOYEES = "finance.warehouse.payments.employees";
  private static final String CATEGORIES = "finance.warehouse.payments.categories";
  private static final String VIP_CUSTOMERS = "finance.warehouse.payments.vip_customers";
  private static final UUID PART_OF = UUID.randomUUID();
  private static final UUID PAID_BY = UUID.randomUUID();
  private static final UUID RECEIVED_BY = UUID.randomUUID();
  private static final UUID HOLDS = UUID.randomUUID();
  private static final UUID MANAGED_BY = UUID.randomUUID();
  private static final UUID MANAGES = UUID.randomUUID();
  private static final UUID PRIMARY_ACCOUNT = UUID.randomUUID();
  private static final UUID PRIMARY_ACCOUNT_OF = UUID.randomUUID();
  private static final UUID HAS_PART = UUID.randomUUID();

  @Test
  void oneTableSelectsTheBoundColumnsWithTheRowLimit() {
    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", table(TRANSFERS, "Snowflake", "transfer_id", "amount_usd")),
            List.of());

    assertEquals(
        "SELECT \"transfer_id\", \"amount_usd\"\nFROM \"payments\".\"transfers\"\nLIMIT 50",
        generated.sql());
    assertEquals(OntologyConceptQueryDialect.SNOWFLAKE, generated.dialect());
    assertEquals("finance", generated.service());
    assertEquals("Snowflake", generated.serviceType());
    assertEquals(List.of(TRANSFERS), generated.tables());
  }

  @Test
  void aTableWithNoColumnBindingsSelectsEverything() {
    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", table(TRANSFERS, "Mysql")), List.of());

    assertEquals("SELECT *\nFROM `payments`.`transfers`\nLIMIT 50", generated.sql());
  }

  @Test
  void twoHopsJoinThroughForeignKeysInEitherDirection() {
    final BoundTable transfers =
        withConstraints(
            table(TRANSFERS, "Postgres", "transfer_id", "customer_id"),
            foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id"));
    final BoundTable accounts =
        withConstraints(
            table(ACCOUNTS, "Postgres", "account_id", "iban"),
            foreignKey(List.of("owner_id", "owner_region"), CUSTOMERS, "customer_id", "region"));
    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", transfers),
            List.of(
                new Hop(
                    PART_OF,
                    null,
                    "part of",
                    concept("Customer", table(CUSTOMERS, "Postgres", "name"))),
                new Hop(PAID_BY, null, "holds", concept("Account", accounts))));

    assertEquals(
        String.join(
            "\n",
            "SELECT t2.account_id, t2.iban",
            "FROM payments.transfers t0",
            "JOIN payments.customers t1 ON t0.customer_id = t1.customer_id",
            "JOIN payments.accounts t2 ON t1.customer_id = t2.owner_id AND t1.region = t2.owner_region",
            "LIMIT 50"),
        generated.sql());
    assertEquals(List.of(TRANSFERS, CUSTOMERS, ACCOUNTS), generated.tables());
  }

  @Test
  void aHopWithoutAConstraintJoinsTheObjectPropertyColumnToTheTargetIdentifier() {
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id"), List.of("payer_id")),
            Map.of(PAID_BY, List.of("payer_id")),
            List.of("transfer_id"),
            List.of());
    final BoundTable customers =
        new BoundTable(
            CUSTOMERS,
            "Postgres",
            List.of(List.of("customer_id"), List.of("name")),
            Map.of(),
            List.of("customer_id"),
            List.of());

    final Generated forward =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", transfers),
            List.of(new Hop(PAID_BY, null, "paid by", concept("Customer", customers))));
    final Generated inverse =
        OntologyConceptSqlGenerator.generate(
            concept("Customer", customers),
            List.of(new Hop(PAID_BY, null, "pays", concept("Funds Transfer", transfers))));

    assertEquals(
        "SELECT t1.customer_id, t1.name\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.payer_id = t1.customer_id\nLIMIT 50",
        forward.sql());
    assertEquals(
        "SELECT t1.transfer_id, t1.payer_id\nFROM payments.customers t0\n"
            + "JOIN payments.transfers t1 ON t0.customer_id = t1.payer_id\nLIMIT 50",
        inverse.sql());
  }

  @Test
  void aBindingWinsOverAForeignKeyOnAnotherColumnAndOtherServicesAreNeverJoined() {
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("payer_id")),
            Map.of(PAID_BY, List.of("payer_id")),
            List.of(),
            List.of(foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id")));
    final BoundTable elsewhere =
        new BoundTable(
            "crm.db.payments.customers", "Postgres", List.of(), Map.of(), List.of("id"), List.of());
    final BoundTable customers =
        new BoundTable(
            CUSTOMERS, "Postgres", List.of(), Map.of(), List.of("customer_id"), List.of());

    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", transfers),
            List.of(
                new Hop(
                    PAID_BY,
                    null,
                    "paid\nby",
                    new BoundConcept("Customer", List.of(elsewhere, customers)))));

    assertEquals(
        "SELECT t1.*\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.payer_id = t1.customer_id\nLIMIT 50",
        generated.sql());
  }

  @Test
  void aBoundHopIgnoresTheOnlyForeignKeyWhenItIsOnAnotherColumn() {
    assertEquals(
        "SELECT t1.customer_id\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.payee_id = t1.customer_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Funds Transfer", payeeBoundTransfers()),
                List.of(
                    new Hop(
                        RECEIVED_BY,
                        null,
                        "received by",
                        concept("Customer", identifiedCustomers()))))
            .sql());
  }

  @Test
  void aBoundHopFromTheReferredTableIgnoresTheOnlyForeignKeyWhenItIsOnAnotherColumn() {
    assertEquals(
        "SELECT t1.transfer_id\nFROM payments.customers t0\n"
            + "JOIN payments.transfers t1 ON t0.customer_id = t1.payee_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Customer", identifiedCustomers()),
                List.of(
                    new Hop(
                        RECEIVED_BY,
                        null,
                        "received",
                        concept("Funds Transfer", payeeBoundTransfers()))))
            .sql());
  }

  @Test
  void aForeignKeyThatAgreesWithTheBindingJoinsWithoutAnIdentifier() {
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(RECEIVED_BY, List.of("payee_id")),
            List.of(),
            List.of(foreignKey(List.of("payee_id"), CUSTOMERS, "customer_id")));

    assertEquals(
        "SELECT t1.name\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.payee_id = t1.customer_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Funds Transfer", transfers),
                List.of(
                    new Hop(
                        RECEIVED_BY,
                        null,
                        "received by",
                        concept("Customer", table(CUSTOMERS, "Postgres", "name")))))
            .sql());
  }

  @Test
  void anUnboundHopWithAForeignKeyInEachDirectionIsANamedBadRequest() {
    final BoundTable customers =
        withConstraints(
            table(CUSTOMERS, "Postgres", "customer_id"),
            foreignKey(List.of("primary_account_id"), ACCOUNTS, "account_id"));
    final BoundTable accounts =
        withConstraints(
            table(ACCOUNTS, "Postgres", "account_id"),
            foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id"));

    assertEquals(
        "Hop 1 (holds): several foreign keys join "
            + CUSTOMERS
            + " and "
            + ACCOUNTS
            + "; bind the holds property to one of their columns",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        concept("Customer", customers),
                        List.of(new Hop(HOLDS, null, "holds", concept("Account", accounts)))))
            .getMessage());
  }

  @Test
  void aBindingPicksBetweenForeignKeysInEachDirection() {
    final BoundTable customers =
        withConstraints(
            table(CUSTOMERS, "Postgres", "customer_id"),
            foreignKey(List.of("primary_account_id"), ACCOUNTS, "account_id"));
    final BoundTable accounts =
        new BoundTable(
            ACCOUNTS,
            "Postgres",
            List.of(List.of("account_id")),
            Map.of(HOLDS, List.of("customer_id")),
            List.of(),
            List.of(foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id")));

    assertEquals(
        "SELECT t1.account_id\nFROM payments.customers t0\n"
            + "JOIN payments.accounts t1 ON t0.customer_id = t1.customer_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Customer", customers),
                List.of(new Hop(HOLDS, null, "holds", concept("Account", accounts))))
            .sql());
  }

  @Test
  void aBoundHopSkipsAnEarlierCandidateWhoseForeignKeyIgnoresTheBinding() {
    final BoundTable customers =
        new BoundTable(
            CUSTOMERS,
            "Postgres",
            List.of(List.of("customer_id")),
            Map.of(),
            List.of("customer_id"),
            List.of());
    final BoundTable ledger =
        withConstraints(
            table(LEDGER, "Postgres", "entry_id"),
            foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id"));
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(RECEIVED_BY, List.of("payee_id")),
            List.of("transfer_id"),
            List.of());

    assertEquals(
        "SELECT t1.transfer_id\nFROM payments.customers t0\n"
            + "JOIN payments.transfers t1 ON t0.customer_id = t1.payee_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Customer", customers),
                List.of(
                    new Hop(
                        RECEIVED_BY,
                        null,
                        "received",
                        new BoundConcept("Funds Transfer", List.of(ledger, transfers)))))
            .sql());
  }

  @Test
  void aHopBoundOnBothTablesFollowsThePreviousTablesBinding() {
    final BoundTable customers =
        new BoundTable(
            CUSTOMERS,
            "Postgres",
            List.of(List.of("customer_id")),
            Map.of(RECEIVED_BY, List.of("favourite_transfer_id")),
            List.of("customer_id"),
            List.of(foreignKey(List.of("favourite_transfer_id"), TRANSFERS, "transfer_id")));

    assertEquals(
        "SELECT t1.customer_id\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.payee_id = t1.customer_id\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Funds Transfer", payeeBoundTransfers()),
                List.of(new Hop(RECEIVED_BY, null, "received by", concept("Customer", customers))))
            .sql());
  }

  @Test
  void identifiersAreQuotedInEachDialectsStyle() {
    final String table = "finance.warehouse.\"Payments Core\".transfers";

    assertEquals(
        "SELECT \"Amount USD\", \"order\", \"transfer_id\"\nFROM \"Payments Core\".\"transfers\"\nLIMIT 50",
        sqlFor(table, "Snowflake"));
    assertEquals(
        "SELECT `Amount USD`, `order`, `transfer_id`\nFROM `Payments Core`.`transfers`\nLIMIT 50",
        sqlFor(table, "BigQuery"));
    assertEquals(
        "SELECT `Amount USD`, `order`, `transfer_id`\nFROM `Payments Core`.`transfers`\nLIMIT 50",
        sqlFor(table, "Mysql"));
    assertEquals(
        "SELECT `Amount USD`, `order`, `transfer_id`\nFROM `Payments Core`.`transfers`\nLIMIT 50",
        sqlFor(table, "Iomete"));
    assertEquals(
        "SELECT TOP 50 [Amount USD], [order], [transfer_id]\nFROM [Payments Core].[transfers]",
        sqlFor(table, "Mssql"));
    assertEquals(OntologyConceptQueryDialect.ANSI, OntologyConceptSqlGenerator.dialectOf("Trino"));
    assertEquals(
        OntologyConceptQueryDialect.SPARK, OntologyConceptSqlGenerator.dialectOf("Iomete"));
  }

  @Test
  void snowflakeQuotesEachNameExactlyAsStored() {
    assertEquals(
        "SELECT \"TRANSFER_ID\", \"AMOUNT_USD\"\nFROM \"PAYMENTS\".\"TRANSFERS\"\nLIMIT 50",
        sqlFor("FINANCE.WAREHOUSE.PAYMENTS.TRANSFERS", "Snowflake", "TRANSFER_ID", "AMOUNT_USD"));
    assertEquals(
        "SELECT \"transfer_id\", \"amount_usd\"\nFROM \"payments\".\"transfers\"\nLIMIT 50",
        sqlFor("finance.warehouse.payments.transfers", "Snowflake", "transfer_id", "amount_usd"));
  }

  @Test
  void eachDialectQuotesItsOwnReservedWords() {
    assertEquals(
        "SELECT `rank`, `index`, `groups`\nFROM `payments`.`transfers`\nLIMIT 50",
        sqlFor(TRANSFERS, "Mysql", "rank", "index", "groups"));
    assertEquals(
        "SELECT \"only\", \"fetch\", \"constraint\", \"cast\"\nFROM payments.transfers\nLIMIT 50",
        sqlFor(TRANSFERS, "Postgres", "only", "fetch", "constraint", "cast"));
    assertEquals(
        "SELECT `hash`, `qualify`, `except`, `over`\nFROM `payments`.`transfers`\nLIMIT 50",
        sqlFor(TRANSFERS, "BigQuery", "hash", "qualify", "except", "over"));
    assertEquals(
        "SELECT \"start\", \"sample\", \"qualify\", \"account\"\nFROM \"payments\".\"transfers\"\nLIMIT 50",
        sqlFor(TRANSFERS, "Snowflake", "start", "sample", "qualify", "account"));
    assertEquals(
        "SELECT TOP 50 [top], [file], [public]\nFROM [payments].[transfers]",
        sqlFor(TRANSFERS, "Mssql", "top", "file", "public"));
  }

  @Test
  void aServiceWithNoSupportedDialectIsANamedBadRequest() {
    assertEquals(
        "SQL generation does not support Oracle",
        assertThrows(BadRequestException.class, () -> sqlFor(TRANSFERS, "Oracle", "transfer_id"))
            .getMessage());
    assertEquals(
        "SQL generation does not support MongoDB",
        assertThrows(BadRequestException.class, () -> sqlFor(TRANSFERS, "MongoDB", "transfer_id"))
            .getMessage());
  }

  @Test
  void severalForeignKeysToOneTableUseTheOneTheHopPropertyIsBoundTo() {
    final BoundTable payments =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(RECEIVED_BY, List.of("payee_id")),
            List.of("transfer_id"),
            List.of(
                foreignKey(List.of("payer_id"), CUSTOMERS, "customer_id"),
                foreignKey(List.of("payee_id"), CUSTOMERS, "customer_id")));
    final BoundTable customers = table(CUSTOMERS, "Postgres", "customer_id", "name");

    final Generated forward =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", payments),
            List.of(new Hop(RECEIVED_BY, null, "received by", concept("Customer", customers))));
    final Generated inverse =
        OntologyConceptSqlGenerator.generate(
            concept("Customer", customers),
            List.of(new Hop(RECEIVED_BY, null, "received", concept("Funds Transfer", payments))));

    assertEquals(
        "SELECT t1.customer_id, t1.name\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.payee_id = t1.customer_id\nLIMIT 50",
        forward.sql());
    assertEquals(
        "SELECT t1.transfer_id\nFROM payments.customers t0\n"
            + "JOIN payments.transfers t1 ON t0.customer_id = t1.payee_id\nLIMIT 50",
        inverse.sql());
  }

  @Test
  void severalForeignKeysToOneTableWithNoBindingAreANamedBadRequest() {
    final BoundTable payments =
        withConstraints(
            table(TRANSFERS, "Postgres", "transfer_id"),
            foreignKey(List.of("payer_id"), CUSTOMERS, "customer_id"),
            foreignKey(List.of("payee_id"), CUSTOMERS, "customer_id"));

    final BadRequestException ambiguous =
        assertThrows(
            BadRequestException.class,
            () ->
                OntologyConceptSqlGenerator.generate(
                    concept("Funds Transfer", payments),
                    List.of(
                        new Hop(
                            RECEIVED_BY,
                            null,
                            "received by",
                            concept("Customer", table(CUSTOMERS, "Postgres", "name"))))));

    assertEquals(
        "Hop 1 (received by): several foreign keys join "
            + TRANSFERS
            + " and "
            + CUSTOMERS
            + "; bind the received by property to one of their columns",
        ambiguous.getMessage());
  }

  @Test
  void anUnboundSelfRelationJoinsTheTablesOneForeignKeyToItself() {
    final BoundTable employees =
        withConstraints(
            table(EMPLOYEES, "Postgres", "employee_id"),
            foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id"));
    final BoundConcept employee = concept("Employee", employees);

    assertEquals(
        "SELECT t1.employee_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.manager_id = t1.employee_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                employee, List.of(new Hop(MANAGED_BY, null, "managed by", employee)))
            .sql());
  }

  @Test
  void anUnboundHopBetweenTwoConceptsBoundToOneTableJoinsItsOneForeignKey() {
    final BoundTable employees =
        withConstraints(
            table(EMPLOYEES, "Postgres", "employee_id"),
            foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id"));
    final BoundTable managers =
        withConstraints(
            table(EMPLOYEES, "Postgres", "name"),
            foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id"));

    assertEquals(
        "SELECT t1.name\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.manager_id = t1.employee_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Employee", employees),
                List.of(new Hop(MANAGED_BY, null, "managed by", concept("Manager", managers))))
            .sql());
  }

  @Test
  void anUnboundSelfRelationOverTwoForeignKeysToItselfIsANamedBadRequest() {
    final BoundTable employees =
        withConstraints(
            table(EMPLOYEES, "Postgres", "employee_id"),
            foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id"),
            foreignKey(List.of("mentor_id"), EMPLOYEES, "employee_id"));
    final BoundConcept employee = concept("Employee", employees);

    assertEquals(
        "Hop 1 (managed by): several foreign keys join "
            + EMPLOYEES
            + " and "
            + EMPLOYEES
            + "; bind the managed by property to one of their columns",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        employee, List.of(new Hop(MANAGED_BY, null, "managed by", employee))))
            .getMessage());
  }

  @Test
  void anUnboundSelfRelationWhoseInverseIsBoundJoinsAgainstTheKey() {
    final BoundConcept employee = concept("Employee", managerBoundEmployees());

    assertEquals(
        "SELECT t1.employee_id, t1.manager_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.employee_id = t1.manager_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                employee, List.of(new Hop(MANAGES, MANAGED_BY, "manages", employee)))
            .sql());
  }

  @Test
  void aBoundSelfRelationWithADeclaredInverseJoinsAlongTheKey() {
    final BoundConcept employee = concept("Employee", managerBoundEmployees());

    assertEquals(
        "SELECT t1.employee_id, t1.manager_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.manager_id = t1.employee_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                employee, List.of(new Hop(MANAGED_BY, MANAGES, "managed by", employee)))
            .sql());
  }

  @Test
  void anUnboundHopBetweenTwoConceptsOfOneTableFollowsTheTargetsBindingOfTheInverse() {
    final BoundTable managers =
        withConstraints(
            table(EMPLOYEES, "Postgres", "name"),
            foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id"));

    assertEquals(
        "SELECT t1.employee_id, t1.manager_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.employee_id = t1.manager_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Manager", managers),
                List.of(
                    new Hop(
                        MANAGES,
                        MANAGED_BY,
                        "manages",
                        concept("Employee", managerBoundEmployees()))))
            .sql());
  }

  @Test
  void anUnboundSelfRelationWithAnUnboundInverseIsANamedBadRequest() {
    final BoundConcept employee =
        concept(
            "Employee",
            withConstraints(
                table(EMPLOYEES, "Postgres", "employee_id"),
                foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id")));

    assertEquals(
        "Hop 1 (manages): the foreign key from manager_id to employee_id joins "
            + EMPLOYEES
            + " to itself in either direction; bind the manages property or its inverse to"
            + " manager_id",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        employee, List.of(new Hop(MANAGES, MANAGED_BY, "manages", employee))))
            .getMessage());
    assertEquals(
        "Hop 1 (managed by): the foreign key from manager_id to employee_id joins "
            + EMPLOYEES
            + " to itself in either direction; bind the managed by property or its inverse to"
            + " manager_id",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        employee, List.of(new Hop(MANAGED_BY, MANAGES, "managed by", employee))))
            .getMessage());
  }

  @Test
  void anUnboundSelfRelationThatIsItsOwnInverseJoinsAlongTheKey() {
    final BoundConcept employee =
        concept(
            "Employee",
            withConstraints(
                table(EMPLOYEES, "Postgres", "employee_id"),
                foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id")));

    assertEquals(
        "SELECT t1.employee_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.manager_id = t1.employee_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                employee, List.of(new Hop(MANAGED_BY, MANAGED_BY, "managed by", employee)))
            .sql());
  }

  @Test
  void anUnboundHopWhoseInverseIsBoundPicksBetweenForeignKeysInEachDirection() {
    final BoundTable accounts =
        withConstraints(
            table(ACCOUNTS, "Postgres", "account_id"),
            foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id"));
    final BoundTable customers =
        new BoundTable(
            CUSTOMERS,
            "Postgres",
            List.of(List.of("customer_id")),
            Map.of(PRIMARY_ACCOUNT, List.of("primary_account_id")),
            List.of(),
            List.of(foreignKey(List.of("primary_account_id"), ACCOUNTS, "account_id")));

    assertEquals(
        "SELECT t1.customer_id\nFROM payments.accounts t0\n"
            + "JOIN payments.customers t1 ON t0.account_id = t1.primary_account_id"
            + "\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Account", accounts),
                List.of(
                    new Hop(
                        PRIMARY_ACCOUNT_OF,
                        PRIMARY_ACCOUNT,
                        "primary account of",
                        concept("Customer", customers))))
            .sql());
  }

  @Test
  void anUnboundSelfRelationWhoseInverseIsBoundToAColumnWithoutAKeyJoinsAgainstTheIdentifier() {
    final BoundConcept employee =
        concept(
            "Employee",
            new BoundTable(
                EMPLOYEES,
                "Postgres",
                List.of(List.of("employee_id"), List.of("boss_id")),
                Map.of(MANAGED_BY, List.of("boss_id")),
                List.of("employee_id"),
                List.of()));

    assertEquals(
        "SELECT t1.employee_id, t1.boss_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.employee_id = t1.boss_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                employee, List.of(new Hop(MANAGES, MANAGED_BY, "manages", employee)))
            .sql());
  }

  @Test
  void anUnboundSelfRelationWhoseInverseIsBoundToOneColumnOfACompositeKeyJoinsTheWholeKey() {
    final BoundConcept category = concept("Category", partOfBoundCategories());

    assertEquals(
        "SELECT t1.category_id, t1.parent_id\nFROM payments.categories t0\n"
            + "JOIN payments.categories t1"
            + " ON t0.category_id = t1.parent_id AND t0.region = t1.parent_region\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                category, List.of(new Hop(HAS_PART, PART_OF, "has part", category)))
            .sql());
  }

  @Test
  void aSelfRelationBoundToOneColumnOfACompositeKeyJoinsTheWholeKey() {
    final BoundConcept category = concept("Category", partOfBoundCategories());

    assertEquals(
        "SELECT t1.category_id, t1.parent_id\nFROM payments.categories t0\n"
            + "JOIN payments.categories t1"
            + " ON t0.parent_id = t1.category_id AND t0.parent_region = t1.region\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                category, List.of(new Hop(PART_OF, HAS_PART, "part of", category)))
            .sql());
  }

  @Test
  void anUnboundSelfRelationOverACompositeKeyAsksForABindingToOneOfItsColumns() {
    final BoundConcept category =
        concept(
            "Category",
            withConstraints(
                table(CATEGORIES, "Postgres", "category_id", "parent_id"),
                foreignKey(
                    List.of("parent_id", "parent_region"), CATEGORIES, "category_id", "region")));

    assertEquals(
        "Hop 1 (has part): the foreign key from parent_id, parent_region to category_id, region"
            + " joins "
            + CATEGORIES
            + " to itself in either direction; bind the has part property or its inverse to one"
            + " of parent_id, parent_region",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        category, List.of(new Hop(HAS_PART, PART_OF, "has part", category))))
            .getMessage());
  }

  @Test
  void aHopBoundToOneColumnOfACompositeKeyToAnotherTableJoinsTheWholeKey() {
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(PAID_BY, List.of("payer_id")),
            List.of(),
            List.of(
                foreignKey(
                    List.of("payer_id", "payer_region"), CUSTOMERS, "customer_id", "region")));

    assertEquals(
        "SELECT t1.customer_id\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1"
            + " ON t0.payer_id = t1.customer_id AND t0.payer_region = t1.region\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Funds Transfer", transfers),
                List.of(
                    new Hop(PAID_BY, null, "paid by", concept("Customer", identifiedCustomers()))))
            .sql());
  }

  @Test
  void aBoundColumnInSeveralCompositeKeysToTheTargetIsANamedBadRequest() {
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(PAID_BY, List.of("payer_id")),
            List.of(),
            List.of(
                foreignKey(List.of("payer_id", "payer_region"), CUSTOMERS, "customer_id", "region"),
                foreignKey(
                    List.of("payer_id", "payer_branch"), CUSTOMERS, "customer_id", "branch")));

    assertEquals(
        "Hop 1 (paid by): payer_id is in several foreign keys between "
            + TRANSFERS
            + " and "
            + CUSTOMERS,
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        concept("Funds Transfer", transfers),
                        List.of(
                            new Hop(
                                PAID_BY,
                                null,
                                "paid by",
                                concept("Customer", identifiedCustomers())))))
            .getMessage());
  }

  @Test
  void aKeyEqualToTheBoundColumnWinsOverKeysThatContainIt() {
    final BoundConcept employee =
        concept(
            "Employee",
            new BoundTable(
                EMPLOYEES,
                "Postgres",
                List.of(List.of("employee_id")),
                Map.of(MANAGED_BY, List.of("manager_id")),
                List.of("employee_id"),
                List.of(
                    foreignKey(
                        List.of("manager_id", "tenant_id"), EMPLOYEES, "employee_id", "tenant_id"),
                    foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id"),
                    foreignKey(
                        List.of("manager_id", "region"), EMPLOYEES, "employee_id", "region"))));

    assertEquals(
        "SELECT t1.employee_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.manager_id = t1.employee_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                employee, List.of(new Hop(MANAGED_BY, MANAGES, "managed by", employee)))
            .sql());
  }

  @Test
  void aLaterCandidatesEqualKeyWinsOverAnEarlierCandidatesContainingKeys() {
    final BoundTable transfers =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("transfer_id")),
            Map.of(PAID_BY, List.of("payer_id")),
            List.of(),
            List.of(
                foreignKey(List.of("payer_id", "payer_region"), CUSTOMERS, "customer_id", "region"),
                foreignKey(List.of("payer_id", "payer_branch"), CUSTOMERS, "customer_id", "branch"),
                foreignKey(List.of("payer_id"), VIP_CUSTOMERS, "customer_id")));
    final BoundTable vipCustomers =
        new BoundTable(
            VIP_CUSTOMERS,
            "Postgres",
            List.of(List.of("customer_id")),
            Map.of(),
            List.of("customer_id"),
            List.of());

    assertEquals(
        "SELECT t1.customer_id\nFROM payments.transfers t0\n"
            + "JOIN payments.vip_customers t1 ON t0.payer_id = t1.customer_id\n"
            + "LIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Funds Transfer", transfers),
                List.of(
                    new Hop(
                        PAID_BY,
                        null,
                        "paid by",
                        new BoundConcept(
                            "Customer", List.of(identifiedCustomers(), vipCustomers)))))
            .sql());
  }

  @Test
  void aHopNeverJoinsATableInAnotherDatabaseOfTheService() {
    final String otherDatabase = "finance.analytics.crm.customers";
    final BoundTable payments =
        withConstraints(
            table(TRANSFERS, "Snowflake", "transfer_id"),
            foreignKey(List.of("customer_id"), otherDatabase, "customer_id"));

    assertEquals(
        "Hop 1 (paid by): no foreign key or object-property binding joins "
            + TRANSFERS
            + " to a table bound to Customer",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        concept("Funds Transfer", payments),
                        List.of(
                            new Hop(
                                PAID_BY,
                                null,
                                "paid by",
                                concept("Customer", table(otherDatabase, "Snowflake", "name"))))))
            .getMessage());
  }

  @Test
  void aHopNeverJoinsATableOfAnotherService() {
    final BoundTable payments =
        new BoundTable(
            TRANSFERS,
            "Postgres",
            List.of(List.of("payer_id")),
            Map.of(PAID_BY, List.of("payer_id")),
            List.of(),
            List.of());
    final BoundTable elsewhere =
        new BoundTable(
            "crm.warehouse.payments.customers",
            "Postgres",
            List.of(),
            Map.of(),
            List.of("id"),
            List.of());

    assertEquals(
        "Hop 1 (paid by): no foreign key or object-property binding joins "
            + TRANSFERS
            + " to a table bound to Customer",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        concept("Funds Transfer", payments),
                        List.of(new Hop(PAID_BY, null, "paid by", concept("Customer", elsewhere)))))
            .getMessage());
  }

  @Test
  void aReferredColumnWithADotIsUnquotedBeforeDialectQuoting() {
    final BoundTable payments =
        withConstraints(
            table(TRANSFERS, "Postgres", "transfer_id"),
            foreignKey(List.of("customer_id"), CUSTOMERS, "\"cust.id\""));
    final BoundTable customers = table(CUSTOMERS, "Postgres", "name");

    assertEquals(
        "SELECT t1.name\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.customer_id = t1.\"cust.id\"\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(
                concept("Funds Transfer", payments),
                List.of(new Hop(PART_OF, null, "part of", concept("Customer", customers))))
            .sql());
  }

  @Test
  void embeddedQuoteCharactersAreEscaped() {
    final BoundTable table =
        new BoundTable(
            TRANSFERS,
            "Mysql",
            List.of(List.of("a`b"), List.of("c\"d")),
            Map.of(),
            List.of(),
            List.of());
    final BoundTable ansi =
        new BoundTable(
            TRANSFERS, "Postgres", List.of(List.of("c\"d")), Map.of(), List.of(), List.of());

    assertEquals(
        "SELECT `a``b`, `c\"d`\nFROM `payments`.`transfers`\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(concept("X", table), List.of()).sql());
    assertEquals(
        "SELECT \"c\"\"d\"\nFROM payments.transfers\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(concept("X", ansi), List.of()).sql());
  }

  static Stream<Arguments> filteredStatements() {
    return Stream.of(
        Arguments.of(
            "Postgres",
            "SELECT transfer_id\nFROM payments.transfers\nWHERE status = E'a''b\\\\c:d'\nLIMIT 50",
            "SELECT transfer_id\nFROM payments.transfers\nWHERE status = E'a''b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Redshift",
            "SELECT transfer_id\nFROM payments.transfers\nWHERE status = 'a''b\\\\c:d'\nLIMIT 50",
            "SELECT transfer_id\nFROM payments.transfers\nWHERE status = 'a''b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Trino",
            "SELECT transfer_id\nFROM payments.transfers\nWHERE status = 'a''b\\c:d'\nLIMIT 50",
            "SELECT transfer_id\nFROM payments.transfers\nWHERE status = 'a''b\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Mysql",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a''b\\\\c:d'\nLIMIT 50",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a''b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Clickhouse",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a''b\\\\c:d'\nLIMIT 50",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a''b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "BigQuery",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a\\'b\\\\c:d'\nLIMIT 50",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a\\'b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Snowflake",
            "SELECT \"transfer_id\"\nFROM \"payments\".\"transfers\"\nWHERE \"status\" = 'a''b\\\\c:d'\nLIMIT 50",
            "SELECT \"transfer_id\"\nFROM \"payments\".\"transfers\"\nWHERE \"status\" = 'a''b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Databricks",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a\\'b\\\\c:d'\nLIMIT 50",
            "SELECT `transfer_id`\nFROM `payments`.`transfers`\nWHERE `status` = 'a\\'b\\\\c\\:d'\nLIMIT 50"),
        Arguments.of(
            "Mssql",
            "SELECT TOP 50 [transfer_id]\nFROM [payments].[transfers]\nWHERE [status] = N'a''b\\c:d'",
            "SELECT TOP 50 [transfer_id]\nFROM [payments].[transfers]\nWHERE [status] = N'a''b\\c\\:d'"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("filteredStatements")
  void aRowFilterValueIsWrittenAsTheEngineOfTheServiceReadsItAndNeverAsItArrived(
      final String serviceType, final String sql, final String escapedSql) {
    final String arrived = "a'b\\c:d";
    final BoundTable transfers =
        filtered(
            table(TRANSFERS, serviceType, "transfer_id"),
            ColumnDataType.VARCHAR,
            filter("status", OntologyRowFilterOperator.EQUALS, arrived));

    final Generated generated =
        OntologyConceptSqlGenerator.generate(concept("Funds Transfer", transfers), List.of());

    assertEquals(sql, generated.sql());
    assertEquals(escapedSql, generated.escapedSql());
    assertFalse(generated.sql().contains(arrived), generated::sql);
  }

  @Test
  void theRowFilterOfEachTableReadIsAppliedUnderTheAliasOfThatTable() {
    final BoundTable transfers =
        filtered(
            withConstraints(
                table(TRANSFERS, "Postgres", "transfer_id"),
                foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id")),
            ColumnDataType.VARCHAR,
            filter("status", OntologyRowFilterOperator.IN, List.of("open", "held")));
    final BoundTable accounts =
        filtered(
            withConstraints(
                table(ACCOUNTS, "Postgres", "account_id"),
                foreignKey(List.of("owner_id"), CUSTOMERS, "customer_id")),
            ColumnDataType.DATE,
            filter("closed_on", OntologyRowFilterOperator.IS_NULL, null));

    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", transfers),
            List.of(
                new Hop(
                    PART_OF,
                    null,
                    "part of",
                    concept("Customer", table(CUSTOMERS, "Postgres", "name"))),
                new Hop(HOLDS, null, "holds", concept("Account", accounts))));

    assertEquals(
        String.join(
            "\n",
            "SELECT t2.account_id",
            "FROM payments.transfers t0",
            "JOIN payments.customers t1 ON t0.customer_id = t1.customer_id",
            "JOIN payments.accounts t2 ON t1.customer_id = t2.owner_id",
            "WHERE t0.status IN ('open', 'held')",
            "  AND t2.closed_on IS NULL",
            "LIMIT 50"),
        generated.sql());
  }

  @Test
  void aTableJoinedToItselfAppliesItsRowFilterToEachAlias() {
    final BoundTable employees =
        filtered(
            managerBoundEmployees(),
            ColumnDataType.BOOLEAN,
            filter("active", OntologyRowFilterOperator.EQUALS, true));

    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Employee", employees),
            List.of(new Hop(MANAGED_BY, null, "managed by", concept("Employee", employees))));

    assertEquals(
        "SELECT t1.employee_id, t1.manager_id\nFROM payments.employees t0\n"
            + "JOIN payments.employees t1 ON t0.manager_id = t1.employee_id\n"
            + "WHERE t0.active = TRUE\n  AND t1.active = TRUE\nLIMIT 50",
        generated.sql());
  }

  @Test
  void aRowFilterOnANestedColumnNamesEachSegmentOfItsPath() {
    final OntologyRowFilter onCity =
        new OntologyRowFilter()
            .withColumn(List.of("Address", "city"))
            .withOperator(OntologyRowFilterOperator.NOT_EQUALS)
            .withValue("Paris");
    final BoundTable customers =
        filtered(table(CUSTOMERS, "BigQuery", "name"), ColumnDataType.STRING, onCity);

    assertEquals(
        "SELECT `name`\nFROM `payments`.`customers`\nWHERE `Address`.`city` <> 'Paris'\nLIMIT 50",
        OntologyConceptSqlGenerator.generate(concept("Customer", customers), List.of()).sql());
  }

  @Test
  void aColonInANameIsBareForAPersonAndEscapedForAReaderOfParameters() {
    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept(
                "Funds Transfer", table("finance.warehouse.payments.t:1", "Postgres", "a:b", ":c")),
            List.of());

    assertEquals("SELECT \"a:b\", \":c\"\nFROM payments.\"t:1\"\nLIMIT 50", generated.sql());
    assertEquals(
        "SELECT \"a\\:b\", \"\\:c\"\nFROM payments.\"t\\:1\"\nLIMIT 50", generated.escapedSql());
  }

  @Test
  void aNameThatHoldsAControlCharacterIsANamedBadRequest() {
    assertEquals(
        "SQL generation does not support a name that holds a control character",
        assertThrows(BadRequestException.class, () -> sqlFor(TRANSFERS, "Postgres", "transfer\nid"))
            .getMessage());
    assertEquals(
        "SQL generation does not support a name that holds a control character",
        assertThrows(
                BadRequestException.class,
                () -> sqlFor("finance.warehouse.payments.\"trans\tfers\"", "Mysql", "transfer_id"))
            .getMessage());
  }

  @Test
  void aRelationLabelIsNoPartOfTheStatement() {
    final BoundTable transfers =
        withConstraints(
            table(TRANSFERS, "Postgres", "transfer_id"),
            foreignKey(List.of("customer_id"), CUSTOMERS, "customer_id"));
    final String label = "part of\n; DROP TABLE customers; -- */";

    final Generated generated =
        OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", transfers),
            List.of(
                new Hop(
                    PART_OF,
                    null,
                    label,
                    concept("Customer", table(CUSTOMERS, "Postgres", "name")))));

    assertEquals(
        "SELECT t1.name\nFROM payments.transfers t0\n"
            + "JOIN payments.customers t1 ON t0.customer_id = t1.customer_id\nLIMIT 50",
        generated.sql());
  }

  @Test
  void aMissingBindingIsANamedBadRequest() {
    final BoundConcept unbound = new BoundConcept("Funds Transfer", List.of());
    final BoundConcept transfers =
        concept("Funds Transfer", table(TRANSFERS, "Postgres", "transfer_id"));

    assertEquals(
        "Concept Funds Transfer has no bound table you can view among its first 100 table bindings",
        assertThrows(
                BadRequestException.class,
                () -> OntologyConceptSqlGenerator.generate(unbound, List.of()))
            .getMessage());
    assertEquals(
        "Hop 1 (part of) reaches concept Customer, which has no bound table you can view"
            + " among its first 100 table bindings",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        transfers,
                        List.of(
                            new Hop(
                                PART_OF,
                                null,
                                "part of",
                                new BoundConcept("Customer", List.of())))))
            .getMessage());
    assertEquals(
        "Hop 1 (part of): no foreign key or object-property binding joins "
            + TRANSFERS
            + " to a table bound to Customer",
        assertThrows(
                BadRequestException.class,
                () ->
                    OntologyConceptSqlGenerator.generate(
                        transfers,
                        List.of(
                            new Hop(
                                PART_OF,
                                null,
                                "part of",
                                concept("Customer", table(CUSTOMERS, "Postgres", "name"))))))
            .getMessage());
  }

  private static String sqlFor(final String table, final String serviceType) {
    return sqlFor(table, serviceType, "Amount USD", "order", "transfer_id");
  }

  private static String sqlFor(
      final String table, final String serviceType, final String... columns) {
    return OntologyConceptSqlGenerator.generate(
            concept("Funds Transfer", table(table, serviceType, columns)), List.of())
        .sql();
  }

  private static BoundTable payeeBoundTransfers() {
    return new BoundTable(
        TRANSFERS,
        "Postgres",
        List.of(List.of("transfer_id")),
        Map.of(RECEIVED_BY, List.of("payee_id")),
        List.of("transfer_id"),
        List.of(foreignKey(List.of("payer_id"), CUSTOMERS, "customer_id")));
  }

  private static BoundTable managerBoundEmployees() {
    return new BoundTable(
        EMPLOYEES,
        "Postgres",
        List.of(List.of("employee_id"), List.of("manager_id")),
        Map.of(MANAGED_BY, List.of("manager_id")),
        List.of(),
        List.of(foreignKey(List.of("manager_id"), EMPLOYEES, "employee_id")));
  }

  private static BoundTable partOfBoundCategories() {
    return new BoundTable(
        CATEGORIES,
        "Postgres",
        List.of(List.of("category_id"), List.of("parent_id")),
        Map.of(PART_OF, List.of("parent_id")),
        List.of("category_id"),
        List.of(
            foreignKey(
                List.of("parent_id", "parent_region"), CATEGORIES, "category_id", "region")));
  }

  private static BoundTable identifiedCustomers() {
    return new BoundTable(
        CUSTOMERS,
        "Postgres",
        List.of(List.of("customer_id")),
        Map.of(),
        List.of("customer_id"),
        List.of());
  }

  private static BoundConcept concept(final String label, final BoundTable table) {
    return new BoundConcept(label, List.of(table));
  }

  private static OntologyRowFilter filter(
      final String column, final OntologyRowFilterOperator operator, final Object value) {
    return new OntologyRowFilter()
        .withColumn(List.of(column))
        .withOperator(operator)
        .withValue(value);
  }

  /** The table with a row filter on a column of the given data type, parsed as a write parses it. */
  private static BoundTable filtered(
      final BoundTable table, final ColumnDataType type, final OntologyRowFilter filter) {
    final Column column = new Column().withName(filter.getColumn().getLast()).withDataType(type);
    return new BoundTable(
        table.fullyQualifiedName(),
        table.serviceType(),
        table.columns(),
        table.objectColumns(),
        table.identifier(),
        table.constraints(),
        () -> TypedValues.rowFilter(column, filter));
  }

  private static BoundTable table(
      final String fqn, final String serviceType, final String... columns) {
    return new BoundTable(
        fqn,
        serviceType,
        List.of(columns).stream().map(List::of).toList(),
        Map.of(),
        List.of(),
        List.of());
  }

  private static BoundTable withConstraints(
      final BoundTable table, final TableConstraint... constraints) {
    return new BoundTable(
        table.fullyQualifiedName(),
        table.serviceType(),
        table.columns(),
        table.objectColumns(),
        table.identifier(),
        List.of(constraints));
  }

  private static TableConstraint foreignKey(
      final List<String> columns, final String referredTable, final String... referred) {
    return new TableConstraint()
        .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
        .withColumns(columns)
        .withReferredColumns(
            List.of(referred).stream().map(column -> referredTable + "." + column).toList());
  }
}

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.openmetadata.service.jdbi3.OntologyTestDatabase.migrate;
import static org.openmetadata.service.jdbi3.OntologyTestDatabase.repositoryRoot;
import static org.openmetadata.service.jdbi3.OntologyTestDatabase.withDatabase;

import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.MigrationFile;

class OntologyConceptBindingDaoTest {
  private static final UUID TRANSFER = new UUID(0xa1, 0);
  private static final UUID CUSTOMER = new UUID(0xa2, 0);
  private static final UUID UNBOUND = new UUID(0xa3, 0);

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void firstTablesReadsTheEarliestTableRowsOfEveryConceptInOneStatement(
      final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_concept_binding");
          migrate(handle, dialect);
          bind(handle, TRANSFER, 1, "topic");
          bind(handle, TRANSFER, 4, "table");
          bind(handle, TRANSFER, 2, "table");
          bind(handle, TRANSFER, 3, "table");
          bind(handle, CUSTOMER, 9, "table");

          final var rows =
              handle
                  .attach(CollectionDAO.class)
                  .ontologyConceptBindingDAO()
                  .listFirstTablesForConcepts(
                      List.of(TRANSFER.toString(), CUSTOMER.toString(), UNBOUND.toString()), 2);

          assertEquals(
              List.of(
                  TRANSFER + "/" + asset(2), TRANSFER + "/" + asset(3), CUSTOMER + "/" + asset(9)),
              rows.stream().map(row -> row.conceptId() + "/" + row.assetId()).toList());
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void aRowKeepsItsRoleKeyFilterAndJoinAndARowWrittenBeforeThemReadsBackUnassigned(
      final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_concept_binding");
          migrate(handle, dialect);
          bind(handle, CUSTOMER, 1, "table");
          final var dao = handle.attach(CollectionDAO.class).ontologyConceptBindingDAO();
          dao.upsert(stored(CUSTOMER, 2, "identity", "[[\"tenant\"],[\"id\"]]"));
          dao.upsert(stored(CUSTOMER, 3, "contributing", "[[\"customer_id\"]]"));
          dao.upsert(stored(TRANSFER, 4, "contributing", "[[\"customer_id\"]]"));
          dao.upsert(stored(TRANSFER, 5, "identity", "[[\"id\"]]"));

          final var older = dao.find(CUSTOMER, asset(1));
          assertNull(older.role());
          assertNull(older.subjectKey());
          assertNull(older.rowFilter());
          assertEquals(List.of(), older.columns());

          final var identity = dao.find(CUSTOMER, asset(2));
          assertEquals(OntologyBindingRole.IDENTITY, identity.role());
          assertEquals(List.of(List.of("tenant"), List.of("id")), identity.subjectKey());
          assertEquals(List.of("status"), identity.rowFilter().getColumn());
          assertEquals(OntologyRowFilterOperator.IN, identity.rowFilter().getOperator());
          assertEquals(List.of("OPEN", 7, true), identity.rowFilter().getValue());
          final var join = identity.columns().getFirst().getJoin();
          assertEquals(asset(9), join.getTargetAssetId());
          assertEquals(OntologyJoinStatus.INFERRED, join.getStatus());
          assertEquals(List.of("customer_id"), join.getOn().getFirst().getChild());
          assertEquals(List.of("id"), join.getOn().getFirst().getParent());

          assertEquals(
              List.of(TRANSFER + "/" + asset(5), CUSTOMER + "/" + asset(2)),
              dao
                  .listIdentityRows(
                      List.of(CUSTOMER.toString(), TRANSFER.toString(), UNBOUND.toString()))
                  .stream()
                  .map(row -> row.conceptId() + "/" + row.assetId())
                  .toList());
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void rewritingARowReplacesItsRoleKeyAndFilterAndCanClearThem(final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_concept_binding");
          migrate(handle, dialect);
          final var dao = handle.attach(CollectionDAO.class).ontologyConceptBindingDAO();
          dao.upsert(stored(CUSTOMER, 2, "identity", "[[\"id\"]]"));

          dao.upsert(
              new StoredBinding(
                  CUSTOMER.toString(),
                  asset(2).toString(),
                  "table",
                  "hash2",
                  "[]",
                  null,
                  null,
                  null));

          final var cleared = dao.find(CUSTOMER, asset(2));
          assertNull(cleared.role());
          assertNull(cleared.subjectKey());
          assertNull(cleared.rowFilter());
          assertEquals(List.of(), cleared.columns());
          assertEquals(List.of(), dao.listIdentityRows(List.of(CUSTOMER.toString())));
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = ConnectionType.class,
      names = {"MYSQL", "POSTGRES"})
  void theMigrationAddsItsColumnsToATableThatHoldsRowsAndASecondRunChangesNothing(
      final ConnectionType dialect) {
    withDatabase(
        dialect,
        handle -> {
          handle.execute("DROP TABLE IF EXISTS ontology_concept_binding");
          createTableAsFirstShipped(handle, dialect);
          bind(handle, CUSTOMER, 1, "table");
          assertEquals(
              List.of("conceptid", "assetid", "assettype", "assetfqnhash", "columnbindings"),
              columnNames(handle, dialect));

          migrate(handle, dialect);
          final var dao = handle.attach(CollectionDAO.class).ontologyConceptBindingDAO();
          dao.upsert(stored(CUSTOMER, 2, "identity", "[[\"tenant\"],[\"id\"]]"));
          migrate(handle, dialect);

          assertEquals(
              List.of(
                  "conceptid",
                  "assetid",
                  "assettype",
                  "assetfqnhash",
                  "columnbindings",
                  "bindingrole",
                  "subjectkey",
                  "rowfilter"),
              columnNames(handle, dialect));
          final var older = dao.find(CUSTOMER, asset(1));
          assertNull(older.role());
          assertNull(older.subjectKey());
          assertNull(older.rowFilter());
          final var identity = dao.find(CUSTOMER, asset(2));
          assertEquals(OntologyBindingRole.IDENTITY, identity.role());
          assertEquals(List.of(List.of("tenant"), List.of("id")), identity.subjectKey());
          assertEquals(List.of("OPEN", 7, true), identity.rowFilter().getValue());
          assertEquals(asset(9), identity.columns().getFirst().getJoin().getTargetAssetId());
        });
  }

  /** The table as the 2.1.0 migration creates it, before 2.2.0 adds its three columns. */
  private static void createTableAsFirstShipped(final Handle handle, final ConnectionType dialect) {
    final var migration =
        repositoryRoot()
            .resolve("bootstrap/sql/migrations/native/2.1.0")
            .resolve(dialect == ConnectionType.MYSQL ? "mysql" : "postgres")
            .resolve("schemaChanges.sql");
    MigrationFile.parseSQLFile(migration.toFile(), dialect).stream()
        .filter(
            statement ->
                statement.contains("CREATE TABLE IF NOT EXISTS ontology_concept_binding ("))
        .forEach(handle::execute);
  }

  private static List<String> columnNames(final Handle handle, final ConnectionType dialect) {
    return handle
        .createQuery(
            "SELECT lower(column_name) FROM information_schema.columns"
                + " WHERE table_name = 'ontology_concept_binding' AND table_schema = "
                + (dialect == ConnectionType.MYSQL ? "DATABASE()" : "current_schema()")
                + " ORDER BY ordinal_position")
        .mapTo(String.class)
        .list();
  }

  /** A table row with one relation column joined to asset 9 and a list row filter. */
  private static StoredBinding stored(
      final UUID concept, final int asset, final String role, final String subjectKey) {
    return new StoredBinding(
        concept.toString(),
        asset(asset).toString(),
        "table",
        "hash" + asset,
        """
        [{"propertyId":"%s","columnPath":["customer_id"],"join":{"targetAssetId":"%s",\
        "status":"inferred","on":[{"child":["customer_id"],"parent":["id"]}]}}]\
        """
            .formatted(new UUID(0xb1, 0), asset(9)),
        role,
        subjectKey,
        "{\"column\":[\"status\"],\"operator\":\"in\",\"value\":[\"OPEN\",7,true]}");
  }

  private static void bind(
      final Handle handle, final UUID concept, final int asset, final String assetType) {
    handle.execute(
        "INSERT INTO ontology_concept_binding (conceptId, assetId, assetType, assetFqnHash, columnBindings) VALUES (?, ?, ?, ?, '[]')",
        concept.toString(),
        asset(asset).toString(),
        assetType,
        "hash" + asset);
  }

  private static UUID asset(final int index) {
    return new UUID(0, index);
  }
}

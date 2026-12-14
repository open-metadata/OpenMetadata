package org.openmetadata.it.alerts.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/** Every change event is stored with its size, so a read's byte budget needs no JSON. */
@ExtendWith(TestNamespaceExtension.class)
class ChangeEventBytesIT {

  @Test
  void aStoredChangeEventCarriesItsSize(TestNamespace ns) {
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    long before = newestOffset();
    Table table = TableTestFactory.createWithName(ns, schema.getFullyQualifiedName(), "sized");
    long bytes =
        Awaitility.await("the table's change event")
            .atMost(Duration.ofMinutes(1))
            .until(() -> bytesOfTheCreateOf(table, before), size -> size != null)
            .longValue();
    assertTrue(bytes > 100, "the size of an event that carries a table, was " + bytes);
  }

  private static long newestOffset() {
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT COALESCE(MAX(" + offsetColumn() + "), 0) FROM change_event")
                    .mapTo(Long.class)
                    .one());
  }

  // Only the events written since the test began, so a poll never scans the whole shared log.
  private static Long bytesOfTheCreateOf(Table table, long after) {
    String json = isMySql() ? "json" : "json::text";
    return TestSuiteBootstrap.getJdbi()
        .withHandle(
            handle ->
                handle
                    .createQuery(
                        "SELECT bytes FROM change_event WHERE "
                            + offsetColumn()
                            + " > :after AND entityType = 'table' "
                            + "AND eventType = 'entityCreated' AND "
                            + json
                            + " LIKE :id")
                    .bind("after", after)
                    .bind("id", "%" + table.getId() + "%")
                    .mapTo(Long.class)
                    .findFirst()
                    .orElse(null));
  }

  private static String offsetColumn() {
    return isMySql() ? "`offset`" : "\"offset\"";
  }

  private static boolean isMySql() {
    return TestSuiteBootstrap.getConnectionType() == ConnectionType.MYSQL;
  }
}

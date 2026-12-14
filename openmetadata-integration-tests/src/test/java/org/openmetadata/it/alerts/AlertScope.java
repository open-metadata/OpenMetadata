package org.openmetadata.it.alerts;

import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;

/**
 * A schema of the test's own, for an alert scoped to it: the server's runtime reads every table
 * event for the alert, and the alert lets through, sends and records only those of the tables in
 * this schema. The schema is created before the alert, and its own event is not a table event.
 */
public record AlertScope(DatabaseSchema schema) {

  public static AlertScope of(TestNamespace ns) {
    return new AlertScope(
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns)));
  }

  public String fqn() {
    return schema.getFullyQualifiedName();
  }

  /** A new table in the schema: one table event the scoped alert lets through. */
  public Table table(TestNamespace ns, String name) {
    return TableTestFactory.createWithName(ns, fqn(), name);
  }

  /** Describes the table again: one more event about it. */
  public static Table describe(Table table, String description) {
    return SdkClients.adminClient()
        .tables()
        .update(table.getId().toString(), table.withDescription(description));
  }
}

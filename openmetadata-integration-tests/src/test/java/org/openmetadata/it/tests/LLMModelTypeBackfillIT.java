package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.TestSuiteBootstrap;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.LLMModelTypeBackfill;

class LLMModelTypeBackfillIT {
  @Test
  void fillsMissingTypesOnceAndKeepsExplicitTypes() {
    TestSuiteBootstrap.getJdbi()
        .useHandle(handle -> verifyBackfill(handle, TestSuiteBootstrap.getConnectionType()));
  }

  static void verifyBackfill(final Handle handle, final ConnectionType database) {
    final boolean mysql = database == ConnectionType.MYSQL;
    handle.execute(
        "CREATE TEMPORARY TABLE llm_model_entity (id VARCHAR(36) PRIMARY KEY, json "
            + (mysql ? "JSON" : "JSONB")
            + ")");
    try {
      handle.execute(
          """
          INSERT INTO llm_model_entity (id, json) VALUES
          ('omitted', '{"baseModel":"legacy"}'), ('explicitNull', '{"modelType":null}'),
          ('typed', '{"modelType":"FineTuned"}')
          """);
      assertEquals(2, LLMModelTypeBackfill.migrate(handle, database));
      assertEquals(0, LLMModelTypeBackfill.migrate(handle, database));
      final String field = mysql ? "json ->> '$.modelType'" : "json ->> 'modelType'";
      assertEquals(
          List.of("BaseModel", "BaseModel", "FineTuned"),
          handle
              .createQuery("SELECT " + field + " FROM llm_model_entity ORDER BY id")
              .mapTo(String.class)
              .list());
    } finally {
      handle.execute(
          mysql ? "DROP TEMPORARY TABLE llm_model_entity" : "DROP TABLE pg_temp.llm_model_entity");
    }
  }
}

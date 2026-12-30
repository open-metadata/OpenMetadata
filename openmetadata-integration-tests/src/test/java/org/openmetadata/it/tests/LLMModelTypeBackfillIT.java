package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.LLMModelTypeBackfill;

/**
 * The 2.2.0 backfill fills a missing model type once. It rewrites every row of llm_model_entity
 * without one, so it runs on a scratch database holding the server's definition of that table.
 */
class LLMModelTypeBackfillIT {
  @Test
  void fillsMissingTypesOnceAndKeepsExplicitTypes() {
    ScratchDatabase.withDatabase(
        handle -> {
          ScratchTables.create(handle, "llm_model_entity");
          verifyBackfill(handle, ScratchDatabase.dialect());
        });
  }

  private static void verifyBackfill(final Handle handle, final ConnectionType database) {
    handle.execute(
        """
        INSERT INTO llm_model_entity (fqnHash, json) VALUES
        ('omitted', '{"id":"omitted","name":"omitted","updatedAt":0,"updatedBy":"admin","baseModel":"legacy"}'),
        ('explicitNull', '{"id":"explicitNull","name":"explicitNull","updatedAt":0,"updatedBy":"admin","modelType":null}'),
        ('typed', '{"id":"typed","name":"typed","updatedAt":0,"updatedBy":"admin","modelType":"FineTuned"}')
        """);
    assertEquals(2, LLMModelTypeBackfill.migrate(handle, database));
    assertEquals(0, LLMModelTypeBackfill.migrate(handle, database));
    final String field =
        database == ConnectionType.MYSQL ? "json ->> '$.modelType'" : "json ->> 'modelType'";
    assertEquals(
        List.of("BaseModel", "BaseModel", "FineTuned"),
        handle
            .createQuery("SELECT " + field + " FROM llm_model_entity ORDER BY id")
            .mapTo(String.class)
            .list());
  }
}

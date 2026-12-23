package org.openmetadata.service.migration.utils.v220;

import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.IdBatches;

/** Earlier create requests could omit the model type required by readers. */
public final class LLMModelTypeBackfill {
  public static final String STEP_NAME = "backfillLLMModelType";

  private LLMModelTypeBackfill() {}

  public static int migrate(final Handle handle, final ConnectionType database) {
    final String update =
        database == ConnectionType.MYSQL
            ? """
              UPDATE llm_model_entity SET json = JSON_SET(json, '$.modelType', 'BaseModel')
              WHERE id IN (<ids>) AND (JSON_EXTRACT(json, '$.modelType') IS NULL
                  OR JSON_TYPE(JSON_EXTRACT(json, '$.modelType')) = 'NULL')
              """
            : """
              UPDATE llm_model_entity SET json = jsonb_set(json, '{modelType}', '"BaseModel"')
              WHERE id IN (<ids>) AND json ->> 'modelType' IS NULL
              """;
    return IdBatches.fold(
        handle,
        "llm_model_entity",
        0,
        (total, ids) -> total + handle.createUpdate(update).bindList("ids", ids).execute());
  }
}

package org.openmetadata.service.governance.workflows.trigger;

import java.util.Set;
import org.openmetadata.service.Entity;

/**
 * The entity types whose change events can start an event-based workflow with the entity as its
 * related entity. A recognizer feedback event starts its workflows through its tag instead.
 */
public final class TriggerableEntityTypes {
  private static final Set<String> TYPES =
      Set.of(
          Entity.GLOSSARY_TERM,
          Entity.TABLE,
          Entity.DASHBOARD,
          Entity.PIPELINE,
          Entity.TOPIC,
          Entity.CONTAINER,
          Entity.DATABASE,
          Entity.DATABASE_SCHEMA,
          Entity.STORED_PROCEDURE,
          Entity.DASHBOARD_DATA_MODEL,
          Entity.CHART,
          Entity.MLMODEL,
          Entity.SEARCH_INDEX,
          Entity.API_ENDPOINT,
          Entity.API_COLLECTION,
          Entity.FILE,
          Entity.DIRECTORY,
          Entity.SPREADSHEET,
          Entity.WORKSHEET,
          Entity.DATABASE_SERVICE,
          Entity.DASHBOARD_SERVICE,
          Entity.MESSAGING_SERVICE,
          Entity.PIPELINE_SERVICE,
          Entity.MLMODEL_SERVICE,
          Entity.STORAGE_SERVICE,
          Entity.SEARCH_SERVICE,
          Entity.API_SERVICE,
          Entity.METADATA_SERVICE,
          Entity.DRIVE_SERVICE,
          Entity.LLM_SERVICE,
          Entity.MCP_SERVICE,
          Entity.SECURITY_SERVICE,
          Entity.DOMAIN,
          Entity.DATA_PRODUCT,
          Entity.GLOSSARY,
          Entity.CLASSIFICATION,
          Entity.TAG,
          Entity.POLICY,
          Entity.ROLE,
          Entity.TEAM,
          Entity.USER,
          Entity.BOT,
          Entity.APPLICATION,
          Entity.INGESTION_PIPELINE,
          Entity.TEST_SUITE,
          Entity.TEST_CASE,
          Entity.QUERY,
          Entity.METRIC,
          Entity.DATA_INSIGHT_CHART,
          Entity.DATA_CONTRACT,
          Entity.PAGE,
          Entity.AI_APPLICATION,
          Entity.LLM_MODEL,
          Entity.MCP_SERVER,
          Entity.PROMPT_TEMPLATE,
          Entity.AI_GOVERNANCE_POLICY,
          Entity.AI_GOVERNANCE_FRAMEWORK,
          Entity.AI_FRAMEWORK_CONTROL);

  private TriggerableEntityTypes() {}

  public static boolean contains(String entityType) {
    return TYPES.contains(entityType);
  }
}

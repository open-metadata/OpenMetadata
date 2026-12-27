-- Remove persisted Quartz jobs before the app so startup cannot load its retired class.
DELETE FROM QRTZ_SIMPLE_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE j.JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_CRON_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE j.JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_SIMPROP_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE j.JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_BLOB_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE j.JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_FIRED_TRIGGERS
WHERE (SCHED_NAME, JOB_NAME, JOB_GROUP) IN (
    SELECT SCHED_NAME, JOB_NAME, JOB_GROUP FROM QRTZ_JOB_DETAILS
    WHERE JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp')
  OR (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE j.JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_TRIGGERS
WHERE (SCHED_NAME, JOB_NAME, JOB_GROUP) IN (
    SELECT SCHED_NAME, JOB_NAME, JOB_GROUP FROM QRTZ_JOB_DETAILS
    WHERE JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_JOB_DETAILS
WHERE JOB_CLASS_NAME = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp';
DELETE FROM entity_relationship
WHERE fromId IN (
    SELECT id FROM installed_apps WHERE name = 'RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace WHERE name = 'RdfInferenceApp');
DELETE FROM entity_relationship
WHERE toId IN (
    SELECT id FROM installed_apps WHERE name = 'RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace WHERE name = 'RdfInferenceApp');
DELETE FROM installed_apps WHERE name = 'RdfInferenceApp';
DELETE FROM apps_marketplace WHERE name = 'RdfInferenceApp';

-- Data stewards may edit the property values of glossary terms. Append the rule to the seeded policy.
UPDATE policy_entity
SET json = jsonb_set(
    json::jsonb,
    '{rules}',
    (json->'rules') || jsonb_build_object(
        'name', 'DataStewardPolicy-EditPropertyValuesRule',
        'description', 'Allow stewards to set the values of properties a glossary term already has. Defining properties stays with CreateProperty, EditProperty and DeleteProperty.',
        'resources', jsonb_build_array('glossaryTerm'),
        'operations', jsonb_build_array('EditPropertyValues'),
        'effect', 'allow'
    )
)
WHERE json->>'name' = 'DataStewardPolicy'
  AND NOT (json->'rules') @> jsonb_build_array(jsonb_build_object('name', 'DataStewardPolicy-EditPropertyValuesRule'));

-- On startup the workflow repository redeploys the updated trigger. Edited definitions keep their scope.
UPDATE workflow_definition_entity
SET json = jsonb_set(jsonb_set(json, '{description}', to_jsonb('When a registry asset is submitted for review, route it to the Risk Council reviewers for approval, mirroring the Glossary Term approval process.'::text)),
                     '{trigger,config,entityTypes}',
                     '["aiApplication","llmModel","mcpServer","promptTemplate","aiSkill"]'::jsonb)
WHERE fqnHash = md5('AIAssetApprovalWorkflow')
  AND name = 'AIAssetApprovalWorkflow'
  AND deleted = FALSE
  AND COALESCE(json ->> 'suspended', 'false') = 'false'
  AND json ->> 'description' = 'When an AI asset (AI Application, LLM Model, or MCP Server) is submitted for review, route it to the Risk Council reviewers for approval, mirroring the Glossary Term approval process.'
  AND json ->> 'version' = '0.1'
  AND json ->> 'updatedBy' = 'admin'
  AND jsonb_array_length(json #> '{trigger,config,entityTypes}') = 3
  AND json #> '{trigger,config,entityTypes}' @> '["aiApplication","llmModel","mcpServer"]'::jsonb;

-- SSO provider calls no longer read the MCP connect and read timeouts, which are deprecated and go
-- in a later release (ADR:2026-12-16-sso-provider-calls-have-their-own-timeouts). Strip them from
-- the stored MCP setting, so it still loads once they go, and from its deployment snapshot, whose previousStored is written back
-- when the setting leaves ENV mode. A snapshot whose appliedJsonHash matched the stored value gets
-- the new value's hash, so servers still see the value as the reconciliation's.
UPDATE openmetadata_settings
SET json = json - 'connectTimeout' - 'readTimeout',
    deployment_snapshot = (
      CASE
        WHEN deployment_snapshot #>> '{meta,appliedJsonHash}' = md5(json::text)
        THEN jsonb_set(deployment_snapshot, '{meta,appliedJsonHash}',
             to_jsonb(md5((json - 'connectTimeout' - 'readTimeout')::text)))
        ELSE deployment_snapshot
      END)
      #- '{values,connectTimeout}' #- '{values,readTimeout}'
      #- '{meta,previousStored,connectTimeout}' #- '{meta,previousStored,readTimeout}'
WHERE configtype = 'mcpConfiguration'
  AND (jsonb_exists(json, 'connectTimeout') OR jsonb_exists(json, 'readTimeout')
       OR jsonb_exists(deployment_snapshot -> 'values', 'connectTimeout')
       OR jsonb_exists(deployment_snapshot -> 'values', 'readTimeout')
       OR jsonb_exists(deployment_snapshot #> '{meta,previousStored}', 'connectTimeout')
       OR jsonb_exists(deployment_snapshot #> '{meta,previousStored}', 'readTimeout'));

-- A page can be archived since 2.2.0. Pages stored before say nothing about it, which some
-- databases read as neither archived nor live, and lists would leave them out.
UPDATE knowledge_center
SET json = jsonb_set(json, '{deleted}', 'false'::jsonb)
WHERE json ->> 'deleted' IS NULL;

-- WorkflowEventConsumer is woken by every committed change event, so its poll is only a fallback
-- for a missed wake: 30s instead of 1s (ADR:2026-12-27-the-workflow-alert-wakes-on-insert). An
-- interval someone chose is left alone; the reconciler rewrites the trigger from the row.
UPDATE event_subscription_entity
SET json = jsonb_set(json, '{pollInterval}', '30'::jsonb)
WHERE name = 'WorkflowEventConsumer'
  AND (json->>'pollInterval')::int = 1;

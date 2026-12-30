-- Remove persisted Quartz jobs before the app so startup cannot load its retired class.
DELETE FROM QRTZ_SIMPLE_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE CAST(j.JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_CRON_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE CAST(j.JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_SIMPROP_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE CAST(j.JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_BLOB_TRIGGERS
WHERE (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE CAST(j.JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_FIRED_TRIGGERS
WHERE (SCHED_NAME, JOB_NAME, JOB_GROUP) IN (
    SELECT SCHED_NAME, JOB_NAME, JOB_GROUP FROM QRTZ_JOB_DETAILS
    WHERE CAST(JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp')
  OR (SCHED_NAME, TRIGGER_NAME, TRIGGER_GROUP) IN (
    SELECT t.SCHED_NAME, t.TRIGGER_NAME, t.TRIGGER_GROUP
    FROM QRTZ_TRIGGERS t
    JOIN QRTZ_JOB_DETAILS j USING (SCHED_NAME, JOB_NAME, JOB_GROUP)
    WHERE CAST(j.JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_TRIGGERS
WHERE (SCHED_NAME, JOB_NAME, JOB_GROUP) IN (
    SELECT SCHED_NAME, JOB_NAME, JOB_GROUP FROM QRTZ_JOB_DETAILS
    WHERE CAST(JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM QRTZ_JOB_DETAILS
WHERE CAST(JOB_CLASS_NAME AS BINARY) = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp';
DELETE er
FROM (
    SELECT id FROM installed_apps WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
) AS retired_apps
JOIN entity_relationship er ON er.fromId = retired_apps.id;
DELETE er
FROM (
    SELECT id FROM installed_apps WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
) AS retired_apps
JOIN entity_relationship er ON er.toId = retired_apps.id;
DELETE FROM installed_apps WHERE CAST(name AS BINARY) = 'RdfInferenceApp';
DELETE FROM apps_marketplace WHERE CAST(name AS BINARY) = 'RdfInferenceApp';

-- Data stewards may edit the property values of glossary terms. Append the rule to the seeded policy.
UPDATE policy_entity
SET json = JSON_ARRAY_APPEND(
    json,
    '$.rules',
    JSON_OBJECT(
        'name', 'DataStewardPolicy-EditPropertyValuesRule',
        'description', 'Allow stewards to set the values of properties a glossary term already has. Defining properties stays with CreateProperty, EditProperty and DeleteProperty.',
        'resources', JSON_ARRAY('glossaryTerm'),
        'operations', JSON_ARRAY('EditPropertyValues'),
        'effect', 'allow'
    )
)
WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.name')) = 'DataStewardPolicy'
  AND NOT JSON_CONTAINS(json, JSON_OBJECT('name', 'DataStewardPolicy-EditPropertyValuesRule'), '$.rules');

-- On startup the workflow repository redeploys the updated trigger. Edited definitions keep their scope.
UPDATE workflow_definition_entity
SET json = JSON_SET(json, '$.description', 'When a registry asset is submitted for review, route it to the Risk Council reviewers for approval, mirroring the Glossary Term approval process.',
                    '$.trigger.config.entityTypes',
                    JSON_ARRAY('aiApplication', 'llmModel', 'mcpServer', 'promptTemplate', 'aiSkill'))
WHERE fqnHash = MD5('AIAssetApprovalWorkflow')
  AND name = 'AIAssetApprovalWorkflow'
  AND deleted = FALSE
  AND COALESCE(json ->> '$.suspended', 'false') = 'false'
  AND json ->> '$.description' = 'When an AI asset (AI Application, LLM Model, or MCP Server) is submitted for review, route it to the Risk Council reviewers for approval, mirroring the Glossary Term approval process.'
  AND json ->> '$.version' = '0.1'
  AND json ->> '$.updatedBy' = 'admin'
  AND JSON_LENGTH(json, '$.trigger.config.entityTypes') = 3
  AND JSON_CONTAINS(json, JSON_ARRAY('aiApplication', 'llmModel', 'mcpServer'), '$.trigger.config.entityTypes');

-- SSO provider calls no longer read the MCP connect and read timeouts, which are deprecated and go
-- in a later release (ADR:2026-12-16-sso-provider-calls-have-their-own-timeouts). Strip them from
-- the stored MCP setting, so it still loads once they go, and from its deployment snapshot, whose previousStored is written back
-- when the setting leaves ENV mode. A snapshot whose appliedJsonHash matched the stored value gets
-- the new value's hash, so servers still see the value as the reconciliation's. MySQL applies SET
-- assignments in order, so the snapshot is computed from the value before json changes.
UPDATE openmetadata_settings
SET deployment_snapshot = JSON_REMOVE(
      CASE
        WHEN JSON_UNQUOTE(JSON_EXTRACT(deployment_snapshot, '$.meta.appliedJsonHash'))
             = SHA2(CAST(json AS CHAR), 256)
        THEN JSON_SET(deployment_snapshot, '$.meta.appliedJsonHash',
             SHA2(CAST(JSON_REMOVE(json, '$.connectTimeout', '$.readTimeout') AS CHAR), 256))
        ELSE deployment_snapshot
      END,
      '$.values.connectTimeout', '$.values.readTimeout',
      '$.meta.previousStored.connectTimeout', '$.meta.previousStored.readTimeout'),
    json = JSON_REMOVE(json, '$.connectTimeout', '$.readTimeout')
WHERE configType = 'mcpConfiguration'
  AND (JSON_CONTAINS_PATH(json, 'one', '$.connectTimeout', '$.readTimeout')
       OR JSON_CONTAINS_PATH(deployment_snapshot, 'one',
            '$.values.connectTimeout', '$.values.readTimeout',
            '$.meta.previousStored.connectTimeout', '$.meta.previousStored.readTimeout'));

-- A page can be archived since 2.2.0. Pages stored before say nothing about it, which MySQL reads as
-- neither archived nor live, and lists would leave them out.
UPDATE knowledge_center
SET json = JSON_SET(json, '$.deleted', FALSE)
WHERE JSON_EXTRACT(json, '$.deleted') IS NULL;

-- WorkflowEventConsumer is woken by every committed change event, so its poll is only a fallback
-- for a missed wake: 30s instead of 1s (ADR:2026-12-27-the-workflow-alert-wakes-on-insert). An
-- interval someone chose is left alone; the reconciler rewrites the trigger from the row.
UPDATE event_subscription_entity
SET json = JSON_SET(json, '$.pollInterval', 30)
WHERE name = 'WorkflowEventConsumer'
  AND CAST(JSON_EXTRACT(json, '$.pollInterval') AS UNSIGNED) = 1;

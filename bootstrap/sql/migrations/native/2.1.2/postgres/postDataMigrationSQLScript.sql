-- A PUT on a default policy or role used to store it without its system marks, which left it
-- deletable. Restore them on the defaults seeded with provider system and allowDelete false.
UPDATE policy_entity
SET json = jsonb_set(jsonb_set(json::jsonb, '{provider}', '"system"'::jsonb), '{allowDelete}', 'false'::jsonb)
WHERE name IN (
    'ApplicationBotImpersonationPolicy', 'ApplicationBotPolicy', 'AutoClassificationBotPolicy',
    'BotImpersonationPolicy', 'BotNonAdminImpersonationPolicy', 'DataConsumerPolicy',
    'DataStewardPolicy', 'DefaultBotPolicy', 'IngestionBotPolicy', 'LineageBotPolicy',
    'OntologyAuthorPolicy', 'OntologyReviewerPolicy', 'OrganizationPolicy', 'ProfilerBotPolicy',
    'QualityBotPolicy', 'ScimBotPolicy', 'TaskAuthorPolicy', 'TeamOnlyPolicy', 'UsageBotPolicy')
  AND (COALESCE(json ->> 'provider', '') <> 'system'
    OR COALESCE(json ->> 'allowDelete', '') <> 'false');

UPDATE role_entity
SET json = jsonb_set(jsonb_set(json::jsonb, '{provider}', '"system"'::jsonb), '{allowDelete}', 'false'::jsonb)
WHERE name IN (
    'ApplicationBotImpersonationRole', 'ApplicationBotRole', 'AutoClassificationBotRole',
    'BotImpersonationRole', 'BotNonAdminImpersonationRole', 'DataConsumer', 'DataQualityBotRole',
    'DataSteward', 'DefaultBotRole', 'GovernanceBotRole', 'IngestionBotRole', 'LineageBotRole',
    'OntologyAuthor', 'OntologyReviewer', 'ProfilerBotRole', 'QualityBotRole', 'ScimBotRole',
    'UsageBotRole')
  AND (COALESCE(json ->> 'provider', '') <> 'system'
    OR COALESCE(json ->> 'allowDelete', '') <> 'false');

-- OrganizationPolicy-NoOwner-Rule names the data asset types anyone may claim when they have no
-- owner. Applied only where the policy has one rule of that name and it is still the shipped one;
-- every other rule is left as stored. ADR:2026-12-02-only-data-assets-can-be-claimed-by-default
UPDATE policy_entity
SET json = jsonb_set(json, '{rules}', (
    SELECT jsonb_agg(
        CASE WHEN existing.rule->>'name' = 'OrganizationPolicy-NoOwner-Rule'
              AND existing.rule->>'effect' = 'allow'
              AND existing.rule->>'condition' = 'noOwner()'
              AND existing.rule->'operations' = '["EditOwners"]'::jsonb
              AND lower((existing.rule->'resources')::text) = '["all"]'
             THEN existing.rule || jsonb_build_object(
                 'resources', '["apiCollection", "apiEndpoint", "chart", "container", "dashboard", "dashboardDataModel", "database", "databaseSchema", "directory", "file", "llmModel", "mcpServer", "metric", "mlmodel", "pipeline", "query", "report", "searchIndex", "spreadsheet", "storedProcedure", "table", "topic", "worksheet"]'::jsonb,
                 'description', 'Allow anyone to set the owner of an unowned data asset discovered from a source system.')
             ELSE existing.rule END
        ORDER BY existing.position)
    FROM jsonb_array_elements(json->'rules') WITH ORDINALITY AS existing(rule, position)))
WHERE name = 'OrganizationPolicy'
  AND (SELECT count(*) = 1
              AND bool_and(r.rule->>'effect' = 'allow'
                       AND r.rule->>'condition' = 'noOwner()'
                       AND r.rule->'operations' = '["EditOwners"]'::jsonb
                       AND lower((r.rule->'resources')::text) = '["all"]')
       FROM jsonb_array_elements(
                CASE WHEN jsonb_typeof(json->'rules') = 'array' THEN json->'rules' END) AS r(rule)
       WHERE r.rule->>'name' = 'OrganizationPolicy-NoOwner-Rule');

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
-- A marketplace definition can register the retired implementation under a custom name.
DELETE FROM entity_relationship
WHERE fromId IN (
    SELECT id FROM installed_apps
    WHERE name = 'RdfInferenceApp'
       OR json->>'className' = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace
    WHERE name = 'RdfInferenceApp'
       OR json->>'className' = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM entity_relationship
WHERE toId IN (
    SELECT id FROM installed_apps
    WHERE name = 'RdfInferenceApp'
       OR json->>'className' = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace
    WHERE name = 'RdfInferenceApp'
       OR json->>'className' = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp');
DELETE FROM installed_apps
WHERE name = 'RdfInferenceApp'
   OR json->>'className' = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp';
DELETE FROM apps_marketplace
WHERE name = 'RdfInferenceApp'
   OR json->>'className' = 'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp';

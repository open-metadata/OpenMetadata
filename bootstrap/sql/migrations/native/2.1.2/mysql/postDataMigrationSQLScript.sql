-- A PUT on a default policy or role used to store it without its system marks, which left it
-- deletable. Restore them on the defaults seeded with provider system and allowDelete false.
UPDATE policy_entity
SET json = JSON_SET(json, '$.provider', 'system', '$.allowDelete', CAST('false' AS JSON))
WHERE name IN (
    'ApplicationBotImpersonationPolicy', 'ApplicationBotPolicy', 'AutoClassificationBotPolicy',
    'BotImpersonationPolicy', 'BotNonAdminImpersonationPolicy', 'DataConsumerPolicy',
    'DataStewardPolicy', 'DefaultBotPolicy', 'IngestionBotPolicy', 'LineageBotPolicy',
    'OntologyAuthorPolicy', 'OntologyReviewerPolicy', 'OrganizationPolicy', 'ProfilerBotPolicy',
    'QualityBotPolicy', 'ScimBotPolicy', 'TaskAuthorPolicy', 'TeamOnlyPolicy', 'UsageBotPolicy')
  AND (COALESCE(json ->> '$.provider', '') <> 'system'
    OR COALESCE(json ->> '$.allowDelete', '') <> 'false');

UPDATE role_entity
SET json = JSON_SET(json, '$.provider', 'system', '$.allowDelete', CAST('false' AS JSON))
WHERE name IN (
    'ApplicationBotImpersonationRole', 'ApplicationBotRole', 'AutoClassificationBotRole',
    'BotImpersonationRole', 'BotNonAdminImpersonationRole', 'DataConsumer', 'DataQualityBotRole',
    'DataSteward', 'DefaultBotRole', 'GovernanceBotRole', 'IngestionBotRole', 'LineageBotRole',
    'OntologyAuthor', 'OntologyReviewer', 'ProfilerBotRole', 'QualityBotRole', 'ScimBotRole',
    'UsageBotRole')
  AND (COALESCE(json ->> '$.provider', '') <> 'system'
    OR COALESCE(json ->> '$.allowDelete', '') <> 'false');

-- OrganizationPolicy-NoOwner-Rule names the data asset types anyone may claim when they have no
-- owner. Applied only where the policy has one rule of that name and it is still the shipped one;
-- every other rule is left as stored. ADR:2026-12-02-only-data-assets-can-be-claimed-by-default
UPDATE policy_entity
SET json = JSON_SET(
    json,
    REPLACE(JSON_UNQUOTE(JSON_SEARCH(json, 'one', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')), '.name', '.resources'),
    JSON_ARRAY('apiCollection', 'apiEndpoint', 'chart', 'container', 'dashboard', 'dashboardDataModel',
        'database', 'databaseSchema', 'directory', 'file', 'llmModel', 'mcpServer', 'metric', 'mlmodel',
        'pipeline', 'query', 'report', 'searchIndex', 'spreadsheet', 'storedProcedure', 'table', 'topic',
        'worksheet'),
    REPLACE(JSON_UNQUOTE(JSON_SEARCH(json, 'one', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')), '.name', '.description'),
    'Allow anyone to set the owner of an unowned data asset discovered from a source system.')
WHERE CAST(name AS BINARY) = 'OrganizationPolicy'
  AND JSON_LENGTH(JSON_SEARCH(json, 'all', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')) = 1
  AND JSON_EXTRACT(json, REPLACE(JSON_UNQUOTE(JSON_SEARCH(json, 'one', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')), '.name', '.effect')) = 'allow'
  AND JSON_EXTRACT(json, REPLACE(JSON_UNQUOTE(JSON_SEARCH(json, 'one', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')), '.name', '.condition')) = 'noOwner()'
  AND JSON_EXTRACT(json, REPLACE(JSON_UNQUOTE(JSON_SEARCH(json, 'one', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')), '.name', '.operations')) = JSON_ARRAY('EditOwners')
  AND LOWER(CAST(JSON_EXTRACT(json, REPLACE(JSON_UNQUOTE(JSON_SEARCH(json, 'one', 'OrganizationPolicy-NoOwner-Rule', NULL, '$.rules[*].name')), '.name', '.resources')) AS CHAR)) = '["all"]';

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
-- A marketplace definition can register the retired implementation under a custom name.
DELETE er
FROM (
    SELECT id FROM installed_apps
    WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
       OR CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.className')) AS BINARY) =
          'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace
    WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
       OR CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.className')) AS BINARY) =
          'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp'
) AS retired_apps
JOIN entity_relationship er ON er.fromId = retired_apps.id;
DELETE er
FROM (
    SELECT id FROM installed_apps
    WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
       OR CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.className')) AS BINARY) =
          'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp'
    UNION ALL SELECT id FROM apps_marketplace
    WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
       OR CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.className')) AS BINARY) =
          'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp'
) AS retired_apps
JOIN entity_relationship er ON er.toId = retired_apps.id;
DELETE FROM installed_apps
WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
   OR CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.className')) AS BINARY) =
      'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp';
DELETE FROM apps_marketplace
WHERE CAST(name AS BINARY) = 'RdfInferenceApp'
   OR CAST(JSON_UNQUOTE(JSON_EXTRACT(json, '$.className')) AS BINARY) =
      'org.openmetadata.service.apps.bundles.rdf.RdfInferenceApp';

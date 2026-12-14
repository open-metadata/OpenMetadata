-- BEGIN change event consumers (tests run this section alone: PostDataScript)
-- Change event consumers move onto the consumer runtime
-- (ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime). Each keeps its position under
-- its new key; a position the runtime already holds is never overwritten.

-- The audit log writer.
INSERT INTO change_event_consumers (id, extension, jsonSchema, json)
SELECT moved.id, moved.extension, moved.jsonSchema, moved.json
FROM (
  SELECT 'system.auditLog' AS id, 'eventSubscription.Offset' AS extension,
         'eventSubscriptionOffset' AS jsonSchema,
         JSON_OBJECT(
           'currentOffset', CAST(JSON_EXTRACT(old.json, '$.currentOffset') AS SIGNED),
           'startingOffset', CAST(JSON_EXTRACT(old.json, '$.currentOffset') AS SIGNED),
           'timestamp',
           COALESCE(CAST(JSON_EXTRACT(old.json, '$.timestamp') AS SIGNED), UNIX_TIMESTAMP() * 1000))
           AS json
  FROM change_event_consumers old
  WHERE old.id = 'AUDIT_LOG_CONSUMER' AND old.extension = 'offset'
) AS moved
ON DUPLICATE KEY UPDATE jsonSchema = change_event_consumers.jsonSchema;
DELETE FROM change_event_consumers WHERE id = 'AUDIT_LOG_CONSUMER' AND extension = 'offset';

-- The governance workflow dispatcher takes the workflow trigger alert's position. The alert, its
-- ledger rows and the records of what it delivered go: the dispatcher starts workflow runs now.
INSERT INTO change_event_consumers (id, extension, jsonSchema, json)
SELECT moved.id, moved.extension, moved.jsonSchema, moved.json
FROM (
  SELECT 'system.governanceWorkflows' AS id, 'eventSubscription.Offset' AS extension,
         'eventSubscriptionOffset' AS jsonSchema, c.json AS json
  FROM change_event_consumers c
  JOIN event_subscription_entity e ON c.id = e.id
  WHERE e.name = 'WorkflowEventConsumer' AND c.extension = 'eventSubscription.Offset'
) AS moved
ON DUPLICATE KEY UPDATE jsonSchema = change_event_consumers.jsonSchema;
DELETE FROM change_event_consumers
WHERE id IN (SELECT id FROM event_subscription_entity WHERE name = 'WorkflowEventConsumer');
DELETE FROM consumers_dlq
WHERE id IN (SELECT id FROM event_subscription_entity WHERE name = 'WorkflowEventConsumer');
DELETE FROM successful_sent_change_events
WHERE event_subscription_id IN
  (SELECT id FROM event_subscription_entity WHERE name = 'WorkflowEventConsumer');
DELETE FROM event_subscription_entity WHERE name = 'WorkflowEventConsumer';

-- The alert scheduler is gone: the consumer runtime drives every alert. Its Quartz rows go, children
-- before the triggers and jobs they reference. Rows of the application scheduler stay.
DELETE FROM QRTZ_FIRED_TRIGGERS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_SIMPLE_TRIGGERS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_CRON_TRIGGERS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_SIMPROP_TRIGGERS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_BLOB_TRIGGERS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_PAUSED_TRIGGER_GRPS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_TRIGGERS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_JOB_DETAILS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_CALENDARS WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_SCHEDULER_STATE WHERE SCHED_NAME = 'OMEventSubScheduler';
DELETE FROM QRTZ_LOCKS WHERE SCHED_NAME = 'OMEventSubScheduler';

-- The alert scheduler kept an alert's wait at a gap in the offsets in a row of its own; the runtime
-- keeps that wait in memory, so the rows are no longer read.
DELETE FROM change_event_consumers WHERE extension = 'eventSubscription.gap';

-- END change event consumers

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

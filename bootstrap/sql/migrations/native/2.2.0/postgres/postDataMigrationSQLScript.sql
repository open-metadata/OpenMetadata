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

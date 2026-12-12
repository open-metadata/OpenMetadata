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

-- Offer Table Diff on Vertica.
-- tableDiff.json gained Vertica, but test definitions are seed data and
-- initializeEntity() skips a row that already exists, so an upgraded deployment
-- keeps its previous list. An empty list already means "every service", so leave
-- it alone rather than narrowing it to one.
UPDATE test_definition
SET json = JSON_ARRAY_APPEND(json, '$.supportedServices', 'Vertica')
WHERE name = 'tableDiff'
  AND JSON_TYPE(JSON_EXTRACT(json, '$.supportedServices')) = 'ARRAY'
  AND JSON_LENGTH(JSON_EXTRACT(json, '$.supportedServices')) > 0
  AND NOT JSON_CONTAINS(JSON_EXTRACT(json, '$.supportedServices'), JSON_QUOTE('Vertica'));

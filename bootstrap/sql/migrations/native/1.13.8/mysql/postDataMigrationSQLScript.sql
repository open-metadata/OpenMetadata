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

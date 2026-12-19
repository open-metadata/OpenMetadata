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

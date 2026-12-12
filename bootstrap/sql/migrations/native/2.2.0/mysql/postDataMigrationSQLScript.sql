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

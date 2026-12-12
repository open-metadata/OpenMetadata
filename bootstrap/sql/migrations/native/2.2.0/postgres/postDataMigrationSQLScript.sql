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

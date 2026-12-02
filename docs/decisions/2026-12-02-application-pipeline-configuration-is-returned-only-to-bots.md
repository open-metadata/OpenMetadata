# An application pipeline's app configuration is returned only to bots

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IngestionPipelineSecretsTest`, `McpResponseUtilsTest#readsLeaveOutApplicationPipelineConfig`,
  `IngestionPipelineResourceIT#test_applicationConfigIsReturnedOnlyToBots`,
  `IngestionPipelineResourceIT#test_writeResponsesLeaveOutApplicationConfig`,
  `IngestionPipelineResourceIT#test_putOfAnApplicationPipelineReadWithoutItsConfigKeepsIt`
- **Related:** ADR:2026-10-26-service-connection-visibility-follows-edit-permission,
  ADR:2026-10-20-mcp-responses-mask-stored-credentials

## Context

An application pipeline (`pipelineType: application`) carries the app's configuration in
`sourceConfig.config.appConfig` and `sourceConfig.config.appPrivateConfig`, free-form maps whose
shape each app defines. They are the app's own runtime configuration: the app that runs the
pipeline reads them with its bot, and people read and edit an app's configuration on the App entity
(`/v1/apps`), not on its pipeline.

## Decision

- Every response that returns an application pipeline entity leaves out its `appConfig` and
  `appPrivateConfig` unless the caller is a bot: get by id and by name, list, versions, a single
  version, create, update, patch, follow and unfollow, delete (by id, by name and forced),
  restore, the pipeline status writes, and the service progress stream.
  `IngestionPipelineSecrets.decryptOrNullify` applies it to every response it prepares (versions
  included, through the resource's snapshot redaction), and `IngestionPipelineSecrets.forCaller`
  to the responses that return the pipeline as stored.
- Change events leave out both maps whoever made the change, a bot included: the request filter
  records a copy without them (`ChangeEventHandler`), and so do asynchronous and bulk writes
  (`IngestionPipelineRepository.forChangeEvent`).
- MCP responses leave out both maps for every caller, as they mask the rest of the source config.
- Deploy, run and the other paths that hand the pipeline to the pipeline service client keep both
  maps.
- A PUT of an application pipeline that leaves out `appConfig` or `appPrivateConfig` keeps the
  stored value, so a pipeline read without them and sent back unchanged keeps its app's
  configuration. A PUT that carries either one replaces it. A PATCH applies to the stored
  pipeline, so it keeps both maps unless it replaces them.
- Responses for typed source config are unchanged.

## Consequences

- Clients read an app's configuration from the App entity. A client that reads it from the
  pipeline must do so with a bot token.
- A PUT cannot clear `appConfig` or `appPrivateConfig` by leaving it out. Apps update their
  pipeline through the repository, not through REST, so this does not limit them.
- A run's status (`pipelineStatus.config`) is written by the runner; this record does not cover it.

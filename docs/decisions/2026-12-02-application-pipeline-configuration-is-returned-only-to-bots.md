# An application pipeline's app configuration is returned only to bots

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial); v2 2026-12-21 (no copy or move out of the source
  config by anyone but a bot)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IngestionPipelineSecretsTest`, `McpResponseUtilsTest#readsLeaveOutApplicationPipelineConfig`,
  `IngestionPipelineResourceIT#test_applicationConfigIsReturnedOnlyToBots`,
  `IngestionPipelineResourceIT#test_writeResponsesLeaveOutApplicationConfig`,
  `IngestionPipelineResourceIT#test_putOfAnApplicationPipelineReadWithoutItsConfigKeepsIt`,
  `IngestionPipelineResourceIT#test_applicationConfigIsAcceptedOnlyFromBots`,
  `IngestionPipelineResourceIT#test_applicationConfigCannotBeCopiedOutOfTheSourceConfig`,
  `ApplicationWorkflowConfigTest`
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
- Only a bot sets `appConfig` or `appPrivateConfig` through REST. A create, PUT or PATCH from
  any other caller, an administrator included, that adds, changes or removes either map of an
  application pipeline is refused with 400
  (`IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots`). This covers a change of `pipelineType` to or from `application` that would carry a map over,
  and an edit of one value inside a map. An empty map counts as left out.
- A PATCH of an application pipeline from any caller but a bot, an administrator included, cannot
  copy or move a value out of `sourceConfig` (a `copy` or `move` whose `from` is in it): refused
  with 400, since the value would be returned in the field it lands in. Other pipelines keep the
  rule they had: only callers who are neither administrators nor bots are refused.
- A PUT of an application pipeline that leaves out `appConfig` or `appPrivateConfig` keeps the
  stored value, so a pipeline read without them and sent back unchanged keeps its app's
  configuration. A PATCH applies to the stored pipeline, so one that does not touch the maps keeps
  them. A bot's PUT that carries either map replaces it.
- What a runner receives for an application carries `appConfig` and `appPrivateConfig` with every
  Fernet-encrypted value decrypted, as the runner holds no key: `ApplicationWorkflowConfig`
  decrypts a copy when it builds the app's workflow config, which `K8sPipelineClient` uses. The
  stored pipeline keeps its encrypted values. A server with no Fernet key hands the values on as
  stored.
- Responses for typed source config are unchanged.

## Consequences

- Clients read and edit an app's configuration on the App entity. A client that reads or sets it
  on the pipeline must do so with a bot token.
- A PUT cannot clear `appConfig` or `appPrivateConfig` by leaving it out. Apps update their
  pipeline through the repository, not through REST, so neither rule limits them.
- A test or script that creates an application pipeline with an app configuration through REST
  uses a bot token.
- An app may store values of its configuration Fernet-encrypted in its pipeline and still run on
  `K8sPipelineClient`.
- A run's status (`pipelineStatus.config`) is written by the runner; this record does not cover it.

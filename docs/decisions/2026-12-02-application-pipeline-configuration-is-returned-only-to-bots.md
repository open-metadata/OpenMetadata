# An application pipeline's app configuration is returned only to bots

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial); v2 2026-12-21 (no copy or move out of the source
  config by anyone but a bot); v3 2026-12-21 (one caller view in `IngestionPipelineSecrets`, and
  the patch check in the repository for every caller, bots included)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `IngestionPipelineSecretsTest`, `McpResponseUtilsTest#readsLeaveOutApplicationPipelineConfig`,
  `ChangeEventCopyTest#anApplicationPipelineIsRecordedTheSameWayOnEveryPath`,
  `IngestionPipelineResourceIT#test_everyPipelineResponseShowsSecretsByCaller`,
  `IngestionPipelineResourceIT#test_aPatchCannotReadASourceConfigSecret`,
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
- One method decides what a caller is shown: `IngestionPipelineSecrets.view`. A bot gets the
  pipeline decrypted, maps included; anyone else gets its secrets masked and both maps left out.
  The resource applies it through the `EntityResource` hooks to every response above, versions
  included, so delete, restore and the status writes return the same view as a get. Whether the
  caller is a bot is decided in that class alone.
- Change events leave out both maps whoever made the change, a bot included, and keep the typed
  secrets as stored, encrypted: every write path records the copy
  `EntityRepository#changeEventCopy` returns, which for a pipeline is
  `IngestionPipelineSecrets.asPerson` (`ChangeEventHandler` for the request filter, and the
  asynchronous and bulk writes).
- MCP responses leave out both maps for every caller (`IngestionPipelineSecrets.asPerson`), as
  they mask the rest of the source config.
- Deploy, run and the other paths that hand the pipeline to the pipeline service client keep both
  maps.
- Only a bot sets `appConfig` or `appPrivateConfig` through REST. A create, PUT or PATCH from
  any other caller, an administrator included, that adds, changes or removes either map of an
  application pipeline is refused with 400
  (`IngestionPipelineSecrets.acceptApplicationConfigOnlyFromBots`). This covers a change of `pipelineType` to or from `application` that would carry a map over,
  and an edit of one value inside a map. An empty map counts as left out.
- A PATCH of any pipeline that copies, moves or tests a value a person is not shown (a typed
  secret of the source config, or any value of either map) is refused with 400 for every caller,
  a bot and an administrator included, with one message. `IngestionPipelineRepository.validatePatch`
  asks `IngestionPipelineSecrets.readsSecret`, which applies the patch to the stored pipeline and to
  a copy with every such value masked in place: the two must both succeed or both fail, and give
  results a person is shown the same way. A patch that edits a hidden value at its own path, or
  copies a value people are shown, goes through. The rule sits in the repository so that every
  write path checks it; a bot reads and writes the maps whole and needs no copy of one value into
  another field.
- A PUT of an application pipeline that leaves out `appConfig` or `appPrivateConfig` keeps the
  stored value, so a pipeline read without them and sent back unchanged keeps its app's
  configuration (`IngestionPipelineSecrets.restore`, which also puts back each secret sent back
  masked). A PATCH applies to the stored pipeline, so one that does not touch the maps keeps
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
- A JSON Patch `test` of a secret, or a `copy` or `move` of one into another field, fails with
  400 for every caller. A bot that wants a value of the source config reads the pipeline, which it
  is shown decrypted.
- An app may store values of its configuration Fernet-encrypted in its pipeline and still run on
  `K8sPipelineClient`.
- A run's status (`pipelineStatus.config`) is written by the runner; this record does not cover it.

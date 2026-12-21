# MCP responses mask stored credentials for every caller, and patch_entity does not reach a service's connection

- **Status:** Accepted
- **Revisions:** v1 2026-10-20 (initial) · v2 2026-12-01 (service connection visibility) · v3 2026-12-02 (application pipeline configuration) · v4 2026-12-15 (stored values on types with no masker)
- **Deciders:** Vishnu Jain
- **Guard:** `McpResponseUtilsTest`, `PatchEntityToolTest#execute_rejectsPatchesThatReachAServiceConnection`
- **Related:** #34566

## Context

MCP tools read entities by a runtime entity type with `fields="*"`, so they skip the masking each
REST resource applies (`ServiceEntityResource`, `IngestionPipelineSecrets`, `UserResource`,
`WorkflowResource`), and `get_entity` returned stored values that REST masks. REST itself hands a
bot caller the decrypted values.

## Decision

- Every MCP entity response and change event goes through `McpResponseUtils.maskSecrets`. It masks
  with `PasswordEntityMasker` for every caller, bots included: a service's connection config, an
  ingestion pipeline's source config, an automations workflow's request, an alert's webhook
  credentials and a workflow definition's sink credentials. A user's `authenticationMechanism` is
  dropped.
- Masking runs on the stored value without decrypting it first, and on a copy of the entity.
- `get_entity` hides a user's email from callers without PII access, as `UserResource` does.
- `patch_entity` refuses an operation whose `path` or `from` is a service's `/connection`,
  anything under it, or the document root.

## Consequences

- An agent still reads a service's host, account and username; the password fields come back masked.
- An agent cannot change a service's connection through MCP, nor read the stored config back
  through `copy`, `move` or `test`; connection changes go through the service's REST API. This is
  stricter than REST PATCH on purpose.
- A new entity type that stores credentials needs its own branch in `maskSecrets`.


## Amendment — 2026-12-01: service connection visibility

MCP entity details return a service's `connection` only to callers with `EDIT_ALL` on the service,
using the permission check shared with REST. Other callers read the service without its connection.
A permitted connection still has its password fields masked, including for bots, as required above.
See ADR:2026-10-26-service-connection-visibility-follows-edit-permission.

## Amendment 2026-12-02: application pipeline configuration

An application pipeline's `appConfig` and `appPrivateConfig` are left out of MCP responses for every
caller, bots included, after its source config is masked. See
ADR:2026-12-02-application-pipeline-configuration-is-returned-only-to-bots.

## Amendment (2026-12-15): stored values on types with no masker

An entity type MCP has no masker for, such as a context plugin that a distribution adds, was
returned as stored, so a plugin's token reached an MCP caller as its encrypted value. Such a type
now has every value in a stored-secret form, encrypted (`fernet:`) or a secrets manager reference
(`secret:`), served as the mask, wherever it sits in the entity. Plaintext values on those types are
not covered: they need a masker of their own, as the types listed in the decision have.

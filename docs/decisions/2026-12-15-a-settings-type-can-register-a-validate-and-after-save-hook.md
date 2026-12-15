# A settings type can register a validate and an after-save hook

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Shreyansh Verma
- **Guard:** `SystemResourceIT.settingsHookRefusalStoresNothingOnPutAndPatch`, `SystemResourceIT.settingsHookRefusalStoresNothingOnGlossaryTermRelationPatch`, `SettingsHooksTest.afterSaveFailureIsLoggedWithTheTypeAndDoesNotPropagate`
- **Related:** open-metadata/openmetadata-collate#9386, ADR:2026-12-10-a-context-health-fix-is-a-metadata-update-task-on-the-custom-workflow

## Context

Collate stores its Context Health settings through `/v1/system/settings` (config type
`contextHealthSettings`). Their schema can only say what each field is. Some checks need Collate
code: signal codes and surfaces are Collate enums, and a schedule must be a valid cron. A change
must also act at once: a new schedule reschedules the clustered analysis job. OpenMetadata's
settings endpoints are the only write path, so the checks and the follow-up step have to run there.

## Decision

- `SettingsHooks` is a registry of one `SettingsHook` per `SettingsType`. A later registration
  replaces an earlier one. Only Collate registers a hook today.
- `validate` runs before the value is stored, on `PUT /v1/system/settings` and
  `PATCH /v1/system/settings/{name}`. A `BadRequestException` refuses the write with a 400, and
  nothing is stored.
- `afterSave` runs after the value is stored and the settings cache is invalidated. A failure is
  logged with the settings type and never undoes the save.
- Settings written by the server itself (startup defaults, search settings, MCP settings) do not
  run hooks.

## Consequences

- A type without a hook behaves as before.
- `afterSave` runs only on the pod that served the request. A hook whose effect must reach every
  pod has to act through shared state, as Collate's hook does through the clustered Quartz store.

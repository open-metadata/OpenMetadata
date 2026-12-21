# An app's configuration secrets are returned masked to people

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial); v2 2026-12-21 (a typed secret counts as entered, judged
  on the configuration as sent; masks are restored before the pre-save check; no copy or move out
  of the configuration); v3 2026-12-21 (one caller view through the `EntityResource` hooks; the
  patch check in the repository for every caller, bots included; an app that cannot be built is
  shown with every string masked)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `AppConfigurationSecretsTest`, `AppResourceSnapshotRedactionTest`,
  `ChangeEventCopyTest#anAppIsRecordedTheSameWayOnEveryPath`,
  `McpResponseUtilsTest#readsMaskApplicationConfigurationSecrets`,
  `AppsResourceIT#test_patchCannotCopyAValueOutOfTheAppConfiguration`, `AppConfigurationSecretsIT`,
  `AppConfigurationSaveCheckIT`
- **Related:** ADR:2026-10-26-service-connection-visibility-follows-edit-permission,
  ADR:2026-10-24-a-masked-connection-secret-is-kept-only-while-the-endpoint-is-unchanged,
  ADR:2026-12-02-application-pipeline-configuration-is-returned-only-to-bots

## Context

An app keeps the secrets of its configuration (`appConfiguration`) Fernet-encrypted by overriding
`AbstractNativeApplication#encryptConfiguration`, and reads them back with
`decryptConfiguration`. The App entity is read through `/v1/apps` by people, through the app's
settings page, and by the app's bot.

## Decision

- A **secret** of an app's configuration is a value the app keeps encrypted: one that
  `encryptConfiguration` returns as a Fernet token, or one already stored as a Fernet token.
  `AppConfigurationSecrets` finds them on an app instance that is constructed but not initialized,
  so `encryptConfiguration` must not depend on `init`. An app that cannot be constructed, or whose
  `encryptConfiguration` throws, is shown with every string of its configuration masked, so a
  value it would keep encrypted is never returned as stored.
- **Bots** read the App as before: decrypted on get by id and by name, as stored elsewhere.
- **People** read every secret as the mask (`*********`) in every App response: get by id and by
  name, list, versions, a single version, create, update, patch, delete and restore. `AppResource`
  applies `AppConfigurationSecrets.view` through the `EntityResource` hooks
  (`retainViewableValues`, `viewableValues`, `snapshotRedaction`), so every response takes the
  same view; a stored version that cannot be read is returned without its body (`{}`). A read of
  one app (`viewOne`) also gives a bot the configuration decrypted, as the app runs with it, and
  anyone else whether the server enables the app. MCP responses and the entity a change event
  records go through `AppConfigurationSecrets.asPerson` for every caller.
- **A write that sends the mask back** keeps the value stored at the same place (create, PUT and
  PATCH). A mask with no stored value under the same key is refused with 400, never stored. The
  PUT restores the masks with an explicit `AppConfigurationSecrets.restore` before the pre-save
  check and the schedule install, which run in the resource ahead of the update; the repository
  hook that restores them would run too late.
- **A caller who cannot read stored secrets** (neither an admin nor a bot) must enter the secrets
  again with any other change to the configuration: a PUT or PATCH that changes the configuration
  while keeping a stored secret is refused with 400. No field is exempt, since an app's
  configuration has no fields known not to redirect a secret. A secret is kept when it arrives as
  the mask, as the stored value or as any encrypted value; a value typed in is entered again, even
  when it is the stored secret, as in ADR:2026-10-24-a-masked-connection-secret-is-kept-only-while-the-endpoint-is-unchanged.
  This is judged on the configuration as the caller sent it, before any mask is restored: for a
  PATCH, the caller's masked read with the patch applied. So a secret stored before the app
  encrypted it, which people also read masked, is entered again when its text is typed.
- **The pre-save check** (`validateConfigForSave`) receives the configuration with every mask
  restored to the stored secret, for PUT and PATCH alike, so it never checks a mask.
- **A PATCH cannot copy, move or test a secret** of the configuration, for every caller, bots
  included. `AppRepository#validatePatch` applies the patch to the stored app and to a copy with
  its secrets masked; when the two results differ as a person is shown them, it is refused with
  400 ("A patch cannot copy, move or test a secret of the app configuration."). An edit of any
  other value, or of a secret at its own path, is accepted.

## Consequences

- The app settings form shows secrets masked and saves only the fields a person changed, so an
  untouched secret keeps its stored value.
- A person who is neither an admin nor a bot enters every secret of the configuration again to
  change any other field of it, also to clear one secret or add a new one while others stay
  masked. Changing only secrets, or only the schedule, needs nothing else.
- A mask sent where no secret is stored is refused for everyone, bots included; before, it was
  stored as the literal text.
- An app that stores a secret without encrypting it returns it as stored; encrypting it in
  `encryptConfiguration` is what makes it a secret here.
- A change event's change description records the configuration as stored, with its secrets
  encrypted.
- A bot's JSON Patch that copies, moves or tests a secret now fails with 400, like anyone else's.
- An app whose class cannot be loaded shows people no value of its configuration in clear text
  until it can be loaded again.
- A server with no Fernet key stores values as they are, so nothing is masked on it.

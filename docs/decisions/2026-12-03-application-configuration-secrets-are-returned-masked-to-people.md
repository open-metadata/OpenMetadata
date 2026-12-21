# An app's configuration secrets are returned masked to people

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial); v2 2026-12-21 (a typed secret counts as entered, judged
  on the configuration as sent; masks are restored before the pre-save check; no copy or move out
  of the configuration)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `AppConfigurationSecretsTest`, `McpResponseUtilsTest#readsMaskApplicationConfigurationSecrets`,
  `AppsResourceIT#test_patchCannotCopyAValueOutOfTheAppConfiguration`, `AppConfigurationSecretsIT`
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
  so `encryptConfiguration` must not depend on `init`.
- **Bots** read the App as before: decrypted on get by id and by name, as stored elsewhere.
- **People** read every secret as the mask (`*********`) in every App response: get by id and by
  name, list, versions, a single version, create, update, patch, delete and restore. MCP
  responses and the entity a change event records mask them for every caller.
- **A write that sends the mask back** keeps the value stored at the same place (create, PUT and
  PATCH). A mask with no stored value under the same key is refused with 400, never stored.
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
- **A PATCH from anyone but a bot** cannot copy or move a value out of `appConfiguration`
  (a `copy` or `move` whose `from` is in it): refused with 400, since a secret placed in another
  field would be returned as stored.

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
- A server with no Fernet key stores values as they are, so nothing is masked on it.

# The SSO form saves only what the admin changed, never the defaults it displays

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** @Rohit0301
- **Guard:** `SSOConfigurationForm.test.tsx` › "saving only what the admin changed"; `SSOUtils.test.ts` › "saving only the fields the admin edited"
- **Related:** [#38496](https://github.com/open-metadata/OpenMetadata/issues/38496), [#40852](https://github.com/open-metadata/OpenMetadata/pull/40852)

## Context

RJSF fills every schema default into the SSO form's data so the form can display it (`useNonce`,
`responseType`, the SAML security flags, empty lists, …), and the save clean-up fills a few more.
Saving an existing configuration sent all of them as PATCH additions. In AUTO and DB modes the
server fills a field from `openmetadata.yaml` or the environment only while the stored configuration
lacks it (`SettingsMerge.reconcileFirstTime`, `MergeContext.storedLacks`): a stored value counts as
the admin's choice. A default the admin never touched therefore blocked the operator's later value
and was reported as drift.

## Decision

A save of an existing security configuration drops a value from what it stores when the stored
configuration lacks it, the admin edited neither it nor anything inside it, and it equals the default
the form displays there. The displayed defaults are the schema defaults plus the authorizer
fallbacks the clean-up fills (`AUTHORIZER_FALLBACKS`). A new object keeps only what survives inside
it.

So every edit goes out, including a field set back to its default; replacements and removals of
stored values (edits and intended clean-ups) always go out; and a clean-up repair that writes a real
value, such as the SAML ACS URL moved out of the browser callback, goes out. Edits are recorded from
the form's changes with both sides normalized by `getDefaultFormState`, so RJSF filling in defaults
is never an edit; an edit made while a save is in flight is kept for the next save. A new
configuration is still sent whole (PUT).

## Consequences

The deployment configuration keeps control of every field the admin has not set. A field the server
needs a value for and the schema gives no default must get its value from an edit or a clean-up
repair, not from the form's display. Defaults stored by saves before this change stay stored; the
server's `firstSightDefault` list covers some of them. Revisit if the server stops treating a stored
value as the admin's choice.

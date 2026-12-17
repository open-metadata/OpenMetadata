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

A save of an existing security configuration sends:

- every replacement and removal — they come only from an edit or an intended clean-up (dropping
  another provider's fields, the SAML callback repair);
- an addition only when the admin edited that field (or a field inside it, or the new object that
  holds it), or when its value is not the default the form displays there, which is what a clean-up
  repair writes (the SAML ACS URL moved out of the browser callback).

An edited field is saved even when the admin sets it back to its default. Edits are recorded from the
form's changes with both sides normalized by `getDefaultFormState`, so RJSF filling in defaults is
never an edit. A new configuration is still sent whole (PUT).

## Consequences

The deployment configuration keeps control of every field the admin has not set. A field the server
needs a value for and the schema gives no default must get its value from an edit or a clean-up
repair, not from the form's display. Defaults stored by saves before this change stay stored; the
server's `firstSightDefault` list covers some of them. Revisit if the server stops treating a stored
value as the admin's choice.

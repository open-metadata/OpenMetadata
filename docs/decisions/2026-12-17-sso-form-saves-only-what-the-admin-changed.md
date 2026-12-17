# A security configuration save stores only what the admin changed, never the defaults

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial); v2 2026-12-17 (the server stores changes only; the form trims only the authorizer fallback)
- **Deciders:** @Rohit0301
- **Guard:** `StoredSettingChangesTest`; `ConfigSourceIT` › `aSecuritySaveStoresOnlyWhatItChanges`, `aSecurityFieldSetToItsDefaultIsStored`; `SSOConfigurationForm.test.tsx` › "saving only what the admin changed"; `SSOUtils.test.ts` › "saving only the fields the admin edited"
- **Related:** [#38496](https://github.com/open-metadata/OpenMetadata/issues/38496), [#40852](https://github.com/open-metadata/OpenMetadata/pull/40852)

## Context

In AUTO and DB modes the server fills a field from `openmetadata.yaml` or the environment only while
the stored configuration lacks it (`SettingsMerge.reconcileFirstTime`, `MergeContext.storedLacks`):
a stored value counts as the admin's choice. Two things stored values nobody chose:

- The server. A PUT or PATCH of `/system/security/config` is applied to the generated Java classes,
  whose field initializers hold the schema defaults (`useNonce`, `tokenValidity`,
  `maxActiveSessionsPerUser`, empty lists, …), and the whole object was stored. Any save, even of
  one field, wrote every default into the row.
- The SSO form. RJSF and the save clean-up fill defaults into the form data, and saving an existing
  configuration sent them as PATCH additions; `enforcePrincipalDomain`, which has no Java default,
  was stored this way.

A default the admin never touched therefore blocked the operator's later value and was reported as
drift.

## Decision

**Server.** A save over stored security rows stores the stored JSON changed only where the saved
value differs from the stored value as the server reads it, defaults filled in, and at the paths a
PATCH writes (`add`, `replace`, `move`, `copy`), so a field the admin sets is stored even at its
default (`StoredSettingChanges`, called from `SystemRepository.securityUpdate`). A PUT has no such
paths: a field it sends at the value the server already reads is not stored. A write with no stored
row, and every other setting, still stores the whole value.

**Form.** A save of an existing configuration sends no PATCH operation for a value the stored
configuration lacks, the admin did not edit, and that equals the default the form displays: the
schema defaults and `enforcePrincipalDomain: false`. The authorizer's required fields
(`className`, `containerRequestFilter`, `enableSecureSocketConnection`) are repairs a save must
send. Edits are recorded from the form's changes with both sides normalized by
`getDefaultFormState`; an edit made while a save is in flight is kept for the next save. A save with
nothing to change sends nothing.

## Consequences

The deployment configuration keeps control of every field the admin has not set, whichever client
saves. A PUT cannot pin a field to the value the server already shows; use a PATCH for that.
Defaults stored by saves before this change stay stored; the server's `firstSightDefault` list
covers some of them. Revisit if the server stops treating a stored value as the admin's choice.

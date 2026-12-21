# A security configuration save stores only what the admin changed, never the defaults

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial, form-side); v2 2026-12-17 (the server stores changes only; no form change; removals leave the row)
- **Deciders:** @Rohit0301
- **Guard:** `StoredSettingChangesTest`; `PatchedPathsTest`; `SystemRepositorySecuritySettingsTest` › `aSaveOverStoredRowsStoresOnlyWhatItChanges`, `anAddedObjectStoresOnlyTheFieldsThatDifferFromItsDefaults`, `aFieldTheSaveSetsIsStoredAtItsDefault`; `ConfigSourceIT` › `aSecuritySaveStoresOnlyWhatItChanges`, `aSecurityFieldSetToItsDefaultIsStored`, `aSecurityFieldAddedAtItsDefaultIsNotStored`, `aRemovedSecurityFieldLeavesTheRow`
- **Related:** [#38496](https://github.com/open-metadata/OpenMetadata/issues/38496), [#40852](https://github.com/open-metadata/OpenMetadata/pull/40852)

## Context

In AUTO and DB modes the server fills a security field from `openmetadata.yaml` or the environment
only while the stored configuration lacks it (`SettingsMerge.reconcileFirstTime`,
`MergeContext.storedLacks`): a stored value counts as the admin's choice. But a PUT or PATCH of
`/system/security/config` is applied to the generated Java classes, whose field initializers hold
the schema defaults (`useNonce`, `tokenValidity`, `maxActiveSessionsPerUser`, empty lists, …), and
the whole object was stored, so any save, even of one switch, wrote every default into the row. The
SSO form adds more: RJSF fills defaults into objects the stored configuration lacks (the SAML
`security` block) and sends them as PATCH `add` operations. A default nobody chose then blocked the
operator's later value and was reported as drift.

## Decision

The server decides what is stored, so every client gets the same rule and the form stays as is. A
save over stored security rows stores the stored JSON changed only where the saved value differs
from the stored value as the server reads it, and at the paths a PATCH `replace`s
(`StoredSettingChanges`, called from `SystemRepository.securityUpdate`). "As the server reads it"
fills in the defaults of the classes, also inside every object the save adds
(`SchemaDefaults.filledIn`), so an added block holding only defaults is stored empty and one holding
a changed field stores that field. Every object the save holds is kept, even empty: some classes have
no default for a nested object (SAML `security`), and the login code reads it.

A `replace` is the admin changing a value the configuration showed, so it is stored even at its
default. A `remove` (or the source of a `move`) leaves the field out of the row, even though the
generated class fills its default back in, so the deployment's value applies again; a later
operation that writes the path undoes the removal (`PatchedPaths`). An `add` is stored only where it
differs from the default, because a form adds the defaults it displays. A PUT has no set or removed
paths. A write with no stored row, and every other setting, stores the whole value.

## Consequences

The deployment configuration keeps control of every field the admin has not set, whichever client
saves. To pin a field to its default a client must `replace` it; an `add` or a PUT at the default is
not stored. A save that changes nothing still writes the row as it was and reloads the security
system. `enforcePrincipalDomain` has no default, so a form that adds `false` stores it; it shares a
merge group with `principalDomain`, which is normally stored, so this changes nothing in practice.
Defaults stored by saves before this change stay stored; the server's `firstSightDefault` list
covers some of them. Revisit if the server stops treating a stored value as the admin's choice.

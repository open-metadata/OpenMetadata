# A masked connection secret is restored only while the connection still points at the same endpoint

- **Status:** Accepted
- **Revisions:** v1 2026-10-24 (initial); v2 2026-10-24 (fail-closed: exempt known-safe fields rather than enumerate endpoint fields); v3 2026-10-30 (ingestion pipeline sources); v4 2026-10-30 (a storage manifest no schema matches); v5 2026-11-03 (typed-over password-map entries count as retargets); v6 2026-11-06 (declared map keys rotate like scalar secrets); v7 2026-11-25 (test suite service connections: retarget guard, serviceName identity, and fail-closed typing; a PUT keeps masked pipeline secrets as a PATCH does); v8 2026-12-08 (restore and soft delete re-store a storage manifest no schema matches; a PUT onto a soft-deleted pipeline is held to the schema)
- **Deciders:** backend security
- **Guard:** `ConnectionSecretsGuardTest`; `IngestionPipelineBuilderTest`; `ReflectionUtilCollectionKeysTest`; `IngestionPipelineResourceIT.test_dbtTokenMustBeReenteredWhenTheSourceMoves`, `IngestionPipelineResourceIT.test_storageManifestMatchingNoSourceSchemaIsRefused`, `IngestionPipelineResourceIT.test_testSuiteConnectionSecretsAreMaskedForReaders`, `IngestionPipelineResourceIT.test_testSuiteConnectionOfNoKnownTypeIsRefused`, `IngestionPipelineResourceIT.test_testSuiteConnectionSecretsMustBeReenteredWhenRetargeted`, `IngestionPipelineResourceIT.test_putOfAPipelineReadMaskedKeepsItsStoredSecrets`, `IngestionPipelineResourceIT.test_putOfAMaskWithNoStoredSecretIsRefused`, `IngestionPipelineResourceIT.test_softDeleteDropsAStoredManifestMatchingNoSourceSchema`, `IngestionPipelineResourceIT.test_restoreDropsAStoredManifestMatchingNoSourceSchema`, `IngestionPipelineResourceIT.test_putOntoASoftDeletedPipelineHoldsTheSubmittedManifestToItsSchema`
- **Related:** open-metadata/openmetadata-collate#7797, open-metadata/OpenMetadata#36016

## Context

A caller who may edit a service but not read its secrets sees the connection password as `*********`.
On write, the masker restores the stored secret in place of the mask. A caller could therefore edit
the connection's host or URL to a server they control, leave the password masked, and have the
runner send the real password to that server (collate#7797 YMVEJVF6).

## Decision

- `ConnectionSecretsGuard.requireSecretsReenteredOnRetarget` refuses a write that **both** keeps a
  stored secret (the value arrives as the mask, a Fernet token, a `secret:` reference, or exactly
  the stored value) **and** changes any field that is not known-safe. The caller must re-enter the
  secret.
- Known-safe fields — the only ones that cannot change where the connection points — are ingestion
  filter patterns (names ending `filterPattern`), capability flags (names starting `supports`) and
  free-text descriptions. Changing one of these keeps the same target, so the masked secret is
  restored without re-entry.
- The guard **fails closed**: it exempts the known-safe fields rather than trying to enumerate every
  endpoint field. A connector-specific target the code does not recognise — an Oracle TNS descriptor,
  a host buried in `connectionArguments`, Domo's `instanceDomain` — is therefore treated as a
  redirect and forces re-entry, instead of being silently restored. (The earlier allowlist of
  endpoint-name tokens failed open for exactly these fields.)
- Admins and bots, which may read the secret, are exempt; the guard runs on service PATCH/PUT and on
  test-connection automation workflows.
- Rejecting a secret that belongs to another entity (a foreign `secret:`/`fernet:` value) regardless
  of endpoint change is the masker's job — ADR for OM#36016 — not this guard's.

## Consequences

- Changing a field that does not redirect the connection but is not on the safe list (for example
  `databaseName` or `scheme`) while leaving the secret masked will ask for the secret again. This is a
  deliberate, safe default; widen `EXEMPT_FIELD_SUFFIXES`/the `supports` prefix only for fields that
  provably cannot change where a secret is sent.
- The guard compares masked copies of the two configs, so it never needs the cleartext secret.

## Amendment (v3, 2026-10-30)

Ingestion pipelines keep secrets in the source they read from: a dbt project
(`sourceConfig.config.dbtConfigSource`) or a storage manifest
(`sourceConfig.config.storageMetadataConfigSource`). The same guard now runs on ingestion pipeline
PUT and PATCH for callers who are neither admins nor bots, comparing only those two sources, so a
change to the pipeline's other settings never asks for the secrets again. Storage manifest configs
are typed like dbt ones (`IngestionPipelineBuilder.addDefinedConfig`), which is what lets the masker
and the secrets manager reach their credentials at all.

## Amendment (v4, 2026-10-30)

Typing is what lets the masker and the secrets manager reach a storage manifest's credentials, so a
manifest source that matches none of the source schemas fails closed instead of staying a map:
- **Written:** the create or update is refused with 400.
- **Read back** (a config stored before this check): the manifest source is left out of what is
  returned and decrypted, and the rest of the pipeline stays readable so it can be repaired.
- **Re-stored by a secrets-manager migration**, which reads each pipeline back as above before
  encrypting it again: such a source is dropped and has to be entered again.

## Amendment (v5, 2026-11-03)

Once `additionalProperties: {format: password}` made every string entry of a password-valued map
mask to the same placeholder (ADR:2026-10-30-password-format-on-additionalproperties-makes-a-map-of-secrets),
the masked comparison could no longer see an edit to a non-secret map entry — an OAuth token
endpoint URL changed next to its masked client secret. The guard now also treats a typed
(plaintext) value at a masked password-map entry as a change, unless it still equals the stored
entry. The same holds for any value other than the mask: an entry is kept only when it arrives as
the stored value itself or decrypts locally to the stored cleartext, so a different `secret:`
reference, which the server never fetches, or another Fernet token counts as a change.
Reference strings are compared after local Fernet unwrapping on both sides, so a plain reference
and a stored token wrapping that same reference are unchanged. The check is scoped to password-map entries:
a typed value at a scalar password field is a re-entered secret, which this record has always
accepted. The check covers both connections and the ingestion pipeline sources of v3, where a dbt
HTTP source's `dbtHttpHeaders` is such a map.

The cost is deliberate: rotating one secret *inside* the map (a new value for an entry the schema
does not declare) while the connection's other secrets stay masked reads exactly
like a redirect — both are typed values at masked map entries — and is refused, so the caller
must re-enter every secret of the connection. That is the same rule the unmasked maps produced
before they were declared secret, and the only sound distinction (marking which keys are secrets)
is the per-key declaration of v6. Pinned by
`ConnectionSecretsGuardTest.rotatingAnUndeclaredMapEntryRequiresReenteringTheOthers`.

## Amendment (v6, 2026-11-06)

Keys a map's schema declares as `format: password` properties
(ADR:2026-10-30-password-format-on-additionalproperties-makes-a-map-of-secrets, v4) are scalar
password fields, not map entries, so a typed value at one is a re-entered secret and the write is
accepted: rotating `sasl.oauthbearer.client.secret` no longer asks for the connection's other
secrets. Entries the schema does not declare keep the v5 rule. Pinned by
`ConnectionSecretsGuardTest.rotatingADeclaredSecretInsideTheConfigMapKeepsTheOthersMasked`.

## Amendment (v7, 2026-11-25)

Test suite pipelines carry per-service connections in `sourceConfig.config.serviceConnections`.
- **Retarget guard and identity:** `serviceConnections` is included in
  `ConnectionSecretsGuard.PIPELINE_SECRET_SOURCES`, so changing any non-exempt field on a test
  suite connection while leaving its secret masked is refused with 400. `ServiceConnections`
  elements are keyed by `serviceName` (`ReflectionUtil.readName`) so reordering or removing entries
  never shifts a stored secret into another service's connection.
- **Fail-closed typing:** A test suite pipeline's `serviceConnections` entry whose `config.type`
  names no connection schema is refused with 400 on write. When read back, the entry is omitted, so
  the runner uses the service's stored connection, and a secrets-manager migration drops it.
- **PUT keeps masked secrets as PATCH does:** every secret in an ingestion pipeline's source config
  that a PUT sends back as the mask is restored from the stored pipeline, through the same masker
  call a PATCH uses. A PUT whose `service` reference carries only an id and a type, as SDK clients
  send it, finds the stored pipeline too: its FQN is built from the service's stored name
  (`IngestionPipelineRepository.setFullyQualifiedName`). A mask with no stored value under the same
  key is refused with 400, never stored. A PUT that creates a pipeline is unchanged.

## Amendment (v8, 2026-12-08)

Restore and soft delete write a pipeline back as it is stored. That is a re-store, not a write, so
for a storage manifest source no schema matches (v4):
- **Re-stored unchanged** (restore, soft delete): the pipeline is converted as it is read back, so
  such a source is dropped and has to be entered again; the rest of the pipeline is restored or
  soft-deleted. Failing these with 400 left the pipeline with no way back except a hard delete.
- **Submitted** by a caller (create, PUT, PATCH): the write is refused with 400 when the manifest
  source it would store (the request body, or the stored config with the patch applied) matches no
  schema, even when that source equals the stored one. Create enforces this when it prepares the
  pipeline for storage. PUT and PATCH convert the submitted source strictly before the update runs:
  the masker does it for a live pipeline, and the resource does it for a PUT onto a soft-deleted
  one, which the upsert would otherwise restore and re-store as it is read. A caller repairs such a
  pipeline by submitting a valid replacement manifest source.

Pinned by `IngestionPipelineBuilderTest.aStoredManifestMatchingNoSourceSchemaIsRewrittenWithoutItsCredentials`,
`IngestionPipelineBuilderTest.aChangedManifestMatchingNoSourceSchemaIsStillRefusedWhenRewritten`,
`IngestionPipelineBuilderTest.aStoredManifestMatchingNoSourceSchemaIsStillRefusedWhenAUserWritesItUnchanged`,
`IngestionPipelineResourceIT.test_softDeleteDropsAStoredManifestMatchingNoSourceSchema`,
`IngestionPipelineResourceIT.test_restoreDropsAStoredManifestMatchingNoSourceSchema` and
`IngestionPipelineResourceIT.test_putOntoASoftDeletedPipelineHoldsTheSubmittedManifestToItsSchema`.

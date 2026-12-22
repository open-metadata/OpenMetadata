# A secret-bearing oneOf value that matches no option is refused on save, fully masked on read and repaired on upgrade when it can be

- **Status:** Accepted
- **Revisions:** v1 2026-11-19 (initial)
- **Deciders:** manerow
- **Guard:** `UnmatchedOptionSecretsTest`, `UnmatchedOptionsTest`,
  `PasswordEntityMaskerTest#testEveryLeafOfAValueThatMatchesNoOptionIsMasked`,
  `NestedSecretConverterCoverageTest#everyOptionOfASecretBearingOneOfIsAcceptedWhenSaving`,
  `PipelineServiceResourceIT#post_databricksServiceWithAuthTypeMatchingNoOption_400`,
  `LocalPathOptionSecretsTest`, `GcpCredentialsPathSecretsTest`,
  `UnmatchedOptionWorkflowSecretsTest`, `UnmatchedOptionPipelineSecretsTest`,
  `UnmatchedOptionRepairTest`, `SecretsManagerUpdateUnmatchedOptionIT`,
  `WorkflowResourceIT#post_testConnectionWithAuthTypeMatchingNoOption_400`
- **Related:** ADR:2026-10-29-service-connection-secrets-are-written-only-during-storage;
  ADR:2026-11-11-a-data-migration-carries-its-own-logic

## Context

jsonschema2pojo generates a JSON Schema `oneOf` as a bare `Object` property. A `ClassConverter`
types its value by trying each option's class in turn, and the secrets code works on the typed
value. A connection must therefore match one of its options before it is stored.

A value that is already stored must stay readable, so a person can open the service and correct
it, and an ingestion bot can still receive its credentials. Releases before this rule stored such
values as they were sent, so an upgraded server finds them in services, ingestion pipelines and
Test Connection workflows. Most carry a key that no option declares, which the connection form
never shows: opening the connection and saving it unchanged drops that key and the rest matches.

## Decision

The secrets entry points pick what a converter does with a non-empty map, list or scalar that
matches none of its options, when at least one option can hold a secret (`UnmatchedOptions`):

- **Saving** refuses it with a 400 that names the property when known, the options and the keys
  no option declares. It never echoes a value. A Test Connection request gives the same
  description.
- **Reading as a person** replaces every scalar leaf of the value with the mask, at any depth, so
  a read never fails.
- **Reading as a bot** decrypts the leaves that are Fernet tokens and returns the rest as stored.

| Entity | Save | Read as a person | Read as a bot |
|---|---|---|---|
| Service connection | `SecretsManager.encryptServiceConnectionConfig`, `prepareServiceConnectionConfig` | `PasswordEntityMasker.maskServiceConnectionConfig` | `SecretsManager.decryptServiceConnectionConfig` |
| Test Connection workflow | `SecretsManager.encryptWorkflow` | `PasswordEntityMasker.maskWorkflow` | `SecretsManager.decryptWorkflow` |
| Ingestion pipeline | `SecretsManager.encryptIngestionPipeline` | `PasswordEntityMasker.maskIngestionPipeline` | `SecretsManager.decryptIngestionPipeline` |

**Upgrading** repairs what saving the connection unchanged would repair. `migrate` already stores
every service, ingestion pipeline and Test Connection workflow again through the save entry points
(`SecretsManagerUpdateService`), and there it uses `UnmatchedOptions.repairOrRefuse`: a stored map
loses the keys no option declares when the rest then matches exactly one option, and is stored
through the normal secret path, so its secrets end up encrypted or in the secrets manager like any
other.

**Unsupported keys are removed at upgrade, and each removal is logged by key name.** Only a key
that no option of that `oneOf` declares is removed, because the schema does not allow it; a key
that any option declares is never removed. Nothing is removed silently: for every repaired value
`migrate` logs one WARN line with the entity type, the entity name, the property and the names of
the removed keys, never a value:
`Upgrade removed keys [extraKey] that no option of [authType] declares from pipelineService [name]`.
The migration framework records only per-version metrics (`SERVER_CHANGE_LOG`), and this update runs
outside any version on every `migrate`, so the log of the `migrate` run is the record. A value it cannot repair (a list or scalar where an object belongs, the fields of two
options mixed, nothing left once the undeclared keys are gone, or a rest that two options accept)
fails its row, which stays as it is, readable and masked; `migrate` logs one line naming the
entity and the property, never a value, and carries on. Once every part of the update has run,
it ends with one line counting both, so the end of the `migrate` log says whether there is
anything to look for; an update that stops on an error ends with that error instead:
`Secrets update finished: 2 repaired (...), 1 could not be updated and keep their stored values (...)`.
The repair runs in this update and not in
a versioned migration step, because it has to follow the converters and option classes of the
release being installed (ADR:2026-11-11-a-data-migration-carries-its-own-logic).

Unmasking keeps the value as it is, because every save then goes through the save entry point.
Every other conversion keeps the value as it is: values whose options cannot hold a secret, an
empty map or list (the "None" choice), an already typed object, which the secrets code walks like
any other, and converter callers outside these entry points. The choice lives
in a thread-local for the length of one conversion, set and cleared by `SecretsUtil.convert`.

A converter's candidate list names one generated class per option of its `oneOf`, so a valid
value always matches one of them. An inline option gets a schema file of its own with a
`javaType` so that it has a class to list. A string enum option, such as Trino's no-config
`authType`, is listed by its enum class: a string that is one of its values matches and is kept as
it is, never converted to the enum. `NestedSecretConverterCoverageTest` builds a value for
every option and fails when saving refuses one.

## Consequences

- After `migrate`, a stored value whose only fault was a key no option declares matches its
  option, so its entity can be updated and its connection tested again. The removed keys are
  gone from the database; their names are in the WARN line of that `migrate` run, their values
  nowhere.
- A stored entity whose connection still matches no option after `migrate` cannot be updated, by
  PUT or PATCH, nor tested, until a person corrects the connection, for example by entering a
  token stored as a list again.
- An upgrade that skips `migrate` leaves every such value unrepaired until it runs.
- Masking every leaf also hides fields that are not secrets in such a value. That only affects
  values that are already invalid.
- Adding an option to a secret-bearing `oneOf` means adding its class to the converter's
  candidate list; the coverage test fails until it is there.

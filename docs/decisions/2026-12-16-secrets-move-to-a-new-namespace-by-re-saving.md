# A secret moves to a new namespace by being re-saved through storage

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `SecretPathMigrationTest`, `SecretNamespaceIdsTest`, `SecretPathMigrationIT`
- **Related:** #35788, ADR:2026-12-16-secret-cleanup-stays-inside-the-deployments-namespace,
  ADR:2026-10-29-service-connection-secrets-are-written-only-during-storage

## Context
With an external secrets manager, each credential OpenMetadata writes is stored in the entity as a
`secret:` reference to its full id, `/<prefix>/<clusterName>/...` on AWS. The server and the
ingestion framework read the reference as it is. After the cluster name or the prefix changes,
for example when a database is restored into another deployment, every reference still points at
the old id.

Making references independent of the cluster name would change the reference format. That means
changing the ingestion framework, every provider and an upgrade migration, and older clients could
not read the new format. A deployment that changes its namespace can instead move what it wrote.

## Decision
- `openmetadata-ops.sh migrate-secret-paths --from-cluster <old>` moves the secrets this deployment
  wrote under an older prefix or cluster name. The reference format does not change.
- **What moves.** A reference moves only when it is the owner's own secret: it equals the id the
  old settings built for that field, or a generated list id under the owner's old root.
- **Other references.** A reference under the old namespace to another owner's secret is
  re-pointed only to a recorded move. Every other reference is left as it is.
- **How it moves.**
  - The command reads the value and re-saves the entity with it through the repository's storage
    path (`storeEntity`). The secret lands where, and as, an edit would write it, and the ownership
    ledger records it.
  - Each save takes the ownership lock, then the row lock, in one transaction. A row that changed
    since it was read is skipped.
  - The save writes no version, change event or search document.
  - Only references inside the fields the entity's schema describes go back through storage.
- **The old copy.**
  - Every move is recorded in `entity_extension` (`secrets.movedPath`), and a move never deletes
    the old copy.
  - `--delete-old` deletes only names an earlier run recorded, and only once no service, pipeline,
    workflow or bot row refers to them and the new copy reads back.
  - If any row could not be read during that run, `--delete-old` deletes nothing.
- **Rebuilding old ids.** Old ids are rebuilt by passing the namespace to `buildSecretId`, never by
  editing strings. Namespaces are compared the way stored references carry them, after the
  provider's character rules.

## Consequences
- Operators stop the servers, run the command, start the servers, then run `deploy-pipelines`.
  Deployed pipelines keep their old references until they are redeployed.
- Version history keeps old references, so restoring a credential from an old version brings back
  an old id.
- A reference outside the fields the schema describes is reported, not moved.
- Another distribution's credentials move only when its `SecretsManagerUpdateExtension`
  implements `migrateSecretPaths`. Otherwise the command reports work left.
- **Revisit** if references become relative to the deployment's own namespace.

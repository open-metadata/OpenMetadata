# Secret cleanup stays inside the deployment's namespace

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `SecretLedgerNamespaceTest`
- **Related:** #35788, ADR:2026-10-30-owned-secret-keys-are-derived-from-owner-ids

## Context
With an external secrets manager, the ownership ledger (`SecretMapOwnership`), the keys held for
another owner (`SharedSecretReferences`) and the deleted-workflow markers are keyed by owner roots
such as `/<prefix>/<clusterName>/database/<service>`. Cleanup deletes a secret once no row of this
database refers to it.

A database restored into another deployment keeps the source deployment's ledger rows, held keys
and markers, all under the source's prefix and cluster name. The source may still be running and
reading those secrets, and its rows are not in this database, so cleanup here would see them as
unused and delete them.

## Decision
- Cleanup acts only on roots that `SecretsManager.isLedgerRoot` accepts: the configured namespace
  followed by a ledger owner kind (a service type, `pipeline` or `workflow`).
- Any other root is skipped without deleting anything:
  - a root passed to cleanup;
  - a root listed in a ledger's `cleanupRoots`;
  - the owner of a held key;
  - a deleted-workflow marker, which is dropped.
- The kind segment makes the check exact when one namespace is nested in another. With `/om` and
  `/om/prod`, a root `/om/prod/database/x` is not under `/om`.

## Consequences
- This deployment never deletes secrets under another prefix or cluster name. They are removed in
  the secrets manager itself, or by the tool that moved them.
- A new owner kind tracked by the ledger must be added to `isLedgerRoot`. Otherwise its cleanup is
  skipped and its secrets are left behind, but never deleted wrongly.
- Two deployments that share a secrets manager with the same prefix and cluster name cannot be
  told apart; they need distinct cluster names.

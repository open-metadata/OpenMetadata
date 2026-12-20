# Moving secrets after a cluster name or prefix change

With an external secrets manager (AWS Secrets Manager, AWS SSM, Azure Key Vault, GCP Secret
Manager, Kubernetes), OpenMetadata stores each credential it writes under an id that starts with
the secrets manager `prefix` and the `clusterName`, for example
`/<prefix>/<clusterName>/database/<service>/password`. The entity keeps a reference to that id.

When the cluster name or the prefix changes, for example after a database is restored into a
deployment with another `clusterName`, every stored reference still points at the old id.
`migrate-secret-paths` copies those secrets to the ids the current settings build and updates the
references. Nobody enters a password again.

## Before you start

- The secrets manager the new settings point at can read the old ids: the same AWS account and
  region, the same Key Vault, the same GCP project or the same Kubernetes namespace. Copying
  between accounts or secrets managers is out of scope. Copy those with the provider's own tools
  first.
- The ops host's configuration is the deployment's new configuration: same database, same secrets
  manager, and the same Redis and keyspace when `cache.provider` is `redis`. The script reads the
  distribution's `conf/openmetadata.yaml` and its environment variables, so it takes no `-c`.
- Back up the database.

## Steps

1. Stop every OpenMetadata server.
2. Change `clusterName` (`OPENMETADATA_CLUSTER_NAME`) or the secrets manager prefix
   (`SECRET_MANAGER_PREFIX`) in the configuration.
3. If this is also an upgrade, run `migrate` first.
4. See what would move. Nothing is changed:

   ```bash
   ./bootstrap/openmetadata-ops.sh migrate-secret-paths \
       --from-cluster <old cluster name>
   ```

   The old prefix defaults to the current one. Pass `--from-prefix <old prefix>` if it changed,
   or `--from-no-prefix` if there was none.
5. Move them. The command asks for confirmation; add `--yes` when no terminal is attached:

   ```bash
   ./bootstrap/openmetadata-ops.sh migrate-secret-paths \
       --from-cluster <old cluster name> --apply
   ```

6. Start the servers, then run `deploy-pipelines`. Deployed pipelines keep the references they
   were deployed with until they are redeployed.
7. Check a few connections with Test Connection and run an ingestion.
8. Once nothing else reads the old ids, remove the old copies:

   ```bash
   ./bootstrap/openmetadata-ops.sh migrate-secret-paths \
       --from-cluster <old cluster name> --apply --delete-old
   ```

   This only deletes copies an earlier run moved, and only when no service, ingestion pipeline,
   workflow or bot in this database refers to them and the new copy can be read. If any row could
   not be read, or holds a value no configured Fernet key decrypts, it deletes nothing; fix that
   row (`rotate-fernet-key` reports such values) and run it again. The command
   cannot see other deployments. Make sure the deployment the database came from, and any other
   deployment sharing the secrets manager, no longer uses these ids.

## What moves

- **Moved.** The credentials of services, ingestion pipelines (dbt, storage manifest and test
  suite configurations included), workflows and bots, when the reference is the id the old
  settings built for that field.
- **Re-pointed.** A reference one configuration holds to another one's secret, for example a test
  suite pipeline using its service's password, follows that secret to its new id.
- **Left alone.**
  - A reference you entered yourself, `secret:/<your own path>`.
  - A `secret:` reference in a field that holds no credential, such as a description, even when it
    names a secret that moves. The report lists it under "Outside the schema".
  - A move an earlier run recorded in the other direction. A deployment moved back to a former
    cluster name moves forward again; the earlier moves neither steer nor delete anything.

The command never writes a new version, a change event or a search update, and it skips an entity
that changed while it ran.

## The report

The summary has one row per entity type:

| Column | Meaning |
|---|---|
| To move | Secrets that would move (report only) |
| Moved | Secrets copied to the current ids |
| Re-pointed | References updated to a moved secret (report only: would be updated) |
| Still at old ids | References still pointing at an old id after the run |
| Missing | The old id does not exist in the secrets manager |
| Unreadable | The old id could not be read, usually a permission |
| Changed during run | The entity was edited while the command ran; run it again |
| Failed | The entity could not be read or saved, or holds a value no configured Fernet key decrypts; the problem table shows why |
| Outside the schema | A reference under the old namespace in a value the entity's schema does not describe |
| Shared, kept | A reference under the old namespace to a secret no run moved |
| Cache not cleared | The entity moved, but Redis refused to drop its cached copy. Servers can serve the old reference until that entry expires; clear the entity cache before `--delete-old` |

Exit codes:

| Code | Meaning |
|---|---|
| 0 | Nothing this deployment wrote is left at an old id |
| 1 | The command failed |
| 2 | Refused before reading or writing: the database secrets manager, the same prefix and cluster name as now, no confirmation, or Redis configured but unreachable |
| 3 | Work is left; see the report |

If most secrets are Missing, the secrets manager the new settings use is not the one the secrets
were written to. Check the account, region, vault, project or namespace.

## What stays behind

- **Old copies.** They stay in the secrets manager until a run with `--delete-old`.
- **Version history.** It keeps old references, so restoring a credential from an old version
  brings back an old id.
- **Credentials kept by an extension.** For example, Collate query runner credentials move only if
  the extension supports this command. Otherwise the report lists the extension as UNSUPPORTED.

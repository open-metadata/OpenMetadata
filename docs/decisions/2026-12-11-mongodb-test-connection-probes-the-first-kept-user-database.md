# MongoDB test connection probes the first kept database, user databases before MongoDB's own

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** Ingestion team
- **Guard:** `ingestion/tests/unit/source/database/mongodb/test_connection.py`
  (`test_test_connection_passes_when_the_filter_excludes_a_database_the_user_may_not_read`,
  `test_get_collections_probes_user_databases_before_mongodbs_own`,
  `test_get_collections_fails_when_the_first_kept_database_refuses`,
  `test_test_connection_stops_after_a_failed_connection_check`)
- **Related:** ADR:2026-12-10-test-connection-probes-what-ingestion-reads,
  open-metadata/OpenMetadata#28142, open-metadata/openmetadata-collate#8016

## Context
`GetCollections` listed collections in the first database the server returned, usually `admin`.
A user scoped to its own databases is refused there (server code 13), so the check failed, and the
startup test stopped ingestion runs whose filters never read `admin`.

## Decision
- `GetCollections` follows ADR:2026-12-10-test-connection-probes-what-ingestion-reads. Its
  candidates are the configured `databaseSchema`, else the listed databases with `admin`, `config`
  and `local` moved last. It lists collections in the first candidate `schemaFilterPattern` keeps;
  as in ingestion, the filter also applies to a configured `databaseSchema`.
- An empty listing passes with a caveat, since it still proves access. A refusal there fails.
- `CheckAccess` is the connection gate: when it fails, no later step runs.

## Consequences
With no filter, a user without rights on MongoDB's own databases passes when it can read the first
user database. Revisit if MongoDB adds another system database.

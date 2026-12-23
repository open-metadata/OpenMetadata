# MongoDB test connection probes user databases first and moves past ones it may not read

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** Ingestion team
- **Guard:** `ingestion/tests/unit/source/database/mongodb/test_connection.py`
  (`test_test_connection_passes_when_the_filter_excludes_a_database_the_user_may_not_read`,
  `test_get_collections_moves_past_a_database_the_user_may_not_read`,
  `test_get_collections_fails_when_every_probed_database_refuses`)
- **Related:** ADR:2026-12-10-test-connection-probes-what-ingestion-reads,
  open-metadata/OpenMetadata#28142, open-metadata/openmetadata-collate#8016

## Context
`GetCollections` listed collections in the first database the server returned, usually `admin`.
A user scoped to its own databases is refused there (server code 13), so the check failed, and the
startup test stopped ingestion runs whose filters never read `admin`.

## Decision
- `GetCollections` probes the configured `databaseSchema` if set; otherwise the databases
  `schemaFilterPattern` keeps, user databases first and `admin`, `config`, `local` last.
- A refusal (code 13) moves the probe to the next kept database. The step fails only when every
  probed database refuses, or on any other server error. A refused configured `databaseSchema` fails.
- The probe stops at the first database that lists a collection, after at most 10 probed databases
  (`MAX_DATABASES_TO_PROBE`). A filter that keeps nothing, or kept databases with no collections,
  pass with a caveat. Finding kept databases reads at most 1000 listed names
  (`MAX_DATABASES_TO_SCAN`); running out first passes with a "probe stopped early" caveat, never
  "filters keep no database".
- `CheckAccess` is the connection gate: when it fails, no later step runs.

## Consequences
A user without rights on MongoDB's own databases passes the test when it can read one kept
database; ingestion still reports any later refused database per schema. Revisit if MongoDB adds
another system database or changes the unauthorised code.

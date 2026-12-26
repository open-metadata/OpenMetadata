# Every Postgres table has a primary key or a replica identity

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial) · v2 2026-12-15 (unique keys replace `FULL` where their columns can be NOT NULL; native subscribers are not supported)
- **Deciders:** Mohit Yadav
- **Guard:** `PostgresReplicaIdentityIT`
- **Related:** #40109; PRs #40121 (main), #40122 (2.1), #40120 (2.0); the closed #24497

## Context
Postgres rejects every UPDATE and DELETE on a table in a logical-replication publication unless the
table has a replica identity, even when the statement matches no row. AWS DMS, Debezium and RDS
blue/green deployments create such publications; physical read replicas do not. A table with no
primary key has no replica identity by default, and 23 tables created before 2.0.11 have none,
among them `apps_extension_time_series`, `tag_usage` and `entity_extension_time_series`. On a
replicated database, app runs stayed `Running`, tag removals and retention clean-ups failed, and
upgrades stopped at the first migration that wrote to one of these tables.

## Decision
- A table a migration creates has a `PRIMARY KEY`.
- A table without one gets a replica identity on Postgres. The identity is its unique index that is
  immediate, valid, not partial, has no expression and covers only `NOT NULL` columns, choosing the
  fewest columns and then the index name. A table with no such index gets `FULL`. The migration
  looks indexes up by these properties because their names differ between install histories, and
  it skips tables the migration user cannot alter. MySQL needs no counterpart.
- An index serving as a replica identity is dropped only after another identity is set. Once the
  index is gone, Postgres treats the table as having none.
- The statement is in `2.0.11/postgres/schemaChanges.sql` on main, 2.1 and 2.0, not in main's
  `2.1.2`, and its text is identical on every line. 2.1.0's post data migration deletes from
  `apps_extension_time_series`, so a 2.0.x database upgrading to 2.1 needs the identity before
  2.1.0 runs. The runner applies every version missing from `SERVER_CHANGE_LOG`, so a 2.1 database
  that never ran 2.0.11 still gets it. The runner skips a statement whose version and text hash
  already ran, so a database that ran it on one line does not run it again on another.

## Consequences
- Writes keep working while a publication covers the database.
- Neither identity adds WAL unless `wal_level` is `logical`. When it is, `FULL` logs the whole old
  row of each update or delete on the nine tables without a usable index, such as
  `profiler_data_time_series` and `tag_usage`.
- `PostgresReplicaIdentityIT` fails, naming the table, when a table in the schema has neither a
  primary key nor a replica identity, including after an identity index is dropped. This covers
  scratch tables that tests create, which therefore need a primary key too.
- Revisit if the `FULL` WAL volume matters: a surrogate primary key on those time-series tables
  would replace it, at the cost of adding a column to large tables.

## Amendment — 2026-12-15: unique keys replace FULL where their columns can be NOT NULL
- `tag_usage`, `data_quality_data_time_series`, `query_cost_time_series`,
  `test_case_resolution_status_time_series` and `entity_usage` got `FULL` only because a column of
  their unique key was nullable. Every write sets those columns, so the data migration step
  `UniqueKeyReplicaIdentity` (2.1.2 on main and 2.1, 2.0.12 on 2.0) makes them NOT NULL and the
  unique key the identity. It adds a CHECK `NOT VALID`, validates it in its own statement under a
  lock that lets reads and writes through, and `SET NOT NULL` then relies on it instead of
  scanning again. A table whose key column already holds NULLs keeps `FULL`, and the step logs a
  warning naming it.
- `profiler_data_time_series` keeps `FULL`: its key includes `operation`, which only system
  profiles set. `apps_extension_time_series`, `report_data_time_series` and `new_task_sequence`
  keep it too, having no unique key.
- A column of an index serving as replica identity cannot drop NOT NULL; Postgres rejects it. A
  migration that needs to must first give the table another identity.
- Logical decoding consumers (AWS DMS, Debezium) are supported; native Postgres subscribers,
  including RDS blue/green deployments, are not. Postgres up to 17 does not publish generated
  columns, so a subscriber cannot apply an update or delete on a table whose identity includes one,
  and 93 tables have such a primary key (`id`, generated from `json`). `FULL` on a table with a
  `json` column fails there as well, because `json` has no equality operator.

# Every Postgres table has a primary key or a replica identity

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial) · v2 2026-12-15 (main and 2.1 carry the statement in 2.0.12)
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

## Amendment — 2026-12-15: main and 2.1 carry the statement in 2.0.12
OpenMetadata 2.0.11 shipped with the statement in its `2.0.11` folder, and a statement goes in a
folder that has not shipped. Main and 2.1 therefore carry it in `2.0.12/postgres/schemaChanges.sql`;
2.0 keeps it in `2.0.11`, where it shipped. This replaces the Decision's last bullet:
- `2.0.12` still sorts before 2.1.0, so a 2.0.x database upgrading to 2.1 sets the identities
  before 2.1.0's delete from `apps_extension_time_series`.
- A database that ran it as 2.0.11 runs it again as 2.0.12 and changes nothing, because the
  statement alters only tables that have no primary key and still have the default identity.

---
description: Database migrations — append-only, native path, MySQL+Postgres, idempotent
paths: "bootstrap/sql/**,openmetadata-service/src/main/java/org/openmetadata/service/migration/**"
---

# Database migrations

Applies to `bootstrap/sql/**` and the Java migrations under
`openmetadata-service/src/main/java/org/openmetadata/service/migration/`. Flyway handles legacy migrations; the current system is native
OpenMetadata migrations tracked in `SERVER_CHANGE_LOG` (Flyway's SQL parsers are still used only to
split statements). Compliant reference:
`bootstrap/sql/migrations/native/1.1.0/mysql/schemaChanges.sql`.

- **Migrations are append-only by convention — never edit an already-applied migration.** Nothing
  enforces this today (no CI check, no runtime checksum-abort), so an edited migration **silently**
  either never re-runs on existing databases (version already recorded) or only partially applies —
  producing schema drift with no error. Add a **new** version instead.
- **New migration**: create `bootstrap/sql/migrations/native/{version}/mysql/schemaChanges.sql` **and**
  the `postgres/` variant — always both databases, one `schemaChanges.sql` per database per version
  (no numbered sub-files). Never add new `v0xx` Flyway files; always use the native path. Extension
  migrations go under `bootstrap/sql/migrations/extensions/{name}/`.
- Write both dialects (MySQL `JSON`/`AUTO_INCREMENT` vs PostgreSQL `JSONB`/`SERIAL`) and make them
  **idempotent** where possible (`IF NOT EXISTS`, etc.).
- **Every new table has a `PRIMARY KEY`.** Postgres rejects UPDATE and DELETE on a table in a
  logical-replication publication unless it has a replica identity, and a table without a primary
  key has none. ADR:2026-12-08-every-postgres-table-has-a-primary-key-or-a-replica-identity
- **Migration queries on large, growing tables must not scan the whole table.** Back each such
  query's `WHERE` or `JOIN` with an index that already exists when the query runs; an index created
  in a later version, or present only on `main`, does not count. Check a backport on the target
  branch itself; do not assume an index, column or other change from `main` came with it.
- Use Docker containers for local DB setup; sample data loads automatically in the dev environment.

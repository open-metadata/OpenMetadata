# Tables an older data migration reads through platform code are created in that version's own SQL

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Sonika Shah
- **Guard:** `TablesReadByDataMigrationsTest` (the copies stay identical); reviewer (a newly read table is added)
- **Related:** ADR:2026-11-11-a-data-migration-carries-its-own-logic; PR #35935, PR #41671

## Context
An upgrade runs each version in order: its SQL, then its Java data migration. The Java code is
always the newest build's, so an older step that calls platform code can read a table that only a
later version's SQL creates. That SQL has not run yet.

It happened twice. The 2.0.0 step read four tables that 2.1.0 creates (PR #35935). The 2.0.5 step
saves entities, and saving reads `custom_property_reference` from 2.1.0 and
`pipeline_status_time_series` from 2.1.2, so an upgrade from 2.0.1 to 2.0.4 straight to 2.1.x
restored nothing. (An upgrade from exactly 2.0.0 runs the changed 2.0.0 SQL again, so it has the
first table.) The step only logs these failures.

ADR:2026-11-11-a-data-migration-carries-its-own-logic stops this for the versions its guard covers.
It leaves the 2.0.x and 2.1.0 steps as they are, and says one is rewritten when it breaks.

## Decision
When a 2.0.x or 2.1.0 step breaks only because platform code reads a table from a later version, the
step's own `schemaChanges.sql` creates that table, and the step is not rewritten. The statements are
`CREATE ... IF NOT EXISTS`, identical to the later version's, on MySQL and PostgreSQL. The later
version keeps its own copy, because a database already past the older version never runs the
older SQL.

The table is added to `TablesReadByDataMigrationsTest`, which fails when the two copies differ.

A step that breaks for any other reason is still rewritten to carry its own logic.

## Consequences
The fix is a few statements instead of a rewrite of a step that saves 17 entity types.

The test compares the tables it lists. It does not find a new one, so a change that makes the shared
load or save path read a new table has to check the 2.0.x and 2.1.0 steps that call it.

This can be dropped when upgrades from versions below 2.1.0 are no longer supported, or when those
steps no longer call platform code.

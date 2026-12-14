# A store test runs on a copy of the server's tables

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `ScratchSchemaIT`; reviewer for a store test that reaches `Entity.getJdbi()`
- **Related:** ADR:2026-11-24-service-unit-tests-are-mock-only-and-run-in-parallel-forks, ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn, ADR:2026-12-09-a-workflow-run-starts-once-per-event

## Context

A store test checks one adapter, a JDBI store or a DAO, against a real database: its SQL must hold
on MySQL and PostgreSQL. Until now the runtime's store tests, the pending starts test and a few
others ran on the shared server's own tables through `Entity.getJdbi()`. They wrote synthetic change
events that every consumer then read and the audit writer turned into audit rows, left tables
behind, and one paused the server's pending start retrier for its whole class while other classes
ran. `ScratchDatabase` gives an empty database, but a store test then needs the DDL of its tables,
and copied DDL drifts from the migrations. Migrating a whole database for each test class takes
minutes.

## Decision

- A store test runs its adapter on `ScratchSchema.cloning(tables...)`: a copy of only the tables it
  needs, made from the migrated server schema (MySQL `CREATE TABLE ... LIKE`, PostgreSQL
  `LIKE ... INCLUDING ALL`), through a `Jdbi` of its own configured as the server's. It never uses
  `Entity.getJdbi()` or the server's tables, and the copy is dropped afterwards.
- The copy has columns, keys and indexes, not foreign keys, rows, views or functions. A store that
  relies on one of those creates it in the copy (the log reader test stores the bot user its
  people-only read looks up). A PostgreSQL column numbered from a sequence gets a sequence of the
  copy's own, so the copy never draws numbers from the server's.
- On MySQL the copy is a database. On PostgreSQL it is a schema in the server's database, reached as
  a role whose search path is that schema only: a forked server or PgBouncer given only the url,
  user and password lands in the copy, and a table the test did not copy fails rather than
  resolving to the server's.
- Where an in-memory fake of the adapter exists, one contract suite runs against the fake as a unit
  test and against the adapter as the store test (`PendingStartsContract`, the runtime's claim,
  position and log reader contracts), so the fake cannot drift.
- A test that holds a consumer inside an event holds it with a gate the test opens (a row lock in
  the copy), never with a sleep of a set length.

## Consequences

Store tests own every row they see and run concurrently with every other class; none pauses a
server consumer or needs a serial lane. Each test pays for creating and dropping its copy, tens of
milliseconds. The two-server tests start one PgBouncer per test, since PgBouncer logs in as the
copy's role. A store whose SQL names a table outside the copy fails in its store test, which is the
intent.

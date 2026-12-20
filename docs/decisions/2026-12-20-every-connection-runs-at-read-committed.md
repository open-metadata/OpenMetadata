# Every database connection runs at READ COMMITTED

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `HikariCPDataSourceFactoryIsolationTest`, `TransactionIsolationIT`
- **Related:** #40857, ADR:2026-10-14-ontology-definitions-have-independent-entity-storage

## Context

MySQL opens a connection at REPEATABLE READ; Postgres opens one at READ COMMITTED. The server ran
each database at its default, so the same code ran at two different levels.

REPEATABLE READ costs MySQL three things here:

- **Gap locks.** A locking read or an update through a secondary index locks the gaps around the
  rows it touches. Two writers on unrelated rows that share an index range then deadlock: the
  ontology reference index did this across unrelated ontologies, and Flowable's runtime tables did
  it between timer inserts and process cleanup deletes.
- **A stale snapshot.** A transaction's plain reads see the database as of its first read. A
  writer that waited on a row lock and then reads related rows sees what was there before the
  writer it waited for committed.
- **A level that cannot change on join.** A transaction's level is fixed when it begins. Code that
  needs READ COMMITTED and joins a transaction someone else opened gets that transaction's level,
  so a per-repository level can only refuse the join, never honour it.

Flowable's runtime pool already ran at READ COMMITTED on MySQL, which Flowable recommends, and the
ontology repository chose it per repository with a check that refused to join a transaction opened
at another level.

## Decision

Every connection pool the server builds on MySQL or MariaDB opens its connections at READ
COMMITTED: the request pool and every subsystem pool (the Quartz job stores, the reindex control
plane, Flowable's runtime and migration pools). Postgres keeps its default, which is the same
level. `HikariCPDataSourceFactory` sets it in the one place both kinds of pool are configured.

No repository or caller chooses an isolation level. There is no per-repository level and no check
on join: a write that joins an open transaction always runs at READ COMMITTED because every
transaction does.

Code that passes `TransactionIsolationLevel.READ_COMMITTED` to Jdbi explicitly keeps working: the
level matches the connection's, which is what Jdbi checks before it joins an open transaction.

## Consequences

- MySQL and Postgres run every write at the same level, so the Postgres lane exercises the code
  the way MySQL runs it.
- No gap-lock deadlocks between writers on unrelated rows, and a writer that waited on a lock
  reads what the writer before it committed.
- A read inside a transaction can see rows other transactions committed after it began. Code that
  needs a stable view of rows it does not lock must lock them; nothing in the server relied on the
  REPEATABLE READ snapshot for correctness, since the Postgres lane already runs without it.
- MySQL's binary log must be ROW or MIXED. With STATEMENT binary logging MySQL refuses writes at
  READ COMMITTED (error 1665), as it already refused Flowable's writes, so no running deployment
  gains a requirement it did not already have.
- Revisit only if a database is added whose READ COMMITTED differs in kind from these two.

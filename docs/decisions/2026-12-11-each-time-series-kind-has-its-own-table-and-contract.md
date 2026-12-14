# Each kind of time series has its own table, keyed by its owner's id, with a declared lifetime

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** manerow
- **Guard:** reviewer; for pipeline runs, `PipelineStatusTableSqlIT` (including
  `#pipelineIdTakesTheCollationOfPipelineIdsOnMysql`)
- **Related:** ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time,
  ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration,
  ADR:2026-11-11-a-data-migration-carries-its-own-logic

## Context
`entity_extension_time_series` was the one table for every time series. Profiler data, data
quality results and report data moved to their own tables in 1.1.5, and every kind added since
was born in its own table, but pipeline runs, ingestion pipeline runs, data contract results and
web analytics events stayed. The tables never agreed on the rules every time series needs:
- rows are keyed by the owner's FQN hash, a name: a pipeline created under a deleted one's name
  inherited its runs (#40388), and a rename leaves the history under the old name;
- the shared table has no primary key;
- `timestamp` is an event's key in some kinds and its time in others, and the shared
  `EntityTimeSeriesDAO` ranks "latest" by it for every table;
- pipeline and ingestion pipeline runs have no retention, so the shared table grows without
  bound and a migration that touches it pays for every kind in it.

## Decision
Every kind of time series follows one contract:
- **Its own table**, holding that kind only. A migration never rewrites a table that holds other
  kinds.
- **Owner by id.** The owning entity's id, never its FQN. A kind with no owning entity uses a
  stable key of its own. On MySQL the owner id column takes the character set and collation of the
  owner table's `id`, set by the migration that creates the table while it is still empty: MySQL
  refuses to compare two columns with different collations, and an install keeps on its entity
  tables the collation its database had when it was first set up (`PipelineRunIdCollationAlignment`).
- **A primary key** on the event's real key, for example `(pipelineId, timestamp)`.
- **A wall-clock time column**, the time ordering, date ranges and retention use, separate from any
  key a source chooses.
- **The API document as JSON, with typed columns the database derives from it** for what queries
  filter, sort or join on. The JSON stays the only source of truth.
- **A declared lifetime.** Its record states how rows leave the table: either a retention period
  the Data Retention app enforces, deleting by the wall-clock time, never by the key; or kept for
  the owner's lifetime and deleted with the owner. Pipeline runs are kept for the owner's
  lifetime.
- **Its own DAO** with only the queries that kind needs; "latest" is defined there. Mechanics
  several kinds share (keyset paging on time and key, batched deletes) become shared helpers when a
  second kind needs them, never a base interface every table must satisfy.

Kinds move into the contract one at a time, each in a complete change: its table, its move
migration (batched, resumable, reading only that kind's rows), its DAO and its lifetime. Pipeline
runs are the first. The rest of `entity_extension_time_series` keeps its current shape until its
kinds move out; the table is dropped once it is empty. The tables already split out adopt the
contract when they are next changed.

## Consequences
- One kind's growth, indexes and migrations never cost another kind.
- `EntityTimeSeriesDAO` shrinks as kinds leave and is not extended for new kinds.
- A new time-series kind is reviewed against this list; a table that needs another shape records
  why in its own record.
- Revisit if a kind is still too large after retention, which is when time-based partitioning
  earns its complexity on MySQL and PostgreSQL.

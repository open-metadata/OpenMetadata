# MCP returns an asset's source lifecycle times, and search can filter on them

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial) · v2 2026-12-18 (`lifeCycle.updated` withheld when metadata
  ingestion runs incrementally)
- **Deciders:** Vishnu Jain
- **Guard:** `SearchMetadataCleanTest#aTableHitSaysWhenItsDataLastChangedAtTheSource`,
  `GetEntityToolTest#sourceLifeCycleIsReturned`,
  `LifeCycleIndexMappingTest`,
  `LifeCycleSearchIT#staleAndUnreportedTablesAreFoundByTheDocumentedFilters`,
  `IncrementalLifeCycleTest`
- **Related:** #39413, ADR:2026-10-29-search-metadata-hits-show-their-place-in-a-hierarchy

## Context
`lifeCycle.updated` is when an asset's data last changed at the source (for BigQuery,
`storage_last_modified_time` or the latest DML in the job history), read on each ingestion run.
The UI shows it as "Updated at source". Over MCP, `get_entity_details` always stripped it and
`search_metadata` returned it only when the caller named it in `fields`, so an agent asked "when was
this table last updated?" answered with `updatedAt`, which is the metadata change time in
OpenMetadata. Most indices mapped `lifeCycle` as `dynamic: false` with no properties, so a `range`
clause on its timestamps matched nothing and "tables not updated in 30 days" could not be asked.
Others left it out or mapped it dynamically; there a timestamp lands as `long`, and a `now-30d`
range fails that shard while the search still answers 200 with the remaining shards.

## Decision
- `get_entity_details` returns `lifeCycle`, and `search_metadata` returns it by default on every hit
  that has one. Each stage keeps its epoch-millis `timestamp` and gains `utc`, the same instant as
  ISO-8601 text, because an agent converting millis by hand gets the date wrong (the reason
  certification expiry is also returned as a date). `accessedBy` is returned as its FQN, like every
  other reference.
- `LifeCycleIndexMapping` adds `lifeCycle.{created,updated,accessed}.timestamp` as `date` to
  every index mapping as it is read, in `SearchRepository` (create, `migrate`, templates, recreate)
  and in `IndexMappingVersionTracker` (the drift hash). It runs before and independently of
  `SearchIndexSettings.harden`, so turning field hardening off does not drop it. A `lifeCycle` the
  mapping does not declare is added as `dynamic: false`, so `accessedBy` and `accessedByAProcess`
  stay unindexed; a declared one keeps its settings, and a declared timestamp type is never
  overwritten.
- It is declared in code rather than in the mapping files: about 130 files (every index, every
  language) would need the same block, and the language copies had already drifted (topic jp/ko/zh
  had no `lifeCycle`, the drive indices none in any language).
- The `search_metadata` descriptions tell the agent which time means what, give the `range` clause
  (`now-30d`) for stale assets, and say that assets with no `lifeCycle.updated` are not matched,
  with the `must_not exists` clause that lists them.

## Consequences
- A hit grows by one small object only where the source reports lifecycle times.
- `migrate` adds the `date` fields to existing indices in place (`SearchRepository.updateIndexes`),
  so documents written after it are filterable. Documents indexed before it keep the timestamps in
  `_source` only: a `range` misses them and `must_not exists` lists them as having none until a
  reindex. The reindex picks the change up on its own: the drift hash includes the injected
  fields.
- An index that already mapped a timestamp dynamically as `long` (only possible where `lifeCycle`
  was undeclared or dynamic, such as mcpServer, and only if a document there carried it) rejects
  the in-place update, and `migrate` only logs that. That index must be recreated by a reindex
  before a range works on it.
- The mapping files do not show these fields, the same as the `embedding` field `fingerprint`
  implies; read this record or `LifeCycleIndexMapping` before looking for them there. A new index
  gets them without any change.
- A view may have no `lifeCycle.updated` of its own. The agent reads it from the view's upstream
  tables through lineage; a tool that does that walk itself would be a separate change.

## Amendment: 2026-12-18, withheld when metadata ingestion runs incrementally

An incremental metadata run reads only the tables whose definition changed (for example BigQuery
audit-log table events, Snowflake `LAST_DDL`, Redshift DDL history). A table whose data changed but whose definition
did not is skipped, so its `lifeCycle.updated` keeps the time from the last run that read it. A
customer running incremental ingestion found the times out of date and asked for them to be hidden
until incremental runs refresh them; the 2.0 and 2.1 entity headers no longer show the field.

- For a table whose database service has an enabled metadata ingestion with `incremental.enabled`,
  `get_entity_details` and `search_metadata` drop `lifeCycle.updated` (and `lifeCycle` when nothing
  is left), and add a top-level `lifeCycleNote` naming those services. Other services, and
  `created` and `accessed`, are unchanged.
- Withheld rather than returned with a warning: an agent can repeat a stale time without the
  caveat, and a user cannot tell it apart from a real one. The note tells the agent not to answer
  with `updatedAt` instead, which was the original failure this record fixed.
- A `range` filter on `lifeCycle.updated.timestamp` still runs on the indexed time, so it can still
  return those tables. Dropping hits would break `totalFound` and paging, so the note and the
  `queryFilter` description say the filter is not reliable for the services it names.
- It can withhold a time that is correct: an incremental pipeline runs in full when it has no
  successful run inside its lookback window, and the Usage Agent can move the time forward from
  DML in the query history.
- The check reads the service's pipelines without the caller's permissions. It reveals only that a
  service the caller already sees in the response extracts incrementally. Each distinct service in a
  response costs one service read plus one read per pipeline.
- A pipeline whose stored config no longer reads (an enum value this version does not know) counts as
  not incremental and is logged, so one bad pipeline cannot fail every search over its service.
- It covers these two tools only. A tool that builds hits with `SearchMetadataTool.cleanSearchResult`
  must call `IncrementalLifeCycle.withholdFromSearch` on its response itself. The knowledge graph
  (`sparql_query`, and tools built on it) still carries `lifecycleUpdated`.
- Remove this once incremental runs refresh `lifeCycle.updated` for every table.

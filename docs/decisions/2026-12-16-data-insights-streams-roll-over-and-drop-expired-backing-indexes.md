# Data Insights streams roll over and drop expired backing indexes, without ISM or ILM

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `DataAssetsRetentionPlannerTest`, `DataAssetsStreamLifecycleTest`,
  `DataInsightsStreamLifecycleIT`
- **Related:** open-metadata/OpenMetadata#21019, open-metadata/OpenMetadata#40634

## Context

Data Insights keeps one data stream per entity type (`di-data-assets-<type>`). Each run deletes its
own window and everything older than the retention (90 days by default) with `delete_by_query`,
then writes about one document per entity. Nothing ever rolled a stream over, so each lived in a
single backing index forever, and `delete_by_query` only marks documents deleted: the disk comes
back when Lucene merges the segments, which an index that has stopped receiving writes never does.
Every run also deletes and re-adds a day of documents. One cluster's Data Insights indexes kept
growing until a node ran short of disk.

An ISM policy (OpenSearch) and an ILM policy (Elasticsearch) did this until 1.7.1 and were removed
(#21019). Creating policies needs privileges that managed clusters with fine-grained access
control often withhold, a retention change had to be pushed into every index's policy, and age-based
deletion is wrong for backfilled documents, which carry old timestamps.

## Decision

**OM manages the lifecycle itself, with core APIs only.** Before a run cleans a stream, a pure
`DataAssetsRetentionPlanner` decides from the stream's backing indexes, and
`DataAssetsStreamLifecycle` applies the plan:

- **Delete** a sealed (non-write) backing index that is empty, or whose newest `@timestamp` is past
  the retention. Never the write index.
- **Roll over** the write index once it is a quarter of the retention old (at least 7 days) and has
  512 MB of primary data, or whenever it reaches 30 GB. Small streams are left alone, so they do not
  add shards.
- **Expunge** the deleted documents (`_forcemerge?only_expunge_deletes=true`) of a sealed index
  kept, once they are a quarter of its documents.

The inputs come from `_data_stream`, one `_cat/indices` call on the stream, and one aggregation of the newest `@timestamp` per backing index. That aggregation decides what
is deleted, so a search that timed out or missed shards is rejected and the run plans nothing. A retention change therefore applies on the next run. A
retention of zero deletes nothing by age. An index that reports no document count is never judged
empty. A stream that does not exist, or a cluster that refuses any of these calls, logs a warning
and the run goes on with the retention deletes, as before.

The existing `delete_by_query` retention and window deletes stay: they give day precision, and
they reach documents a backfill wrote into a newer backing index.

## Consequences

The first run after the upgrade rolls over a large legacy index. From then on, whole expired
indexes are dropped and their disk returns at once, and kept indexes no longer carry their deleted
documents. A cluster that cannot run these calls behaves as before.

A leftover ISM or ILM policy from before 1.7.1 is not removed by this change.

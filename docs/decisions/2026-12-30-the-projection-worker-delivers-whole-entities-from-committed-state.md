# The projection worker delivers whole entities from committed state, alongside the live writes

- **Status:** Accepted
- **Revisions:** v1 2026-12-30 (initial) · v2 2027-01-02 (pipeline runs in rebuilt documents; tag
  identity in the graph)
- **Deciders:** Sriharsha Chintalapani, Mohit Yadav
- **Guard:** `ProjectionWorkerIT`, `ProjectionBackoffTest`, `ProjectionCaptureCoverageTest`,
  `SearchIndexFactoryTest`, `RdfEntityWritePlannerTest`
- **Related:** #35560, ADR:2026-10-07-projection-capture-records-facts-in-the-writing-transaction,
  `docs/plans/2026-10-06-database-search-indexing-design.md`

## Context

The capture journal records which entities each commit changed, in the writing transaction. Until
something reads it, a search or RDF write lost to a crash, an outage or a failed bulk request stays
lost until the next reindex.

## Decision

- With `projectionJournal.enabled`, every server runs a worker. It expands each fact into the
  entities it can change and marks them dirty in `metadata_projection_work`, committing each page
  of a large expansion with its cursor, then delivers dirty entities. Claims are leased and taken
  with `SKIP LOCKED`, so servers split the work and a dead server's claims pass to the others.
- Delivery reads current database state after its claim. Search receives complete documents built
  as a reindex builds them, with no scripted propagation. An entity that no longer exists or is no
  longer searchable is removed. A commit after the claim marks the entity dirty again, so the last
  delivery carries the last commit.
- RDF deliveries are enqueued on the durable live RDF queue, whose single ordered writer refreshes
  each entity from its current state. Writing the graph directly raced that writer, blocked on
  maintenance pauses and marked the projection degraded for failures the journal retries itself.
- A journal refresh of a tag or glossary term can land after the refresh of an asset tagged with
  it. An asset's projection states each tag's `om:tagFQN` and `om:tagSource` on the tag's URI, and
  a tag's write replaces every literal on that URI, so tag and glossary-term projections state both
  themselves. Before, re-projecting a tag removed its assets' match by FQN until each asset was
  projected again, with or without the journal.
- Fields a document builder does not produce are lost on a whole-document write. Schemas,
  databases, glossary terms and API collections receive lineage, so their indexes now build
  `upstreamLineage` from the database, for reindexes as well. A context memory's document carries
  its embedding and chunk documents, which its live pipeline keeps or clears by content
  fingerprint, so memories keep only their live search writes. A pipeline's document carries its
  latest run, so `pipelineStatus` is one of its reindex fields. Time-series records are not
  projected.
- The journal runs alongside the live search and RDF writes, which are unchanged; both write.
- A failed delivery retries after a capped, jittered backoff (1 s doubling to 5 minutes, waiting
  50–100% of the step). After `maxDeliveryAttempts` (default 10) the entity is quarantined: it is
  still retried hourly and counted in `om_projection_quarantined_entities`. Nothing is dropped.
- A changed domain, data product or team, and a renamed user, also reach the entities related to
  them by HAS or OWNS, whose documents carry their names. A user's row changes with every sign-in,
  so only its rename fans out.
- Leases and backoff read the database's clock, re-read every minute. Every minute a server purges
  delivered facts older than `retentionHours` (default 24), at most 100 pages of 1000 rows.
- Defaults: poll every 1 s; expand 100 facts and deliver 200 entities per pass; 120 s leases.
  Gauges per target report pending facts, pending and quarantined entities and the oldest pending
  fact's age.

## Consequences

The journal is off by default: turning it on roughly doubles search writes, because every change
is delivered by both paths. It does not reach the descendants that inherit a renamed domain or
owner, the column documents a renamed or removed column leaves behind, or time-series record
documents; the live writes and a reindex keep covering those. Delivering only through the journal,
and skipping writes whose document is already current, are what it would take to turn it on by
default.

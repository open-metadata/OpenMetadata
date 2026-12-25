# Lineage is cached by hop, and the cache follows a change log

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `LineageChangeReaderTest`, `CachedEdgeStoreTest`, `LargeWalksTest`
- **Related:** ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables

## Context

A walk of 1,000 hops asks the database 1,000 questions. A cache makes it 20 times faster, but
several servers write lineage, a graph can have millions of edges, and a job that keeps copies in
step was ruled out.

## Decision

- **The cache holds the neighbours of an asset, not whole graphs or answers.** One entry serves
  every walk that passes the asset, whoever asks, and one write drops two entries. Permissions are
  applied to each walk, never cached.
- **Its size is a share of the heap,** `lineage.cachePercent`, 10 by default. Three quarters are for
  neighbours, one for names. What does not fit is read from the database, so a larger graph is
  slower and never needs more memory. An asset with over 10,000 neighbours is not kept.
- **Every write names the assets it changed in `lineage_change`, in its own transaction.** A read
  first asks the log what is new and drops those entries, so it sees everything that was committed
  when it started, on any server. Reads that arrive together share one question.
- **An id that is missing from the log is looked for again.** Ids are handed out before a
  transaction commits, so a slow write turns up behind ids that were read already. A gap is dropped
  once it is older than any entry, 10 minutes.
- With over 2,000 changes waiting, or 1,000 gaps, everything is dropped instead.
- **A value that changed while it was read is not kept** (`LoadGuard`): a slow read could otherwise
  put back what a change had just dropped.
- One read in 1,000 compares an entry with the tables. A difference clears the cache and raises the
  flag `CACHE_MISSED_A_CHANGE`.
- If the log cannot be read, that request reads the tables.
- Column mappings are not cached. A column passes far fewer edges, and one wide table would take the
  room of thousands of assets.

## Consequences

A read costs one short query more. Nothing runs between reads. The log keeps an hour of changes, and
each hundredth write trims it.

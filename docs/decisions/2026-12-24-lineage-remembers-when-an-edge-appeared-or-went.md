# Lineage remembers when an edge appeared or went

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `PastEdgeStoreTest`, `LineageImpactIT`
- **Related:** ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables

## Context

"What changed since last week?" had no answer: a deleted edge left nothing behind, and a stored
result would be out of date as soon as a connector ran.

## Decision

- **`lineage_edge_history` gets one row when a reason for an edge appears or goes**, in the
  transaction that stores or deletes it. Sending the same lineage again adds nothing. Rows are kept
  for `lineage.historyDays`, 365 by default, and trimmed by later writes.
- **An edge that is deleted and reported again within an hour was never away.** Many connectors
  delete what they reported and report it again in the same run, which would add two rows for every
  edge every day.
- **The past is read by the same walker over another store.** The first change after a date says how
  an edge was on it: one that then appeared was not there, one that then went was. So a comparison
  is the same analysis run twice.
- Only edges between assets are remembered. Columns can be compared between two queries, not two
  dates. An asset that was deleted for good is not named in a comparison.
- **A saved analysis is a question, not a result.** What changed since its owner last looked is
  worked out when they open it, so nothing watches lineage in between.

## Consequences

Lineage from before the upgrade counts as there since its edges say they were created. A connector
that takes longer than an hour between its delete and its report adds rows on each run.

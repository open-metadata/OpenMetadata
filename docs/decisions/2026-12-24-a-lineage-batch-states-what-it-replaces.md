# A lineage batch states what it replaces

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `BulkLineageIT`
- **Related:** ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row, ADR:2026-11-18-lineage-removal-finishes-before-replacement

## Context

A connector that overrides lineage deletes what its source reported and then sends one request for
each edge. A run that stops in between loses lineage, and a reader in between sees none.

## Decision

`PUT /v1/lineage/bulk` takes up to 500 edges and an optional `replaceScope` of a target and a source.

- **The scope is a promise**: these are all the edges the source knows of into the target, or run by
  it when it is a pipeline. What the source reported there before and leaves out is removed. A
  connector leaves the scope out when a lookup failed for the target, and query logs and table-copy
  matching never send one, because they see only part of the picture.
- **Each edge is stored or rejected on its own**, with an HTTP status and a reason. A rejected edge
  keeps what is stored for it, inside the scope too.
- **Edges are stored first, each in its own transaction, and removed last.** A batch that fails on
  the way leaves an edge too many, never one too few. One transaction for the batch would hold the
  locks of many domain pairs at once, taken in the order of the edges, and two batches would
  deadlock.
- **An edge of a batch replaces only the fact it names**, so one batch can report two pipelines
  between the same assets. The single `PUT` still replaces whatever its source said about the pair.

500 small edges take 5 to 10 seconds, which a client can wait for in one response. An edge between
tables of thousands of columns takes up to a second, so a client that sends those uses smaller
batches.

## Consequences

Two batches with the same scope undo each other, so all edges of a target go in one batch. A target
with more than 500 edges from one source cannot use a scope until the limit is raised.

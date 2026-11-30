# Saved failed-row samples retain classification at column removal

- **Status:** Accepted
- **Revisions:** v1 2026-11-18 (initial); v2 2026-11-26 (private mutation baseline)
- **Deciders:** Accepted issue #37485 implementation plan
- **Guard:** FailedRowsSamplePolicyTest and TestCaseResourceIT
- **Related:** #37485; ADR:2026-10-09-bulk-edits-compose-single-entity-writes

## Context

Failed-row values outlive their source columns. Reading them using only current tags can expose a
sensitive value after its column disappears. Freezing sensitivity at upload would prevent an
explicit declassification from taking effect. Query results also include useful outputs such as
`extra_column` and `diffType` that have no table column.

## Decision

Store a private versioned sample envelope in the existing sample extension. It co-locates the
original TableData, table UUID, observed removal sequence and positional source associations.
Additional outputs keep existing masking behavior. Columns use current classification while live;
the first relevant removal after binding preserves the last committed classification. A combined
untag/removal uses the state preceding that request. A removed sensitive nested child conservatively
masks its sampled parent, without capturing sensitivity from unrelated surviving siblings.

Keep immutable normalized removal facts in a table extension. Capture before generic table-tag and
column-tag mutation, in the canonical entity transaction. Synthetic consolidation passes do not
append events, and transaction retries rebuild request-local state. Sample save/read and table
mutation coordinate on the stable table row and read authoritative state after locking. Reject a
stale removal baseline instead of capturing facts for metadata the request did not observe. Bulk
removals use canonical per-entity writes, preserving request order for repeated table names.

Capture the immutable removal baseline at the original mutation read, under the retained table
row lock and before certification presentation filters its labels. It contains table identity,
ordered segmented column paths, datatypes and effective/ancestor sensitivity, without retaining
mutable columns or tags. A named generic mutation carrier transports that private state through
PUT, PATCH, import, batch edits and canonical bulk routing; TableRepository supplies its snapshot
through the normal updater factory. Public entity models and stored record formats stay unchanged.

Keep this first baseline across both updater retries and outer approved-application transaction
replays. The latter owns an invocation-local context outside its replayed callback; approval is
reverified and mutable entities refresh on each attempt without replacing the private baseline.
Queued CSV imports retain their original carrier during batch failure fallback. All existing
full-schema Table imports use canonical updaters and roll back their batch together: a request
with unchanged observed paths can still remove a concurrently added column. Actual bulk Table
writes also use canonical updaters, after the shared sourceHash check skips provably unchanged
requests. Schema path changes veto that skip even when hashes match. Direct deferred Table writes
reject before side effects. The private lifecycle-only deferred entry point used by bulk delete
and restore preserves its existing behavior and checks column-path equality; concurrent JSON
overwrite in those lifecycle operations remains outside this schema-replacement change.
Legacy bare-original Java calls use a conservative pure
snapshot of the supplied projection, never a later raw-label refill. An unchanged original can
therefore remove a source under PII certification, while intervening classification changes still
reject even if the table version did not change. No-removal edits keep their existing behavior.

Retain at most 1,000 path facts and 1 MiB of serialized UTF-8 record data per table. Both limits bound
path and representation overhead; prune complete oldest batches and advance a coverage watermark.
An oversized batch advances that watermark without retaining partial facts. Incomplete coverage
masks identified source positions conservatively; it does not newly mask additional outputs.

The new reader accepts legacy raw TableData and applies current policy plus matching retained
sensitive removal evidence. Once removal coverage has been pruned, restricted legacy reads require
sample replacement because no binding distinguishes a harmless additional output from a previously
protected source. Authorized originals remain available. Malformed or unsupported envelopes fail closed. Upgrade backend nodes
together: old server binaries cannot read the new private envelope. Public APIs and producers retain
the TableData contract; deployment must not serve newly written samples through older binaries.

## Consequences

Authorized reads preserve originals, and ordinary plain or explicitly declassified removals remain
readable. Storage and update work stay table-local, with no sample scan. Retained evidence cannot
reconstruct pre-deployment removals. Legacy matching can overmask colliding labels. This association
does not establish arbitrary SQL provenance, delayed-upload identity across replacement, exact
repeated nested generations, or global ordering with independent glossary/tag/data-model writers.
Those guarantees require a broader producer/catalog protocol.

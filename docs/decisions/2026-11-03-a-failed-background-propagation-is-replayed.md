# A background inherited-field propagation the engine failed is replayed through the search retry queue

- **Status:** Accepted
- **Revisions:** v1 2026-11-03 (initial) · v2 2026-12-10 (a script error is not replayed) · v3 2026-12-14 (a task that skipped documents on version conflicts, or was cancelled, is replayed; what a replay is built from; what is bounded) · v4 2026-12-17 (a change queued on a parent's waiting row joins the change there instead of replacing it) · v5 2026-12-22 (owners and domains of a reconciled level no longer take this path)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `InheritedFieldPropagationCheckTest`, `ElasticSearchChildUpdateStatusTest`, `OpenSearchChildUpdateStatusTest`, `SearchRepositoryBehaviorTest`, `InheritedFieldPropagationRecoveryIT`, `InheritedFieldPropagationConflictIT`, `SearchIndexRetryQueueTest`, `SearchIndexRetryQueueIT`
- **Related:** #31112 (inherited-field propagation runs as a background update-by-query), #40249 (a blank script replayed into the compile-rate limit)

## Context

Since #31112 inherited fields (owners, domains, tags, ...) reach a parent's children through an
update-by-query submitted with `wait_for_completion=false`, so a large child set cannot hold a
connection past `socketTimeoutSecs`. The engine accepts the task and returns its id; the request
returns. If the engine then fails the task — for example `too_many_scroll_contexts_exception` when
concurrent update- and delete-by-query load exhausts the node's open scroll contexts (default 500)
— nothing reads the result: the submission did not throw, so the search retry queue never hears of
it, and the children keep the old value until the next reindex.

## Decision

- Keep the propagation asynchronous. Keep its task id, and read the task's status with short
  `GET _tasks/{id}` calls that do not wait: first after 1 s, then doubling to every 10 s, for at most
  15 minutes. No connection is held between reads; a read that fails is tried again on the next.
- A finished task with an `error`, per-document `failures` or `timed_out` queues the parent with
  `SearchIndexRetryQueue.enqueueWithPropagation(parent, changeDescription, reason)`, the exact change
  that was propagated. The existing retry worker replays it. Version conflicts are not a failure
  (superseded by v3: they make the task incomplete and are replayed the same way).
- Replays are themselves checked. Because a queue entry restarts the worker's attempt count, the
  repairs of one parent are capped at 3 per hour.
- At most 1,000 propagation tasks are checked at once. Past that a new task goes unchecked, so an
  engine failure of that task stays as stale as before this change; this is logged as a warning
  (first occurrence, then every 1,000th) so a cluster that keeps hitting the cap is visible. The cap
  bounds the checker's memory and status reads on a cluster with a burst of propagations.
- Only `SearchRepository.propagateToEntityChildren` is checked; deletes, renames and reference
  rewrites keep their current behaviour.

## Consequences

A failed background propagation now heals within seconds once the engine recovers, instead of
staying stale until a reindex. The cost is one status read per propagation (usually a single read)
and, on failure, one queued replay. A task still running after 15 minutes is logged and left alone.
The staged-index gap during a recreate reindex (propagation reaches the live alias, not the staged
index) is a separate problem this does not address.

## Amendment v2 (2026-12-10): a script error is not replayed

A blank propagation script (#40249) failed to compile on every parent whose displayName was
cleared. Each failure was replayed 3 times, and a failed compile is never cached but still spends
the engine's compile-rate limit (OpenSearch 75 per 5 minutes for `update` scripts; Elasticsearch
150 per 5 minutes shared by every script context). A burst of such parents spent the limit, after
which every uncached propagation script was refused and dropped after its own replays.

- A finished task whose error cause chain holds `script_exception` is not queued: replaying the
  same script on the same documents fails the same way. It is logged once at error level and does
  not count towards the parent's repair cap.
- A compile the engine refused because the limit was spent is still replayed: it succeeds once the
  limit refills. OpenSearch reports it as `circuit_breaking_exception`, Elasticsearch as
  `general_script_exception` caused by `circuit_breaking_exception`, so the chain is classified by
  error type, not by message text or HTTP status.
- A sliced update-by-query whose script fails to compile may never report `completed` (both
  engines, intermittent, more than one slice); the check then reaches its 15-minute deadline and
  logs the outcome as unknown. When it does complete, it is classified as a script error and not
  replayed.

## Amendment v3 (2026-12-14): a task that skipped documents on version conflicts is replayed

The propagation runs with `conflicts=proceed`. A child document written between the task's
snapshot and the task's own write of it — a child edit, or the child's reindex, at the same moment
as the parent change — is counted in `version_conflicts` and left as it was. The concurrent write
does not carry the parent's new value when it touched another field or was built before the
parent's change committed, so such a child may keep the previous inherited value until it is
written again or the index is rebuilt. v1 treated such a task as complete.

### What is replayed

- A finished task with `version_conflicts > 0` is incomplete, on both engines, and is queued for
  replay like a task with `failures` or `timed_out`. So is a task the engine reports as cancelled
  (by an operator, or because its node shut down): both engines report it `completed`.
- One change submits one task per group of child indices that take it alike. Those tasks are
  checked together, and an incomplete change queues one replay, however many of its tasks were
  incomplete.
- A replay is the retry-queue path. The retry worker loads the parent, reindexes from the database
  the entities it contains, breadth first and at most 5,000
  (`SearchIndexRetryWorker.MAX_CASCADE_REINDEX`), refreshes the parent's child indices, reads the
  parent again from the database past the entity caches, and runs the propagation from that read.
  Owners, domains, data products and followers are taken from it and tag changes are reconciled
  against it. The other propagated fields (display name, `disabled`, test suites, a tag's name or
  certification, a page's parent) carry their value in the queued change; such a field is left out
  of the replay when the parent no longer holds the value the queued change set, because a later
  change set it and that change's own propagation writes it. The scripts replace only inherited
  values and leave a child's own value alone.
- The parent can change again between that read and the replay's tasks, and the replay can then
  write the older value over the newer change's. When a replay's tasks finish, the parent's
  `updatedAt` is read again; if it moved, the replay is queued again and built from the parent as
  it is then. A propagation of the change itself is not read again: a later change of the same
  parent submits its own propagation after it.
- Every propagation script compares the fields it touches before and after and sets
  `ctx.op = 'noop'` when nothing changed. A child that already holds the parent's value is not
  written, so it cannot conflict with another task, and a replay writes only the children still
  missing the value (`InheritedFieldPropagationConflictIT`: a replay over 50 tables that all had
  the owner wrote none). The engine reports only the count of skipped documents, not their ids;
  the no-op is what narrows a replay to the stale children.
- Before the replayed propagation, the parent's child indices are refreshed. The worker has just
  reindexed those children, and an update-by-query reads only refreshed documents: without the
  refresh the replay skipped nearly every child it had rewritten as a version conflict (199 of 200
  in one run of `InheritedFieldPropagationConflictIT`) and queued itself again until the cap. A
  refresh that fails is logged as a warning.
- A table change that is not tags-only rewrites its column documents from the table
  (`updateTableColumnsInheritedFields`, or a rebuild). Its propagation then leaves the column
  alias alone: a second update-by-query over the same documents, submitted milliseconds later,
  skipped the ones the first had not refreshed (before this, each owner change of a 200-column
  table in `InheritedFieldPropagationConflictIT` had a column task skip 30 to 125 of them). A replay
  still propagates to the columns.

### The cap, and what is bounded

- The repairs of one change (its parent and the change's `previousVersion`) are capped at 3
  within a one-hour window. Past the cap, one warning names the parent and one more replay is
  scheduled for the end of the window; that replay opens a new window. While a change keeps
  finishing incomplete it is replayed at most 4 times an hour, and its children are stale until
  the first replay that finishes complete. `search.propagation.incomplete` (tagged `origin`:
  `CHANGE` or `REPLAY`) and `search.propagation.capped` count how often this happens.
- Not bounded by this record:
  - The checks, the cap and the scheduled replay are held in memory by each server instance. Each
    instance counts its own repairs; a restart or rolling deploy loses the scheduled replays and
    every task still being checked (up to 15 minutes' worth). Queued replays survive: they are rows
    in the retry queue. A propagation whose check was lost stays stale until its parent changes
    again or the index is rebuilt.
  - A task still running at the 15-minute deadline (at 2,000 documents per second, a parent with
    more than about 1.8M matching children), and a task whose status can no longer be read (its
    node went away), are logged as unknown and not replayed.
  - Past 1,000 propagations being checked at once, a new one goes unchecked (logged).
  - The retry queue keeps one row per (entity id, FQN) key. Same-key enqueues serialize on that row
    and join the fields of waiting changes. For a shared field the operation with the newer catalog
    `previousVersion` wins (ties take the incoming operation; an omitted version has the model's
    initial value `0.1`, as in a synthetic domain-move replay, and a null version is treated as `0`),
    while tag deltas are combined and
    filtered against the current parent at replay. Joined payloads remember the version per field. If a replay already
    holds the claim, its snapshot stays in use and the row holds the joined payload for the next
    replay. The claim holder releases that payload to the queue when it finishes, or stale
    recovery releases it if the holder stops. A new propagation change replaces a FAILED row.
    Enqueue retries transient database lock failures and counts final failures in
    `search.retry.enqueue_failed`. A downgrade must drain or recover staged rows first: older workers
    do not recover `IN_PROGRESS_REQUEUED`. Older workers can read joined payloads but do not honor
    their per-field version metadata.
  - Two background child writes are still not checked: the column-document update of a table
    (`updateTableColumnsInheritedFields`; its conflicts with the table's own propagation are gone,
    but a concurrent column reindex can still make it skip a column) and the tag update of
    time-series children (`propagateTagChangesToTimeSeriesChildren`). Watching them needs a replay
    that redoes those writes, which the retry worker does not do today.

## Amendment v5 (2026-12-22): owners and domains of a reconciled level take another path
The owners and domains a database service, API service, glossary or drive level passes down are
written by the reconcile of ADR:2026-12-16-inherited-owners-and-domains-in-search-follow-the-nearest-source,
which retries a version conflict instead of skipping the document. This record still covers the
other propagated fields, such as tags and display names, so `InheritedFieldPropagationConflictIT`
now drives tag and display name changes. `InheritedDomainReplayVisibilityIT` guards the reconcile.

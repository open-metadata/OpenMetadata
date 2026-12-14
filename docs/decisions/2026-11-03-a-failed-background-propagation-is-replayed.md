# A background inherited-field propagation the engine failed is replayed through the search retry queue

- **Status:** Accepted
- **Revisions:** v1 2026-11-03 (initial) · v2 2026-12-10 (a script error is not replayed) · v3 2026-12-14 (a task that skipped documents on version conflicts is replayed)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `InheritedFieldPropagationCheckTest`, `ElasticSearchChildUpdateStatusTest`, `OpenSearchChildUpdateStatusTest`, `InheritedFieldPropagationRecoveryIT`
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
parent's change committed, so that child kept the previous inherited value until it was written
again or the index was rebuilt. v1 treated such a task as complete.

- A finished task with `version_conflicts > 0` is incomplete, on both engines, and is queued for
  replay exactly like a task with `failures` or `timed_out`: the same reason list, the same
  repairs cap of 3 per parent.
- The replay is the existing retry-queue path: it reloads the parent from the database, reindexes
  its contained children from the database, and runs the propagation again. Owners, domains, data
  products and followers are taken from the reloaded parent and tag changes are reconciled against
  it, so a newer parent value is not overwritten by an older one; their scripts replace only
  inherited values and leave a child's own value alone. The other propagated fields (display name,
  `disabled`, test suites, a page's parent) are replayed from the queued change, as before.
- Before the replayed propagation, the parent's child indices are refreshed. The worker has just
  reindexed those children, and an update-by-query reads only refreshed documents: without the
  refresh the replay skipped nearly every child it had rewritten as a version conflict (199 of 200
  in `InheritedFieldPropagationConflictIT`) and queued itself again until the cap.
- A replay can itself be incomplete (a child written while it runs), and is checked again. When a
  parent passes the cap, that is logged once, as a warning naming the parent; further incomplete
  tasks for it are logged at debug and not queued. Each queued replay of the same parent, and the
  task that first passes the cap, restarts the cap's one-hour expiry; later incomplete tasks past
  the cap do not, so a parent written to continuously is replayed again an hour after its last
  counted repair.
- The engine reports only the count, not the ids of the skipped documents, so a narrower retry of
  only those documents is not possible from the task result.

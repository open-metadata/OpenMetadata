# Catalog collection reads explicitly opt in to gateway retries

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial) · v2 2026-12-02 (optional count estimates retain their previous retry policy; clarify safety boundaries) · v3 2026-12-02 (2.0 backport preserves streaming discovery and 504-only defaults)
- **Deciders:** stout-yeoman (issue implementation and review)
- **Guard:** `ingestion/tests/unit/test_ometa_client_resilience.py` (`test_registered_catalog_listings_opt_in_to_safe_status_retries`, `test_async_csv_export_does_not_replay_job_creating_get`, `test_direct_job_gets_do_not_gain_502_replays`), `ingestion/tests/unit/observability/profiler/test_entity_fetcher.py` (`test_discovery_recovers_or_reports_incomplete_inventory`)
- **Related:** [#39387](https://github.com/open-metadata/OpenMetadata/issues/39387), [Pipeline status implementation](../../ingestion/src/metadata/workflow/workflow_status_mixin.py), [ADR:2026-11-30-a-write-whose-response-timed-out-is-not-resent](2026-11-30-a-write-whose-response-timed-out-is-not-resent.md)

## Context

A 502 during catalog pagination can interrupt table discovery. Retrying every GET would also replay
operations that create export jobs: HTTP GET alone does not establish that a request is safe to repeat.
The exposed REST client accepts arbitrary paths, and an entity ID string can also contain a path.

## Decision

The OpenMetadata client configures 502 as an additional GET-only response status. Applying this
policy requires explicit per-call `retry_safe_get=True`. Only registered entity collection/count
requests (`list_entities`) and service listings (`list_services`) opt in automatically. Direct
`get`/`get_raw`, entity lookups, and export mixins retain their existing response behavior.

Opted-in requests reuse the existing budget: three retries by default, with 30, 60 and 90 second
waits. Client overrides and per-call zero budgets remain effective. Shared 504 response retries,
transport retries, and the existing terminal status behavior are unchanged. The 2.0 branch does
not add 503 to the default response retry policy.

## Consequences

Catalog discovery can recover without restarting earlier pages. New call sites must establish
read-only route semantics before opting in. Job-creating GETs gain no 502 retries; this decision does
not change their preexisting transport or 504 behavior.

## Amendment

The profiler's optional table-count estimate calls `list_entities` with `retry_safe_get=False`.
A 502 therefore adds no retries or sleep before discovery starts. Actual inventory pages retain
their 502 recovery budget, and shared 504 retries are unchanged. A failed estimate still
reconciles to observed tables after successful discovery.

The 2.0 terminal pipeline status GET/PUT path keeps its existing client retry behavior and
exception handling; it does not opt in to catalog 502 retries. The transport does not resend writes
after a read timeout. `deleteStale` also uses `retries=0` and `sent_once()` so an already-sent request is not
replayed after a dropped connection; failures before a request is sent may still retry.

The 2.0 database fetcher streams one table at a time. If listing fails, it keeps earlier emitted
tables, marks the Table inventory incomplete before yielding the database-scoped failure, and
continues with later databases. The incomplete flag hides the total and ETA for the remainder of
the run while preserving observed counts. Existing filtering and row parsing behavior is retained.

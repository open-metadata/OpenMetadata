# Catalog collection reads explicitly opt in to gateway retries

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** stout-yeoman (issue implementation and review)
- **Guard:** `ingestion/tests/unit/test_ometa_client_resilience.py` (`test_registered_catalog_listings_opt_in_to_safe_status_retries`, `test_async_csv_export_does_not_replay_job_creating_get`, `test_direct_job_gets_do_not_gain_502_replays`)
- **Related:** [#39387](https://github.com/open-metadata/OpenMetadata/issues/39387), ADR:2026-11-20-terminal-ingestion-status-reads-and-writes-retry-transient-failures, ADR:2026-11-30-a-write-whose-response-timed-out-is-not-resent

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
waits. Client overrides and per-call zero budgets remain effective. Shared 503/504 response retries,
transport retries, and the separately bounded terminal status policy are unchanged.

## Consequences

Catalog discovery can recover without restarting earlier pages. New call sites must establish
read-only route semantics before opting in. Job-creating GETs gain no 502 retries; this decision does
not change their preexisting transport or 503/504 behavior.

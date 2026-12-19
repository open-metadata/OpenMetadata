# A profiler definition's timeout overrides the pipeline timeout

- **Status:** Accepted
- **Revisions:** v1 2026-11-29 (initial)
- **Deciders:** Data Quality (OpenMetadata)
- **Guard:** `ingestion/tests/unit/observability/profiler/test_workflow.py`
  (`test_profile_def_timeout_seconds`, `test_profile_def`)
- **Related:** #38716

## Context
`ProfilerDef.timeout_seconds` in the profiler processor config was accepted and documented but
never read: `ProfilerInterface.create` took the timeout only from the pipeline's
`DatabaseServiceProfilerPipeline.timeoutSeconds`. A workflow author who set a timeout on the
profiler definition got the pipeline value, or the 43200-second default, instead.

## Decision
1. The timeout a profiler interface uses is, in order: `ProfilerDef.timeout_seconds` when set,
   else the pipeline's `timeoutSeconds` when set, else 43200 seconds
   (`DEFAULT_PROFILER_TIMEOUT_SECONDS`, the schema default of `timeoutSeconds`).
   `ProfilerInterface.create` is the one place that resolves it.
2. `ProfilerDef` accepts the field as `timeout_seconds` or `timeoutSeconds`, so processor configs
   written in the camelCase of the rest of the workflow JSON work too.
3. The value bounds how long the SQLAlchemy profiler waits for each metric computation
   (`future.result(timeout=...)`). It is not a database query timeout and does not cap the whole
   run.

## Consequences
A single workflow can give one profiler a tighter or looser limit than its pipeline without
editing the pipeline. Code that builds a `ProfilerDef` must not set `timeout_seconds` as a copy of
the pipeline value, since that would hide later pipeline changes. Moving the timeout to the
database driver, or applying it to the whole run, would need a new record.

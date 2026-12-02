# Auto Classification shares one sampler engine per database, owned and disposed by the processor

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** ulixius9
- **Guard:** `test_sampler_processor_opens_one_connection_per_database_across_tables`,
  `test_sampler_processor_evicts_the_least_recently_used_connection` and
  `test_databricks_sampler_sets_the_catalog_once_per_connection` in
  `ingestion/tests/unit/sampler/test_processor.py`
- **Related:** #39521, #39522

## Context
`SamplerProcessor` created a sampler for every table, and each `SQASampler` built its own engine
and disposed its pool in `close()`, so every table opened a new warehouse session. On Databricks
the sampler also built a second engine and ran `USE CATALOG` on every session begin. DEBUG logs
from an ~18k-table Unity Catalog run put this at about 0.5s per table, roughly 2.5h per run.

## Decision
- `SamplerProcessor` keeps at most `MAX_SHARED_CONNECTIONS` (32) connections, one per
  per-database service connection config, keyed by that config's JSON dump (secrets are masked in
  it). It reuses them least-recently-used first, disposes the one it evicts, and disposes the rest
  in `close()`. 32 is a judgment call: a run touches one connection per database it samples,
  usually a handful, and an idle engine holds at most its pool's connections.
- A sampler builds its connection through the `build_connection` classmethod, and the processor
  passes the shared one back as `create(connection=...)`. A sampler that can't share one returns
  `None` and builds its own as before.
- **A sampler disposes only an engine it built.** `SQASampler` records that in `_owns_connection`.
  A subclass that replaces `self.connection` after `super().__init__` sets `_owns_connection = True`,
  as `BigQuerySampler` does for its per-project engine; otherwise its engine is never disposed, or
  a shared one is disposed under the next table.
- Per-connection setup belongs to `build_connection` (an engine `connect` listener), not to
  per-sampler session hooks: the Databricks sampler runs `USE CATALOG` once per DBAPI connection.

## Consequences
Connection setup is paid once per database instead of once per table. Samplers no longer own
their connection's lifetime when the processor supplies it, so a sampler must not leave
per-session state on a pooled connection that the next table would inherit. Revisit the cap if a
single run samples more than 32 databases in an interleaved order, or if per-database configs stop
being stable across tables (the key would then miss every time and the cache would only churn).

# Parallel table classification

Database auto-classification pipelines can opt into concurrent table processing.
Set `source.sourceConfig.config.maxParallelTables` to an integer from 1 through 5.
The default is 1.

```yaml
source:
  type: postgres
  serviceName: warehouse
  sourceConfig:
    config:
      type: AutoClassification
      maxParallelTables: 5
```

Choose the concurrency for the runner and source capacity. The workflow uses the
configured count directly. The operating system enforces the runner's CPU quota.
Increasing the table count can overlap database calls, while retaining more table
samples and opening more connections. The run log reports the worker count.

Parallel mode supports database tables with the built-in `metadata-rest` sink
and `tag-pii-processor`. Other pipeline configurations use serial execution.
Each table worker samples, classifies, and writes its table. Workers share one
spaCy model per configured package in the Python process. Each worker owns its
catalog client and database engine cache. The existing 32-engine cache budget is
divided across workers. An engine can own multiple physical connections.

Worker messages contain a stable field such as `worker=2`. Filtering the run log
by that field shows each worker's messages in emission order, including paired
DEBUG stage timings. Messages from different workers can interleave.

When the workflow is interrupted or a table job raises an unrecoverable error,
it stops admitting tables and asks active workers to skip subsequent workflow
stages. A table already in its sink step can finish both sample and tag writes.
The executor waits for active calls to return before closing worker resources.
Configure driver query deadlines and retain the runner's process termination
policy for blocked native calls. The workflow uses the CLI and managed runner's
existing signal handling.

A model-load failure in parallel mode fails the run. Serial mode retains its
existing model availability behavior. The final run-wide failure policy is under
review before publication.

See ADR:2026-12-14-auto-classification-table-workers.

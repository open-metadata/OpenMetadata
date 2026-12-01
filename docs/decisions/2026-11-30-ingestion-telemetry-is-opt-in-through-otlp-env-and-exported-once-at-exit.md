# Ingestion telemetry is opt-in through the standard OTLP environment and is exported once, at process exit

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** PR author; ingestion maintainers to confirm in review
- **Guard:** `ingestion/tests/unit/utils/test_telemetry.py` (`test_each_signal_is_exported_once_per_process`, `test_service_name_default_does_not_override_env`), `ingestion/tests/unit/utils/test_logger.py` (`TestLogFormat`) and `ingestion/tests/unit/workflow/test_base_workflow.py` (`test_run_metrics_are_recorded_when_status_publishing_fails`)
- **Related:** the GitHub issue linked from the pull request that adds `metadata.utils.telemetry`

## Context

Ingestion agents run as short-lived pods (one Kubernetes CronJob per workflow). Operators who run an
OpenTelemetry collector want each run's outcome as metrics and traces, and want logs a collector can
parse without multiline rules. Three things were not obvious from the code:

- The explicit `force_flush()` that seemed the safe way to export before exit made every metric
  arrive **twice**. The SDK providers also export when they shut down at interpreter exit, and the
  cumulative values are repeated in that second export. It was visible as two rows per metric in the
  collector's backend.
- `Resource.create({service.name: ...})` overrides `OTEL_SERVICE_NAME` and `OTEL_RESOURCE_ATTRIBUTES`,
  so a hard-coded default silently ignored the operator's configuration.
- `metadata` is also imported inside Airflow, which installs its own root handler and formatter first.
  `logging.basicConfig()` leaves such a handler alone, so the import must too.

## Decision

**Configuration is the standard OpenTelemetry environment, nothing bespoke except the log format.**

- Export is on only when one of `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`
  or `OTEL_EXPORTER_OTLP_METRICS_ENDPOINT` is set and `OTEL_SDK_DISABLED` is not `true`.
  `OTEL_EXPORTER_OTLP_PROTOCOL` is `grpc` (default) or `http/protobuf`; any other value disables
  export with a warning. Headers, timeout and sampling are left to the SDK's own variables.
- `openmetadata-ingestion` is the service name only when the SDK found none. `OTEL_SERVICE_NAME` and
  `OTEL_RESOURCE_ATTRIBUTES` always win.
- Telemetry never fails a workflow: a missing SDK (the `otel` extra), an unsupported protocol or an
  exporter that cannot be built logs a warning and the run continues without export.
- `OPENMETADATA_LOG_FORMAT` is `text` (default) or `json`. An unknown value falls back to `text` with
  a warning. When the variable is unset, importing `metadata` does not touch the formatter of an
  existing root handler, so a host application such as Airflow keeps its own format. A JSON record
  is one line with `timestamp` (UTC, milliseconds), `level`, `logger`, `module`, `line`, `message`,
  plus `exception` / `stack` when present and `trace_id` / `span_id` while a span is active. ANSI
  colour codes are stripped from JSON output and kept in `text`. The log stream sent to the
  OpenMetadata server (`StreamableLogHandler`) keeps its text format either way.

**What is emitted.** One span, `workflow.execute`, with `workflow.type`, `openmetadata.pipeline.fqn`
and `openmetadata.pipeline.run_id`. Metrics are recorded once after the workflow finishes, in their
own guarded step of `execute()`'s `finally`, so a failure to publish the status to the server or to
print the summary never drops them:

| Metric | Type | Unit | Attributes |
|---|---|---|---|
| `openmetadata.ingestion.workflow.runs` | counter | `{run}` | `workflow.type`, `workflow.state` |
| `openmetadata.ingestion.workflow.duration` | histogram | `s` | `workflow.type`, `workflow.state` |
| `openmetadata.ingestion.records` | counter | `{record}` | `workflow.type` |
| `openmetadata.ingestion.records.updated` | counter | `{record}` | `workflow.type` |
| `openmetadata.ingestion.failures` | counter | `{record}` | `workflow.type` |
| `openmetadata.ingestion.warnings` | counter | `{record}` | `workflow.type` |

Metric attributes stay low-cardinality on purpose. The pipeline FQN and run id belong on the span, not
on a metric series.

**There is no explicit flush.** The SDK providers export what they hold when the interpreter shuts
down, and that is the single export. Nobody may add `force_flush()` or `shutdown()` to the end of
`BaseWorkflow.execute()` without also changing the temporality, because it would duplicate every
metric again.

## Consequences

- One export per signal per process, with no duplicate rows downstream.
- Nothing is exported if the process is killed (`SIGKILL`, `activeDeadlineSeconds`, OOM) or leaves
  through `os._exit`. A run that never finishes has no span and no metrics. Live progress would need
  observable instruments sampled by the periodic reader, which is a separate decision.
- Spans and metrics arrive after the run ends, so they show no in-progress state. The span carries the
  run's start time and duration; the pod's wall-clock time is slightly longer because process start,
  configuration loading and the shutdown export fall outside `workflow.execute`.
- Renaming a metric, changing its unit, or adding a high-cardinality attribute breaks every dashboard
  and alert built on it, so any of those needs a new record.
- Revisit the no-flush rule if runs are routinely killed before exit, or if delta temporality is
  adopted: with delta, an explicit flush plus the shutdown export would no longer repeat values.

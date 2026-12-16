# Pipeline alerts notify on a run's outcome, not on every write of the run

- **Status:** Accepted
- **Revisions:** v1 2026-12-14 (initial)
- **Deciders:** manerow
- **Guard:** `RepeatedPipelineOutcomeTest`,
  `PipelineResourceIT#put_pipelineStatus_failedRunGainingItsTimesDoesNotAlertAgain_200_OK`
- **Related:** #31782, #32181, #40444,
  ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time

## Context
Connectors re-send their latest runs on every ingestion (Airflow: the last `numberOfStatus`, 10 by
default) and fill in details as they learn them: start and end times, task times, error text,
OpenLineage steps. #32181 stopped a re-send that is identical to the stored run from writing
anything or emitting an event. Any other difference still wrote the run and emitted an event, and a
pipeline-status alert matches the run's current status, so a failed run whose details changed
notified again. When the Airflow connectors started sending a run's `startTime` and `endTime`,
every recent failed run would have notified again on the first ingestion after the upgrade.

## Decision
- Notification and observability alerts drop a pipeline run event that brings no new outcome: the
  event's old and new values are the same run (same `timestamp`), in the same `executionStatus`,
  and the run did not start again after it ended (its new `startTime` is not later than its old
  end, read as for the staleness cut-off: `endTime`, else the latest task time).
- The check runs before the alert's rules, like the staleness cut-off of #32181: an EXCLUDE rule
  compiles to `!(condition)`, so a rule-level check would deliver exactly the repeats it drops.
- Custom and governance-workflow subscriptions still receive every event. The write path is
  unchanged: a run that differs from the stored one is stored and emits its event, so webhooks,
  the activity feed and search see every change.
- Delivery and alert diagnostics share one filter (`AlertMatching.alertFilter`).
- An event whose values cannot be read is delivered.

## Consequences
- An alert notifies once per run outcome: a run seen for the first time, a status change, or a
  rerun of the same key that started after the run had ended.
- A rerun that fails again under the same key, seen only as failed to failed, notifies again when
  its new start is later than its old end. The start is the `startTime` the connector sends, else
  the earliest task start the server fills in, so a full rerun notifies whichever the connector. A
  partial rerun that keeps the earlier start times of the tasks it did not rerun, from a connector
  that sends no `startTime`, notifies once, as does a rerun sent with no start or task times.
- Revisit if alerts need to notify on other run changes, such as a different failing task in a
  run that stays failed.

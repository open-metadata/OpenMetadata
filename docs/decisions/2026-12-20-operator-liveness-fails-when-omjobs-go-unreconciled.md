# The operator's liveness fails when an OMJob or CronOMJob goes unreconciled past a grace period

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `ReconcileProgressCheckTest`, `HealthCheckServiceTest`, `OperatorConfigTest` (openmetadata-k8s-operator)
- **Related:** #40494

## Context

`/health` answered 200 whenever the process was up, and the Helm chart, when its probes are
enabled, points the operator's liveness probe at it. On 2.0.5 the OMJob controller stopped handling new OMJobs for about 28 hours
while the process kept running: no new OMJob got a status or a pod, nothing logged at WARN, and no
ingestion ran until someone restarted the deployment. JOSDK's own view of its event sources is not
used as the signal, because the incident is the case where the SDK's view and the API server
disagreed.

## Decision

- Both reconcilers write a status on their first pass, and the CRDs declare a status subresource,
  so an OMJob or CronOMJob without a status was never reconciled. A background thread lists both
  kinds from the API server every `PROGRESS_CHECK_INTERVAL_SECONDS` (default 30), 500 per page, in
  the watched namespaces or in all of them when `WATCH_NAMESPACES` is unset. `/health` returns 503
  while any resource not being deleted has had no status for longer than `PROGRESS_GRACE_SECONDS`
  (default 300). The handler reads the last result and never calls the API itself.
- The grace counts from the later of the resource's creation and the operator's start, so
  resources already waiting without a status at boot get the whole grace from the start.
- A listing that fails with a client error (API unreachable, 403, 404, timeout) leaves `/health` at
  200 and counts `omjob_operator_progress_check_failures_total`; other namespaces are still
  evaluated, so a forbidden namespace does not hide a stall in another. A restart does not bring
  the API back, and `/ready` already reports that case. Any other exception ends the check, and
  `/health` then answers 503 so the check cannot stop silently.
- 300 s is ten times `REQUEUE_DELAY_SECONDS` and leaves room for a backlog, since a first pass is
  one pod create. With the chart's probe (period 30 s, failure threshold 3), a stalled operator
  restarts about 7 minutes after the first resource it fails to pick up was created.
  `PROGRESS_GRACE_SECONDS=0` turns the check off; a negative grace or a non-positive interval
  falls back to the default.

## Consequences

- A stalled operator restarts on its own where the chart's probes are enabled
  (`omjobOperator.healthCheck.enabled`), and `omjob_operator_unreconciled_resources` lets
  operators alert on the same condition either way.
- An operator that is healthy but slower than the grace restarts; raise `PROGRESS_GRACE_SECONDS`
  there. The likely case: nothing deletes finished OMJobs while their pipeline exists (only their
  pods expire, and the CronOMJob history limits are not enforced), and every start reconciles each
  kept OMJob again. With a very large history that pass can hold a new OMJob past the grace, and
  the restart repeats it. At about three API calls per finished OMJob past its TTL and five
  reconcile threads, the default grace is exceeded only at tens of thousands of them per operator.
  Bounding that history removes the risk.
- Each check lists every kept OMJob and CronOMJob in full, so its cost grows with the same history;
  `PROGRESS_CHECK_INTERVAL_SECONDS` trades that against how soon a stall is seen.
- A resource stuck after its first status (RUNNING forever) is not detected; that needs a
  different signal.
- The chart points readiness at `/health` too, so a stalled operator also goes unready. Nothing
  routes traffic to it; pointing readiness at `/ready` is a chart change.
- Only one replica may run the check. If leader election is added, a standby must skip it, or it
  would flag every new resource.
- Revisit if a reconciler stops writing a status on its first pass, since the signal depends on it.

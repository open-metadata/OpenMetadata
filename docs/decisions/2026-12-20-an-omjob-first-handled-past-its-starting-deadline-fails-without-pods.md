# An OMJob first handled past its starting deadline fails without creating pods

- **Status:** Accepted
- **Revisions:** v1 2026-12-20 (initial)
- **Deciders:** Proposed in the pull request for #40496, for maintainer review
- **Guard:** `OMJobReconcilerStartingDeadlineTest`, `CronOMJobReconcilerTest`,
  `WireFormatTest.modelsSerializeExactlyTheFieldsTheCrdsDeclare` (openmetadata-k8s-operator)
- **Related:** #40496, #40494, ADR:2026-11-30-the-omjob-crds-live-in-the-operator-module

## Context

`CronOMJob.spec.startingDeadlineSeconds` bounds only how late the CronOMJob controller may
create an OMJob. Once the OMJob exists, the OMJob controller started its main pod whenever it
first saw it. After an operator outage or a stalled controller, every scheduled OMJob created in
the meantime started at once on recovery, hours late and mostly redundant, and each one then ran
an exit handler pod too.

## Decision

- `OMJob.spec.startingDeadlineSeconds` (integer, optional) is the number of seconds after the
  OMJob's `metadata.creationTimestamp` within which the operator must first handle it.
- An OMJob in `Pending` with no main pod, handled later than that, moves to `Failed` with a
  status message starting `MissedStartDeadline` and a `MissedStartDeadline` warning event. It
  creates no main pod and no exit handler pod.
- An OMJob whose main pod already exists is never failed for its deadline: it has started.
- Unset or `0` means no deadline, so OMJobs the server creates for a run started by hand behave
  as before. A creation time the operator cannot read also means no deadline.
- A scheduled OMJob takes the deadline of its CronOMJob's `omJobSpec` template when the template
  sets one, and the CronOMJob's own `startingDeadlineSeconds` otherwise, so a late run counts as
  missed whichever controller was late.

## Consequences

- Recovery after an outage starts only the OMJobs still inside their deadline; the next schedule
  tick runs the rest.
- The field is new in both CRDs. With an older chart CRD that does not declare it, the API server
  prunes it when the CronOMJob controller creates the OMJob, and the OMJob runs with no deadline,
  as before. The deadline takes effect once the chart release carrying these CRDs is installed.
- The deadline is measured from the OMJob's creation, not from the CronOMJob's schedule time; the
  CronOMJob controller already checks the schedule time before it creates the OMJob.

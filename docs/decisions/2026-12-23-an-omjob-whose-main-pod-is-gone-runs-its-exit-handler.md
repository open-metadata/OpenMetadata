# An OMJob whose main pod is gone runs its exit handler

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Fazal Singh Bhinder
- **Guard:** `OMJobReconcilerMissingMainPodTest`
- **Related:** open-metadata/OpenMetadata#40923, open-metadata/OpenMetadata#41594

## Context

An ingestion run reports its own end from the main pod. When that pod is evicted, lost with its node
or deleted, only the exit handler can still report it. The operator used to move such an OMJob
straight to `Failed`, a terminal phase, so the exit handler never ran and the run stayed `running` in
OpenMetadata.

The operator's pod lookup returns nothing both when the pod does not exist and when the request to
Kubernetes fails. Running the exit handler in the second case would mark a healthy run as failed.

## Decision

- A `Running` OMJob whose main pod is confirmed gone moves to `ExitHandlerRunning`, not to `Failed`.
- Only a lookup of the pod by name that Kubernetes answers with "not found" confirms it. A failed
  request confirms nothing: the OMJob stays `Running` and is checked again at the next poll.
- With no main pod exit code, the operator passes `pipelineStatus=failed` to the exit handler.
- `exit_handler.py` never overwrites a final status the run already reported.

## Consequences

- A run whose worker disappears ends as `failed` in OpenMetadata without a manual kill.
- The OMJob's own final phase follows the exit handler's exit code, as it does when the main pod
  crashes. The `MainPodNotFound` event keeps the cause visible.
- While Kubernetes does not answer, the OMJob stays `Running`.
- This covers OMJobs only. Native Kubernetes Jobs have no exit handler.

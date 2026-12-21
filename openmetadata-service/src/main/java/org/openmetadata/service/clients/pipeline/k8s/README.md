K8s Pipeline Client + OMJob Operator Logic Flow
================================================

This document describes how `K8sPipelineClient` drives ingestion pipelines on Kubernetes and how
the `openmetadata-k8s-operator` custom resources (OMJob/CronOMJob) execute them.

High-Level Components
---------------------
- K8sPipelineClient (server side)
  - Builds the workflow config, which carries the OpenMetadata server connection.
  - Creates the Secrets the pods read that config from.
  - Creates Jobs, CronJobs, OMJobs, or CronOMJobs depending on configuration.
- OMJob Operator (custom controller)
  - Reconciles OMJob: runs main pod, then exit handler pod.
  - Reconciles CronOMJob: schedules OMJobs based on cron schedule.

Deployment Flow (deployPipeline)
--------------------------------
1. Build workflow config (`WorkflowConfigBuilder`).
   - Ensures OpenMetadata server connection exists.
   - If missing, creates a default connection from server config and ingestion-bot JWT.
2. Create or update a Secret:
   - Name: `om-secret-<pipelineName>`
   - Data key: `config` (workflow YAML string)
3. If the pipeline has a schedule:
   - If `useOMJobOperator = true`: create/update a `CronOMJob` custom resource.
   - Else: create/update a native Kubernetes `CronJob`.
4. If the pipeline has no schedule:
   - Ensure any existing CronJob/CronOMJob for that pipeline is deleted.
5. If an earlier release left an `om-config-<pipelineName>` ConfigMap, delete it unless an unfinished Job or OMJob of
   the pipeline still references it (a run an earlier release started). Best effort: never fails the deploy.
   `LegacyConfigMapCleanup` does this, and goes in the release after the one that moved the config into Secrets.
6. On failure, rollback any newly-created resources (Secret, CronJob/CronOMJob).

Secrets: role and usage
-----------------------
- Purpose: the workflow config carries the OpenMetadata server connection, so it is kept in a
  Secret and every pod reads it with `valueFrom.secretKeyRef`. No ConfigMap, Job, CronJob, OMJob or CronOMJob spec
  holds it (ADR:2026-12-02-kubernetes-pipeline-pods-read-their-config-from-a-secret).
- Scheduled runs: one Secret per pipeline named `om-secret-<pipelineName>` with key `config`, written on each deploy,
  so every scheduled run reads the latest config.
- One-off runs (on-demand ingestion runs, automation workflows, applications): one Secret per run, named after its
  Job or OMJob, with key `config`, holding that run's config (with its overrides). The run owns it through an
  `ownerReference`, so Kubernetes deletes it with the run (a Job after its TTL or when killed; an OMJob when killed
  or when its pipeline is deleted). `RunLauncher` starts every run of either kind the same way, so no pod of the run
  is created before its Secret exists: the Secret first, unowned; then the Job or OMJob; then the run adopts the
  Secret (its `ownerReferences` are patched in). If a step fails, what was created is deleted and the trigger fails.
  Deleting the pipeline deletes every Secret labelled with it.
- Every run Secret is labelled `openmetadata.org/run-config=true`. A server that stops between the steps leaves an
  unowned run Secret; `RunSecrets.sweep()` deletes those older than ten minutes, at server start and on deploy (at
  most once every ten minutes), whatever the run was for.
- OMJob/CronOMJob: the operator copies the env var, `secretKeyRef` included, into the pod spec; the kubelet resolves it
  when the pod starts.
- Upgrading: `deploy-pipelines` after `migrate` rewrites each pipeline's Secret and CronJob/CronOMJob and deletes its
  old ConfigMap, or leaves it to the next deploy while one of its runs is in flight.

SERDE between K8s API and operators
-----------------------------------
- K8sPipelineClient builds Java objects (Jobs, CronJobs, OMJobs) and serializes them to the Kubernetes API.
- The operator (for OMJob/CronOMJob) deserializes those custom resources, reconciles desired state, and then re-serializes
  core K8s resources (Pods/Jobs) back to the API.
- For scheduled OMJobs, the operator performs a second SERDE pass: it reads the CronOMJob template, materializes a new
  OMJob with a concrete `pipelineRunId`, then writes it to the API so it can be reconciled like a normal OMJob.

On-Demand Execution Flow (runPipeline)
--------------------------------------
1. Generate a run ID and job name.
2. Create the run's Secret holding `config`, with the run's labels, the run-config label and no owner.
3. Create the run: with `useOMJobOperator = true`, an `OMJob` custom resource with
   - Main pod spec: `python main.py` with env vars including `config`.
   - Exit handler pod spec: `python exit_handler.py` with minimal env.

   Otherwise a native Kubernetes `Job` with a single container running `python main.py`.
4. Patch the Secret's `ownerReferences` to the run.
5. If a step fails, delete what was created and fail the trigger.
6. Return the run ID and job name.

Scheduled Execution Flow
------------------------
Native CronJob path (`useOMJobOperator = false`)
- `CronJob` spec runs a Job template that:
  - Runs `python main.py`.
  - Pulls `config` from the pipeline Secret via `valueFrom.secretKeyRef`.
  - Uses the pipeline labels and optional annotations.

Custom CronOMJob path (`useOMJobOperator = true`)
- `K8sPipelineClient` creates a `CronOMJob` custom resource with:
  - `spec.schedule`, `timeZone`, `startingDeadlineSeconds`, and history limits.
  - `spec.omJobSpec` template for OMJob execution.
  - `pipelineRunId` env var set to placeholder `{{ omjob.uid }}`.
- `CronOMJobReconciler`:
  1. Parses cron schedule and computes last/next execution time.
  2. Skips when suspended or outside starting deadline.
  3. Builds a new `OMJob` per schedule:
     - Copies pod specs and env vars.
     - Replaces `pipelineRunId={{ omjob.uid }}` with a real UUID.
  4. Creates the `OMJob` and updates `lastScheduleTime` and `lastOMJobName`.

OMJob Execution Flow (Operator)
-------------------------------
OMJob is a two-stage execution:
1. PENDING
   - Create main pod if missing.
   - Record main pod name in status.
2. RUNNING
   - Watch main pod until completion.
   - Capture exit code and transition to EXIT_HANDLER_RUNNING.
3. EXIT_HANDLER_RUNNING
   - Create exit handler pod (runs `exit_handler.py`).
   - Inject `pipelineStatus` env var based on main pod exit code.
4. SUCCEEDED / FAILED
   - Terminal states.
   - Optional pod cleanup after TTL expiration.

Labeling and Selection
----------------------
K8sPipelineClient labels all pipeline resources with:
- `app.kubernetes.io/name = openmetadata`
- `app.kubernetes.io/component = ingestion`
- `app.kubernetes.io/managed-by = openmetadata`
- `app.kubernetes.io/pipeline = <sanitized pipeline name>`
- `app.kubernetes.io/pipeline-type = <pipeline type>`
- `app.kubernetes.io/run-id = <run id>` (for non-scheduled runs)

The OMJob operator adds the labels it uses to find and clean up its pods:
- `omjob.pipelines.openmetadata.org/name`
- `omjob.pipelines.openmetadata.org/pod-type` (`main` or `exit-handler`)

These two always carry the operator's values. The labels above are copied onto the pods as they
are, so the pods keep `app.kubernetes.io/managed-by = openmetadata`.

The `podLabels` and `podAnnotations` parameters (comma-separated `key=value` pairs) are added to
every resource the client creates: Jobs, CronJobs, OMJobs, CronOMJobs, Secrets and pod templates. The built-in labels above win on a key clash. This is how a GitOps controller such
as ArgoCD can be made to track the spawned resources, for example with
`podLabels: app.kubernetes.io/instance=<argocd-app>` and
`podAnnotations: argocd.argoproj.io/compare-options=IgnoreExtraneous,argocd.argoproj.io/sync-options=Prune=false`.

Logs, Status, and Control
-------------------------
- Logs: the server reads the most recent pod with `app.kubernetes.io/pipeline=<name>`.
  - Prefers OMJob "main" pod label if present.
- Toggle ingestion:
  - CronJob path: updates `spec.suspend`.
  - CronOMJob path: updates `spec.suspend` via custom object.
- Kill ingestion: deletes every run of the pipeline that has not finished, one whose pod has not started included, with
  Background propagation, so their pods and run Secrets go with them. Finished runs are left to their TTL. A listing
  that fails fails the kill.
  - CronJob path: the Jobs without a true Complete or Failed condition.
  - OMJob path: the OMJobs not in a terminal phase (Succeeded, Failed).
- Delete pipeline: deletes the schedule first, which could otherwise start a run in between, then the runs (Jobs
  always, OMJobs on the OMJob path), the Secrets and any earlier release's ConfigMap.

The useOMJobOperator setting is read once: the client builds a `JobRunKind` or an `OMJobRunKind` and goes through it
to start, schedule, toggle, kill and delete runs.
- Queue status: uses Kubernetes Jobs to detect queued runs (not OMJob CRs).

Configuration Notes
-------------------
- `skipInit=true` disables K8s client initialization (test-only).
- `startingDeadlineSeconds` defaults to 60 to avoid CronJob catch-up.
- Resource requests/limits, node selectors, image pull secrets, and annotations
  are applied to pod specs from config.

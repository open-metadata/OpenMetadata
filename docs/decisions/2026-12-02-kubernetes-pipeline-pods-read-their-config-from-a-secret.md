# Kubernetes pipeline pods read their workflow config from a Secret

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial); v2 2026-12-21 (an unanswered create is read back; both
  run kinds keep the old ConfigMap, also when they cannot be listed); v3 2026-12-21 (a kill stops
  every run that has not finished)
- **Deciders:** Adrià Manero
- **Guard:** `K8sPipelineClientTest` (`testDeployedConfigLivesOnlyInThePipelineSecret`,
  `testRunPipelineReadsItsConfigFromASecretTheJobOwns`,
  `testAutomationAndApplicationJobsReadTheirConfigFromASecretTheJobOwns`,
  `testRunPipelineStartsTheJobOnlyOnceItsSecretExists`,
  `testRunPipelineDeletesTheJobWhenItCannotBeResumed`,
  `testRunPipelineWithOMJobOperatorStartsTheOMJobOnlyOnceItsSecretExists`,
  `testRunPipelineWithOMJobOperatorDeletesTheRunWhenItsSecretCannotBeOwned`,
  `testRunPipelineWithOMJobOperatorCreatesMainAndExitPods`,
  `testBuildCronOMJobReadsConfigFromThePipelineSecret`,
  `testDeployKeepsTheEarlierReleaseConfigMapWhileARunReadingItIsUnfinished`,
  `testDeployKeepsTheEarlierReleaseConfigMapWhileAnOMJobOfTheOtherModeReadsIt`,
  `testRunPipelineWithOMJobOperatorReadsBackTheSecretWhoseCreateGotNoAnswer`,
  `testKillIngestionDeletesEveryUnfinishedJob`,
  `testKillIngestionWithOMJobOperatorDeletesEveryUnfinishedOMJob`,
  `testKillIngestionWithOMJobOperatorFailsWhenOMJobsAreRefused`); on a K3s cluster,
  `IngestionPipelineResourceIT#triggeredRunReadsItsConfigFromASecretTheJobOwns`
- **Related:** ADR:2026-10-27-pod-labels-and-annotations-cover-every-spawned-resource

## Context

The Kubernetes pipeline client hands each pod a `config` env var: the ingestion workflow YAML, the
automation workflow JSON or the application JSON, each with the OpenMetadata server connection the
run uses. Scheduled runs read it from a per-pipeline ConfigMap and one-off runs (on-demand
ingestion, automation workflows, applications) from their Job or OMJob spec, while the client also
wrote a per-pipeline Secret.

Kubernetes Secrets are the object meant for connection settings: they have their own RBAC verbs,
optional encryption at rest, and are kept out of `describe` output. The ingestion entrypoints (`main.py`, `exit_handler.py`, `run_automation.py`, the applications
runner) read the whole config from the `config` env var, and the ingestion image is versioned
separately from the server.

## Decision

- Every pod the client creates reads `config` through `valueFrom.secretKeyRef`, key `config`.
  No ConfigMap, Job, CronJob, OMJob or CronOMJob holds the config.
- Scheduled runs read the per-pipeline Secret `om-secret-<pipeline>`, rewritten on each deploy.
- A one-off run gets its own Secret, named after its Job or OMJob and holding that run's config,
  with an `ownerReference` to the run, so Kubernetes deletes the Secret with the run: a Job after
  its `ttlSecondsAfterFinished` or when it is killed, an OMJob when it is killed or its pipeline is
  deleted (the operator's TTL removes only its pods).
- No pod of a one-off run is created before its Secret exists. A pod that starts without it fails
  with `CreateContainerConfigError` and the kubelet retries it only on its next sync, so the run
  would start seconds late.
  - A Job is created with `spec.suspend: true`, then the Secret owned by it (uid from the create
    response), then the Job is resumed with a JSON Patch setting `spec.suspend` to false. Job
    suspension is GA since Kubernetes 1.24, the minimum the Helm chart declares.
  - The OMJob CRD and the operator have no suspend field, so for an OMJob the client creates the
    Secret first, without an owner and with the run's labels, then the OMJob, then patches the
    Secret's `ownerReferences` to the OMJob's uid.
  - If any step fails, the client deletes what it created (the run, which takes its owned Secret
    with it, and an unowned Secret itself) and the trigger fails. A Secret left behind because a
    delete also failed carries the pipeline's labels, so deleting the pipeline removes it.
  - A create of the Secret, Job or OMJob that gets 409 after a retry, or no answer at all because
    the connection dropped, may have written the object. Its name is unique to the run, so it is
    read back and the run goes on; if it is not there, the create's error fails the trigger.
- A kill stops every run of the pipeline that has not finished, including one whose pod has not
  started yet or that waits between retries: a Job without a true `Complete` or `Failed`
  condition, an OMJob not in a terminal phase (`Succeeded`, `Failed`). Finished runs are left to
  their TTL, with their pods and logs. Each run is deleted with Background propagation, so
  Kubernetes deletes its pods and its Secret with it. A listing that fails, a refused one
  included, fails the kill. The earlier release ConfigMap cleanup below reads the same unfinished
  runs.
- The config itself is unchanged, so the ingestion image needs no change and any
  image version works with this server.
- Deleting a pipeline also deletes every Secret labelled with it.
- A deploy deletes the `om-config-<pipeline>` ConfigMap left by earlier releases, after the Secret
  and the CronJob or CronOMJob are written, unless a Job or OMJob of the pipeline is unfinished: a
  run an earlier release started reads that ConfigMap each time one of its pods starts (a retry, an
  exit handler). Only runs whose spec references that ConfigMap count, runs are listed only while
  it exists, and runs that cannot be read count as using it. Runs of both kinds count, whichever
  the server starts, as an upgrade may also switch between Jobs and OMJobs. OMJobs count as none
  only when the cluster has no OMJob resource (404) or the server may not list them (403); any
  other failure to list either kind counts as a run using the ConfigMap, which a later deploy
  deletes once the runs can be listed. The cleanup
  never fails a deploy. Running `deploy-pipelines` after `migrate`
  therefore moves every pipeline over, except those with a run in flight, which the next deploy or
  the pipeline's deletion finishes.

## Consequences

- The server's service account now patches Jobs and Secrets. The Helm chart's Role already grants
  `patch` on both (and on OMJobs); a hand-written Role without it fails every one-off run, which
  the client then deletes. Every other verb was already in use: creating, updating, listing and
  deleting Secrets, deleting ConfigMaps, and listing and deleting Jobs and OMJobs.
- Two extra API calls per one-off run (the Secret and the patch), and one Secret per Job or OMJob
  that exists. OMJobs, and
  with them their Secrets, stay until killed or until their pipeline is deleted, as their specs
  holding the config did before. Application runs carry no pipeline label, so their OMJobs and
  Secrets are not swept with a pipeline.
- Jobs and OMJobs created by earlier releases keep their literal `config` value until they are
  deleted. ConfigMaps of pipelines that `deploy-pipelines` skips (those of deleted services), or
  that had a run in flight, stay until the next deploy or the pipeline's deletion; once their
  runs end nothing reads them.
- Moving the token out of the config instead (a separate key merged by the entrypoints) would need
  a matching ingestion image; revisit only if the config must be readable without the token.

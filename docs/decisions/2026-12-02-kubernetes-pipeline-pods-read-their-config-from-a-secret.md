# Kubernetes pipeline pods read their workflow config from a Secret

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `K8sPipelineClientTest` (`testDeployedConfigLivesOnlyInThePipelineSecret`,
  `testRunPipelineReadsItsConfigFromASecretTheJobOwns`,
  `testAutomationAndApplicationJobsReadTheirConfigFromASecretTheJobOwns`,
  `testRunPipelineWithOMJobOperatorCreatesMainAndExitPods`,
  `testBuildCronOMJobReadsConfigFromThePipelineSecret`,
  `testDeployKeepsTheEarlierReleaseConfigMapWhileARunReadingItIsUnfinished`,
  `testKillIngestionDeletesActiveJobs`); on a K3s cluster,
  `IngestionPipelineResourceIT#triggeredRunReadsItsConfigFromASecretTheJobOwns`
- **Related:** ADR:2026-10-27-pod-labels-and-annotations-cover-every-spawned-resource

## Context

The Kubernetes pipeline client hands each pod a `config` env var: the ingestion workflow YAML, the
automation workflow JSON or the application JSON. Each of them carries the OpenMetadata server
connection, including the bot's JWT. Scheduled runs read it from a per-pipeline ConfigMap; one-off
runs (on-demand ingestion, automation workflows, applications) had it as a literal env value in
the Job or OMJob spec. The per-pipeline Secret the client also wrote held only a copy of the
security config, and no pod read it.

Kubernetes gives Secrets the handling meant for credentials (their own RBAC verbs, optional
encryption at rest, kept out of `describe` output), and gives ConfigMaps and pod specs none of it.
The ingestion entrypoints (`main.py`, `exit_handler.py`, `run_automation.py`, the applications
runner) read the whole config from the `config` env var, and the ingestion image is versioned
separately from the server.

## Decision

- Every pod the client creates reads `config` through `valueFrom.secretKeyRef`, key `config`.
  No ConfigMap, Job, CronJob, OMJob or CronOMJob holds the config.
- Scheduled runs read the per-pipeline Secret `om-secret-<pipeline>`, rewritten on each deploy.
- A one-off run gets its own Secret, named after its Job or OMJob and holding that run's config.
  The client creates the run first, then the Secret with an `ownerReference` to the run (uid from
  the create response), so Kubernetes deletes the Secret with the run: a Job after its
  `ttlSecondsAfterFinished`, an OMJob when it is killed or its pipeline is deleted (the operator's
  TTL removes only its pods). Pods that start before the
  Secret exists wait for it. If the Secret cannot be created, the client deletes the run and the
  trigger fails.
- The config itself is unchanged, token included, so the ingestion image needs no change and any
  image version works with this server.
- Killing a run orphans its Job, which also drops the Secret's owner reference, so the kill deletes
  the run's Secret itself, unless a pod of the Job is still Pending and so still needs it. Deleting
  a pipeline also deletes every Secret labelled with it.
- A deploy deletes the `om-config-<pipeline>` ConfigMap left by earlier releases, after the Secret
  and the CronJob or CronOMJob are written, unless a Job or OMJob of the pipeline is unfinished: a
  run an earlier release started reads that ConfigMap each time one of its pods starts (a retry, an
  exit handler). Only runs whose spec references that ConfigMap count, runs are listed only while
  it exists, and runs that cannot be read count as using it. The cleanup never fails a deploy. Running `deploy-pipelines` after `migrate`
  therefore moves every pipeline over, except those with a run in flight, which the next deploy or
  the pipeline's deletion finishes.

## Consequences

- The server's service account uses no new verb: it already created, updated, listed and deleted
  Secrets, deleted ConfigMaps, and listed and deleted Jobs and OMJobs.
- One extra API call per one-off run, and one Secret per Job or OMJob that exists. OMJobs, and
  with them their Secrets, stay until killed or until their pipeline is deleted, as their specs
  holding the config did before. Application runs carry no pipeline label, so their OMJobs and
  Secrets are not swept with a pipeline.
- Jobs and OMJobs created by earlier releases keep their literal `config` value until they are
  deleted. ConfigMaps of pipelines that `deploy-pipelines` skips (those of deleted services), or
  that had a run in flight, stay until the next deploy or the pipeline's deletion; once their
  runs end nothing reads them.
- Moving the token out of the config instead (a separate key merged by the entrypoints) would need
  a matching ingestion image; revisit only if the config must be readable without the token.

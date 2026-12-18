# The Kubernetes client mounts shared volumes in main ingestion containers

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial) · v2 2026-12-17 (automation Jobs)
- **Deciders:** OpenMetadata Kubernetes pipeline maintainers
- **Guard:** K8sPipelineClientTest, WireFormatTest, CRDSchemaValidationTest, CronOMJobReconcilerTest, PodManagerTest
- **Related:** #32258, ADR:2026-11-30-the-omjob-crds-live-in-the-operator-module

## Context

Trino can read a CA certificate from a file and Hive can read a Kerberos keytab and configuration.
Mounting them on the server leaves the ingestion pod without these files. Baking them into an
image couples credential rotation to image builds.

## Decision

The server accepts Kubernetes volume and mount arrays as `extraVolumes` and `extraVolumeMounts`.
The Helm chart can supply them as JSON through `K8S_EXTRA_VOLUMES` and `K8S_EXTRA_VOLUME_MOUNTS`.
Both default to empty arrays. The client sends `volumes` and `volumeMounts` on `mainPodSpec` for
OMJob and CronOMJob. The operator and the plain Job and CronJob paths place volumes on the pod
and mounts on its ingestion container. The client omits both fields from exit handlers because
they do not run connectors.

## Consequences

Every ingestion pipeline using this configuration can read the mounted files. Administrators
must choose credentials accordingly. Both CRDs must preserve nested Kubernetes fields, and the
operator must understand them before the server starts sending mounts. Existing schedules need
redeployment to pick up the new template.

## Amendment — v2

The client also applies the shared volumes and mounts to automation Jobs. Test Connection runs
through this builder even when the operator is enabled. It needs the same files at the same
paths as ingestion to validate the connector before deployment. Administrators must account
for every automation workflow when choosing which credentials to mount.

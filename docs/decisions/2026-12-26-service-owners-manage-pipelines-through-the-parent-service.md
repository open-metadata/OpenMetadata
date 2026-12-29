# Service owners manage pipelines through the parent service

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `ServiceOwnerPolicyTest`, `SeedDataGateTest`, `ServiceOwnerRoleIT`, `ServiceOwnerAccess.tla`
- **Related:** ADR:2026-11-03-seeded-policies-are-not-reset-on-startup, ADR:2026-11-03-a-create-is-authorized-against-its-stored-container

## Context

Data stewards can view, edit metadata and trigger work across services. An operator may also
be a steward. An ingestion pipeline can have owners different from those responsible for its
service and the credentials used by its runs.

## Decision

Seed the opt-in system role `ServiceOwner` with `ServiceOwnerPolicy`. The non-deletable JSON
seeds participate in the startup fingerprint and required-row checks. Startup adds missing
records on upgrade and preserves existing policies, roles and assignments. No default role,
team, bot or user receives this role.

For every service type registered by `Entity.getServiceEntityTypes()`, allow ViewAll, EditAll,
Delete and Trigger (including AutoPilot) on owned services. On other services deny EditAll,
Delete and Trigger. Use the normal user and team ownership check. Leave service Create to
a separate grant.

On ingestion pipelines use `isServiceOwner()` to check the persisted service's owners, including
when creating a pipeline. Grant Create, ViewAll, EditAll, Delete, Deploy and Trigger there.
Deny EditAll, Delete, Deploy and Trigger elsewhere, including when the pipeline names the
caller as an owner. Leave Create additive because testing a connection can check pipeline
Create without a service context.

## Consequences

Data stewards retain their existing visibility into other services and pipelines.
A separate pipeline Create grant can authorize creation elsewhere. It does not convey management
access to those pipelines. Changing a pipeline's owner cannot substitute for transferring the
service. A new service type requires updating both service rules. An administrator who already
created a same-name role or policy keeps that configuration and should review it on upgrade.

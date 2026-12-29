# Service creators can test a draft connection

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `WorkflowTriggerPermissionsIT`, `WorkflowResourceIT`, `ServiceOwnerAccess.tla`
- **Related:** ADR:2026-11-03-test-connection-workflows-check-service-edit-permission, ADR:2026-12-26-service-owners-manage-pipelines-through-the-parent-service

## Context

The add-service form posts a TEST_CONNECTION workflow and triggers it by ID. The form may
already have a name. A caller allowed to create a service could previously need two more
permissions to validate the supplied connection, workflow Create and ingestion pipeline Create.

## Decision

For a typed TEST_CONNECTION request carrying a connection and a service type, accept Create
on that service type as an alternative when creating the workflow by POST or PUT. This extends
the earlier workflow Create rule for unregistered connections only. An absent name or a name
with no stored service, including soft-deleted services in the lookup, qualifies as a draft.

Recheck the grant and registration at trigger time. Permit the same alternative to pipeline
Create only for the submitter's initial workflow version. The server stamps updatedBy and
a subsequent update can change it. Continue using the authorizer for impersonation validation
and explicit deny precedence. Existing workflows retain their update checks.

## Consequences

Registration between submission and trigger closes the draft path. A saved connection still
requires service EditAll before its credentials can be used to populate a workflow. The endpoint
retarget guard and the trigger checks for registered services, Spark, reverse ingestion and query
execution continue to apply. Granting service Create gives no general workflow or pipeline rights.

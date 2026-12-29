# A prepared service trigger can supply the application grant

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** OpenMetadata access control implementation
- **Guard:** `AppsTriggerAndFailedUninstallIT`, `AppResourceTriggerPayloadTest`, `ServiceTrigger.tla`
- **Related:** Supersedes ADR:2026-11-06-manual-autopilot-runs-require-service-trigger

## Context

A service operator should be able to run AutoPilot on a delegated service without receiving
permission to trigger applications generally. Only the application knows the effective
service after combining its stored configuration with runtime arguments.

## Decision

An explicit application deny stops the request. A missing application grant may proceed
to preparation only for native applications with their own trigger preparation. The prepared
checks must include Trigger on a concrete service for this exception to apply. Every prepared
check must pass before the action runs, including when an application grant exists.

## Consequences

A payload containing an entity link cannot authorize itself. An inactive AutoPilot run has
no service check and still requires application Trigger. Configuration overrides still require
application EditAll. Service EditAll cannot replace service Trigger. Stop and external
application routes retain their existing authorization.

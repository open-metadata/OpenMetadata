# Agent rules restrict the parent service entity type

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Access Control maintainers
- **Guard:** RuleEvaluatorTest, PolicyPushdownTest
- **Related:** #41912, #41910

## Context

A database service and a dashboard service can both own agents. The agent resource type alone cannot distinguish their grants.

## Decision

Use matchAnyServiceEntityType with registered service resource names to test the service reference. An absent reference never matches. For ownership use isServiceOwner. List filtering marks these conditions as untranslated because it cannot infer service owners or service entity types from row ownership or connector type.

## Consequences

The editor can constrain generated rules without enumerating connectors or persisting group names. Enforcement checks the actual parent even if the agent has its own owner.

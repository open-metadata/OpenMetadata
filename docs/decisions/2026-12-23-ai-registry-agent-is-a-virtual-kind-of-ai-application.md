# An AI Registry agent is a virtual kind: an AI Application with applicationType Agent

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `RegistryAssetForm.utils.test.ts`, `RegistryAssetForm.browser.test.tsx`, `AIRegistryPage.browser.test.tsx`
- **Related:** #41349

## Context
Users look for "Agent" next to Application, MCP Server, Model, Prompt and Skill, but the server has no
agent entity: an agent is an `aiApplication` with `applicationType: Agent`.

## Decision
- The Add menu, the type filter and `RegistryAssetForm` expose `agent` as a UI-only kind
  (`RegistryAssetType | 'agent'`). Registering one creates an `aiApplication` with
  `applicationType: Agent`; editing an existing asset with that type opens it as an agent.
- The Agent menu item is gated by the `aiApplication` create permission; there is no separate
  agent permission or resource.
- `agent` never reaches the API as an entity type or a search index.

## Consequences
No schema, index or permission work is needed for agents. If the server ever adds an agent entity,
this record is superseded and the virtual kind is removed rather than kept beside it.

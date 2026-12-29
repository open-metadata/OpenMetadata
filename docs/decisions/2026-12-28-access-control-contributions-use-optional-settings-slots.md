# Access control extensions register optional settings contributions

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Access Control maintainers
- **Guard:** AccessControlExtensions.browser.test.tsx
- **Related:** #41916, #41910

## Context

Distributions can offer additional actions and agent types while the core editor and debugger must work independently.

## Decision

Register landing sections, contextual actions, addressed views and service agent resource types through the typed extension registry. Empty slots render nothing. Contributors enforce their own visibility. Keep the AI settings list size at 25 until the user picks another size. A hash override wins over the stored access-control preference. New rules open on tables with no actions. A name alone cannot grant access.

## Consequences

Classic routes and other settings lists keep their own behavior. The access workspace shares the policy editor and evaluation contract across optional views. The graph control only manages blocks as described in ADR:2026-12-28-policy-editor-previews-are-bounded-and-graph-controls-block.

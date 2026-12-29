# The AI settings editor stores one plain policy rule per asset set

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** Access control maintainers
- **Guard:** RuleStorage.utils.test.ts and specs/tla/rbac/PolicyRuleStorage.cfg
- **Related:** Policy editor and classic policy API

## Context

Existing policies have independently named rules and audit links. A single action can apply to several disjoint sets of types under different conditions. Classic clients read and edit those rules individually. Expanding an explicit selection after a catalog upgrade can silently grant access.

## Decision

Keep original positions and rule objects in the draft. Group disjoint sets with identical effect and action sets and different conditions for presentation. Store each set at its original position and append additions. Only an explicit wildcard covers future types. Newly available choices require selection.

Offer a separate ingestion pipeline rule on service edits. Fold a following rule only when the resource set, condition, effect and operation set match the companion exactly. An allow includes creation. A block omits creation because creation has no existing asset to scope. Preserve a saved absence of the companion. Impersonation and graph operations remain explicit.

## Consequences

No migration or custom markers are needed. Presentation groups can change after a classic edit. Unrelated rules retain their order, names and optional fields. Changes to a grouped action affect all displayed sets. The finite model checks interleaved storage and opt-in catalog growth. The TypeScript tests exercise real seed files and exact companion matching.

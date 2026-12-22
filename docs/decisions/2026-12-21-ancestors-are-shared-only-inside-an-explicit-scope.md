# Ancestors loaded for inheritance are shared only inside an explicit scope

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** #38697 author and reviewers
- **Guard:** `SharedInheritanceScopeTest`, `EntityRepositoryInheritanceParentTest`,
  `LineageEdgeQueryBudgetIT` (`getById_loadsTheSharedAncestorsOnceAndNoTags`,
  `getByName_loadsTheSharedAncestorsOnceAndNoTags`, `putById_authorizesBothEndsOnOneAncestorLoad`,
  `patchById_authorizesBothEndsOnOneAncestorLoad`,
  `deleteByName_authorizesBothEndsOnOneAncestorLoad`), `TableInheritedTagsIT`
- **Related:** #38697, #38865, #31133

## Context

Authorizing a lineage edge for a caller that is not an admin loads both ends with their inherited
owners and domains. Two tables of one schema each walked schema, database and service. dbt pays
this for every edge it writes. A per-thread parent cache once removed such repeats, but nothing
bounded its life: background threads kept serving a glossary from before its reviewer was added,
and approval workflows left terms in Draft.

## Decision

- `SharedInheritanceScope` shares ancestors only between `open()` and `close()`, on one thread, for
  the same type, id, fields and include. Without an open scope, every load reads again.
- A scope is opened with try-with-resources around reads that belong to one decision. It never
  spans a write or a transaction. Today only `LineageEdgeAccess` opens one, to authorize both ends
  of an edge: on every edge route and for the MCP lineage tool. The re-read of the ends under the lineage write lock stays unshared.
- A scope keeps at most 100 ancestors and drops the oldest first. An edge check normally needs fewer than
  ten: each end has two or three ancestors, held once per set of fields. The cap only bounds a
  future caller that authorizes many entities in one scope. A dropped ancestor is loaded again, so
  the cap can cost a query but never change a result.
- An ancestor is loaded with `tags` only when the read asks for `tags`.

## Consequences

- An edge between assets with common ancestors loads each ancestor once per authorization.
- Another caller that authorizes several entities together can open a scope, under the same rules.
- When a schema has its own owners and domains and its database row is gone, its tables now inherit
  the schema's. Before, the walk for unrequested tags failed and they inherited nothing.

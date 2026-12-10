# RBAC preferences hold one enforcement toggle per surface, and search enforcement moves there from search settings

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `PolicyEnforcementTest`, `RbacPreferencesMigrationTest`, `RbacPreferencesResourceIT`
- **Related:** ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read;
  ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies;
  ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast

## Context
Only search could be switched between enforcing and not enforcing the caller's policies, through
`searchSettings.globalSettings.enableAccessControl`, next to ranking and boosts. The knowledge graph
(Fuseki Policy AST pushdown) and list endpoints (SQL row filters) now enforce policies as well, and
an administrator manages all three together under Access Control. Ranking and boosts stay in search
settings.

## Decision
- The `rbacPreferences` setting (`configuration/rbacPreferences.json`, stored in
  `openmetadata_settings`) holds `policyEnforcement.{search, knowledgeGraph, listApis}.enabled`.
  `GET`, `PUT` and `PATCH` on `/v1/rbac/preferences` read and write it, admin only. A surface that is
  missing or unset is not enforced. Adding a surface means adding one property and one
  `PolicyEnforcement.Surface` value. Startup stores the all-off document when none exists, and
  `PATCH` writes with compare-and-set (`replaceSettingIfCurrent`), so two admins switching different
  surfaces at once get a 412 rather than one switch silently undoing the other.
- `PolicyEnforcement.isEnforced(surface)` is the only reader. Each surface checks it before any
  policy cache, so a toggle takes effect on the next request:
  - **search**: `SearchUtils.isAccessControlEnabled()`.
  - **knowledgeGraph**: `KnowledgeGraphAccess.filtersFor(scope)`. When off, a non-admin SPARQL read
    runs without the Policy AST, as it did before the Fuseki pushdown.
  - **listApis**: `ListAccess.forCaller`. When off, a non-admin listing keeps the per-row check of
    ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read (`RowDecisionGate`), so turning it
    off never returns a row the caller cannot read. Only the SQL pushdown is switched.
- All three default to off.
- The v2.2.0 data migration `RbacPreferencesMigration` copies the stored `enableAccessControl` into
  `policyEnforcement.search.enabled`, unless the preferences already hold a search toggle, and
  removes the field from search settings. Search settings no longer read or write the field. It stays
  in the schema as deprecated, because migrations before v2.2.0 still deserialize stored search
  settings strictly.

## Consequences
Clients that toggled search enforcement through search settings must call `/v1/rbac/preferences`.
The migration sets no knowledge-graph or list toggle. No release before v2.2.0 filtered the knowledge
graph (the Fuseki pushdown first merged on `main` during the v2.2.0 cycle), so an upgrade from a
release keeps unfiltered SPARQL, and List APIs off keeps the per-row check releases already apply. A
`main` build from that window loses its knowledge-graph filtering until an admin turns it on.
Defaulting knowledge graph to on would also refuse every non-admin SPARQL read on a Fuseki that does
not advertise `X-OpenMetadata-Policy-Ast`.
Writing the old field has no effect. The field can be removed from the schema once no supported
upgrade path runs a migration older than v2.2.0.

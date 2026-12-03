# Parent references kept in a child's stored JSON are resolved on read

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial) · v2 2026-12-02 (every entity declares its stored parent references) · v3 2026-12-03 (reference-row lookup for large parents; listed scope; side effects)
- **Deciders:** #38950 author and reviewers
- **Guard:** `DatabaseHierarchyIT#childrenShowRenamedParentDisplayNames`, `StoredParentReferenceIT`,
  `EntityRepositoryCurrentReferenceTest`, `StoredParentReferenceCoverageTest`,
  `StoredReferenceDeclarationTest`
- **Related:** #38939, #38950

## Context

Tables keep `databaseSchema` and `database`, and schemas keep `database`, in their stored JSON,
so reads skip a relationship lookup. The copy holds the parent's name, displayName and
description from when the child was last written. Nothing rewrites it when the parent changes,
so GET, list and a full search reindex returned a renamed parent's old displayName (#38939).

## Decision

A parent reference kept in a child's stored JSON is re-resolved by id on every read:
`EntityRepository.currentReference` on the single-entity path (entity cache), and
`EntityRepository.refreshStoredReferences` on the bulk path (one reference-only query per parent
type per page, never one per entity). A parent that cannot be found keeps its stored copy.
Parent renames are not cascaded onto child rows on write.

Each repository declares the parent references it keeps in stored JSON in
`getStoredParentReferences()`. `EntityRepository` refreshes them after `setFields` on the
single-entity path and at the start of the default `setFieldsInBulk`; a repository that overrides
the bulk method without calling the default calls `refreshStoredParentReferences` itself. A field
that can point at several entity types (a data contract's `entity`) is refreshed with one query
per type.

The single-entity path reads a parent from the entity cache, which holds JSON, so rebuilding the
reference deserializes the whole parent. A declaration whose parent can be large (a data contract's
`entity`, usually a table) reads it with the reference-only query instead. A repository that
overrides the bulk method keeps its references current on that path, and
`StoredParentReferenceCoverageTest` lists each such repository with the test that covers it.

Side effects: the refreshed reference uses `Include.ALL`, so a child under a soft-deleted parent
returns `deleted: true` on that reference. An update stores the refreshed `original` in the entity
history, so a previous version shows the parent's labels at update time. A parent that was
hard-deleted keeps the stored copy, and each read of such an orphan looks the parent up again
(the not-found cache only covers `NON_DELETED` lookups). Reads that bypass `setFieldsInternal` and
`setFieldsInBulk` still return the stored copy: `/versions/{v}`, raw `dao.find*` reads, and
search-backed lists until propagation or a reindex.

## Consequences

A rename stays a single-row write, and rows that are already stale are correct on read without a
migration. Each read pays one cached lookup per stored parent ref, and each bulk page one small
query per parent type. Declared today: Table (`databaseSchema`, `database`),
DatabaseSchema (`database`), File (`directory`, `service`), Query (`service`), DataContract
(`entity`), ontology definitions and OntologyChangeSet (`ontology`) and
AIFrameworkControl (`framework`). A new entity that keeps a parent reference in stored JSON
declares it instead of cascading on write; `StoredReferenceDeclarationTest` fails until every single
`EntityReference` field left in stored JSON is either declared or listed there with its reason (a
repository that re-reads it, an actor, a configuration link, a deprecated single `domain`, an owned
or point-in-time reference, or a parent not declared yet). A contract's `testSuite` is not declared: the contract owns
its suite rather than living under it. The rule covers the entities listed here; stored references
not declared yet include `TestSuite.basicEntityReference`, `AuditReport.framework`,
`PromptTemplate.parentTemplate` and `ContextFileContent.contextFile`. Revisit if the stored copies are removed from storage JSON
altogether.

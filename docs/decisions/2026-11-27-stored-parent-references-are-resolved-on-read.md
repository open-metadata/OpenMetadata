# Parent references kept in a child's stored JSON are resolved on read

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial) · v2 2026-12-02 (every entity declares its stored parent references)
- **Deciders:** #38950 author and reviewers
- **Guard:** `DatabaseHierarchyIT#childrenShowRenamedParentDisplayNames`, `StoredParentReferenceIT`,
  `EntityRepositoryCurrentReferenceTest`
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

## Consequences

A rename stays a single-row write, and rows that are already stale are correct on read without a
migration. Each read pays one cached lookup per stored parent ref, and each bulk page one small
query per parent type. Declared today: Table (`databaseSchema`, `database`),
DatabaseSchema (`database`), File (`directory`, `service`), Query (`service`), DataContract
(`entity`, `testSuite`), ontology definitions and OntologyChangeSet (`ontology`) and
AIFrameworkControl (`framework`). A new entity that keeps a parent reference in stored JSON
declares it instead of cascading on write. Revisit if the stored copies are removed from storage JSON
altogether.

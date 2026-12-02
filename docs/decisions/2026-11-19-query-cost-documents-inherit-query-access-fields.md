# Query cost documents inherit the query access-control fields

- **Status:** Accepted
- **Revisions:** v1 2026-11-19 (initial) · v2 2026-11-26 (a query change reaches its existing cost
  documents; `migrate` rebuilds the index)
- **Deciders:** Mohit Yadav
- **Guard:** `QueryCostRecordIndexTest`, `SearchAccessRulesIT`
- **Related:** #38197, #38219, open-metadata/openmetadata-collate#8925

## Context
Query cost documents contain the query SQL. Search authorization applies top-level domain, owner,
tag and tier predicates, so nested query fields alone cannot protect those documents.

## Decision
Index the parent query's owners, domains, classification/glossary tags and dedicated tier at the top
level. All language mappings declare the matching keyword fields and nested owners. Both search
engines consume these mappings. A missing parent query must fail indexing instead of creating an
unprotected document.

## Consequences
An index built before this decision cannot be repaired in place: its documents lack the fields, and
an in-place mapping update cannot convert a dynamically created object owner field to nested. The
index is rebuilt from the database instead, without an admin step (see the amendment).

## Amendment (v2, 2026-11-26)
- A change to a query's owners, tags or domains, or to the tables it is used in, whose domains it
  inherits when it has none of its own, is copied onto the cost documents already indexed for it
  by an update by query on `query.id`, as a pipeline's fields are copied onto its runs. Queries
  written together, such as those re-read when a table they inherit their domains from moves, are
  covered by one update by query per bulk write.
- The cost index is outside the global alias, so the cascades that rewrite tag and domain copies
  across that alias, when a tag, glossary term or domain is renamed, moved or deleted, or a
  glossary term's tags change, also run on it (`SearchRepository.ACCESS_FIELD_COPIES`), as do the
  relabels of owner and domain references. The cost mapping declares the `classificationTags` and
  `glossaryTags` lists those cascades write, as the entity mappings do.
- The `migrate` command rebuilds the cost index from the database when the index-mapping version
  table does not record it as built from the current mapping. It fills a staged index with the
  current mapping, 500 records per bulk request, and promotes it as a recreate reindex does: the
  live index serves until the aliases swap in one step, and the promotion records the mapping as
  current. A cost record without a query, or whose query was deleted, is left out, as it is when it
  is written. Any other failure, or a document that did not reach the staged index, deletes the
  staged index instead of promoting it: the live index keeps serving, nothing is recorded, and the
  next `migrate` runs the rebuild again.

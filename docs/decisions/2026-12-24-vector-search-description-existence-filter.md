# Vector search filters description existence on the top-level description field

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Search maintainers
- **Guard:** `VectorSearchQueryBuilderTest`, `VectorDocBuilderTest`, and Collate's
  `StructuredFilterKeysParityTest`
- **Related:** #41675, #41676, open-metadata/openmetadata-collate#10082,
  open-metadata/openmetadata-collate#10083,
  ADR:openmetadata-collate/2026-12-16-keyword-search-renders-the-semantic-filter-keys-and-refuses-the-rest

## Context

Users ask compound missing-metadata questions such as "Which dashboards have no owner and no
description?" across vector and hybrid search. `VectorSearchQueryBuilder` already supported
`__ANY__` and `__NONE__` existence sentinels on `owners`, `tags`, `domains`, `tier`,
`certification`, `service`, and `database`, while `VectorDocBuilder` already indexed a top-level
`description` field only when non-blank. Because `VectorSearchQueryBuilder` did not recognize
`description`, callers had no server-side filter that combined missing descriptions with other
structured filters.

Collate's hybrid search (`NLQFilterQueryBuilder` and `FilterCanonicalizer`) must stay in 1-to-1
key and clause parity with `VectorSearchQueryBuilder` so semantic and keyword legs narrow a request
identically.

## Decision

1. `VectorSearchQueryBuilder.appendFilterMustClauses` accepts the structured filter key
   `description` (`Entity.FIELD_DESCRIPTION`) and renders it via `appendFlat` against the
   top-level `description` field on both OpenSearch and Elasticsearch vector queries.
2. `__NONE__` renders `{"bool":{"must_not":{"exists":{"field":"description"}}}}` (matches
   documents whose `description` field is absent), and `__ANY__` renders
   `{"exists":{"field":"description"}}` (matches documents that carry a `description` field).
3. This relies on `VectorDocBuilder` omitting `description` from the indexed vector document
   whenever the entity's HTML-stripped description is null or blank, and writing it whenever
   non-blank.
4. Downstream consumers (including `openmetadata-collate`'s `NLQFilterQueryBuilder` and
   `FilterCanonicalizer`) agree on the `description` filter key, its top-level `description` field
   target, and the `__ANY__` / `__NONE__` existence semantics.

## Consequences

- Compound filters such as `entityType=["dashboard"]`, `owners=["__NONE__"]`, and
  `description=["__NONE__"]` execute in a single vector or hybrid search query across both
  OpenSearch and Elasticsearch.
- `VectorDocBuilder` must not change to index empty strings (`""`) for blank descriptions, or
  `exists` / `must_not exists` on `description` will stop distinguishing undocumented assets from
  documented ones.
- Because `description` is an analyzed text field rather than a closed keyword taxonomy, NLQ
  canonicalizers only emit `__ANY__` / `__NONE__` for it and do not use literal `term` values for
  topical search text.

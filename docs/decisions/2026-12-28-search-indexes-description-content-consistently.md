# Search indexes use the same test for description content

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** OpenMetadata search maintainers
- **Guard:** `PopulateCommonFieldsTest`, `VectorDocBuilderChunkTest`, `AdvancedSearchQueryFilterIT#descriptionConditions`, `VectorSearchRbacPushdownTest#preV9ChunksFailClosedUnderDenyPolicyWhileV9ChunksAndLegacyEntityDocsPass`
- **Related:** #41675, open-metadata/openmetadata-collate#10082, ADR:2026-11-30-all-rbac-pushdowns-compile-from-one-policy-ast, ADR:2026-12-10-column-search-filters-on-the-description-with-a-three-way-hasdescription

## Context

An ownerless dashboard with an empty paragraph matched a search for dashboards with descriptions.
The entity document still indexed the markup. Vector chunks dropped it. Clearing an existing
description could also leave the old value in the index because updates merge fields.

## Decision

Entity, column and chunk documents expose a searchable description when the editor has content.
Whitespace and layout alone count as empty. Mentions, media, attachments and populated equations
count as content. The entity index keeps the original markup for display. A cleared description
removes the previous searchable value and sets the entity's description status to incomplete.
The chunk header tracks a fingerprint of description markup so removing the last image or changing
a mention refreshes the filter even when the text used for embedding stays the same.

This rule applies to search indexes. The Schema tab's column API and Column Bulk Operations
retain their existing contract.

## Consequences

Run Search Reindex to refresh existing documents. Chunk format 10 refreshes the description
field while reusing embeddings. The access filter still requires at least format 9, the first
version with the full set of access fields. Raising the minimum for a display field would hide
readable chunks while the reindex runs. A change to required access fields must also update the
minimum version.

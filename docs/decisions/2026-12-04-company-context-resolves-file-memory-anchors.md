# Company Context checks source access for ranked file memories

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `VectorSearchMemoryAccessTest`, `ContextMemorySearchMatrixIT#companyContextQueryReturnsOnlyPillsWithReadableSourceFiles`, `ContextMemorySearchMatrixIT#companyContextQueryRedactsAFileItsPillOwnerCanNoLongerRead`
- **Related:** #38205, ADR:2026-10-09-search-admits-memories-of-pinned-anchors, ADR:2026-11-12-context-center-authorizes-memory-anchors-before-paging

## Context

File extraction creates `Entity` memories anchored to their source file. By-name lookup checks
whether the caller can read the anchor. A Company Context query used to require `Shared` visibility
and had no anchor ID to pass to vector search.

## Decision

Company Context queries search approved file extractions with `Entity` or `Shared` visibility.
For an identified non-admin caller, the vector service searches the context-memory index for the
100 nearest non-deleted, anchored, approved `Entity` file extractions. This search returns only
source anchor IDs. The service deduplicates those IDs and checks them with the same live policy
and file sharing rules as direct reads. The final vector search reuses the query embedding and
applies that access decision before ranking and paging. The pinned-anchor rule applies to other
vector searches. Before returning a page, Company Context applies the current file read rules to
named source references. Owning a pill carries no permission to see its source file's name.

## Consequences

The cap fits one anchor lookup batch and bounds the candidate access checks at 100 per query.
Redacting named references requires at most one check per distinct source on the selected vector
page, which has at most 50 pills before response-size trimming. Readable anchors outside the
candidate window may be missed when higher-ranked memories fill it. The candidate search has
a 30-second search engine timeout. A failure or partial response fails the query, so callers can
distinguish search failure from an empty result.

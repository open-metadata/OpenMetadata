# Company Context checks source access before ranking extracted memories

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `CompanyContextToolTest`, `ContextMemorySearchMatrixIT#fileMemorySearchFindsOnlyPillsWithReadableFileAnchors`
- **Related:** #38205, ADR:2026-10-09-search-admits-memories-of-pinned-anchors, ADR:2026-11-12-context-center-authorizes-memory-anchors-before-paging

## Context

File extraction creates `Entity` memories anchored to their source file. By-name lookup checks
whether the caller can read the anchor. A Company Context query used to require `Shared` visibility
and had no anchor ID to pass to vector search.

## Decision

Company Context queries search approved file extractions with `Entity` or `Shared` visibility.
For an identified non-admin caller, the vector service pages through distinct anchors of embedded,
approved `Entity` file extractions. It checks each anchor with the same live policy and file sharing
rules as direct reads. The query uses those authorized anchors before vector ranking and pagination.
The pinned-anchor rule applies to other vector searches.

## Consequences

The access check runs once per matching anchor in batches of 100. Large sets of authorized anchors
use the existing terms-clause batch size. A failed or partial anchor search fails the query, so
callers can distinguish search failure from an empty result.

# Incomplete NLQ results render with a warning; only an empty incomplete answer fails

- **Status:** Accepted
- **Revisions:** v1 2026-11-25 (initial: reject every incomplete answer) · v2 2026-12-02 (keep
  surviving hits with a warning; fail only when none survive)
- **Deciders:** Search maintainers
- **Guard:** `src/rest/searchAPI.test.ts`, `useMarketplaceEntitySearch.test.ts`,
  `ExploreUtils.test.ts`, `ExplorePageV1.test.tsx`, `ExploreV1.test.tsx`

## Context
The hybrid NLQ endpoint answers HTTP 200 with `timed_out`, `partial_results` or a positive
`_shards.failed` when part of the catalog did not respond. The server keeps that a 200 on purpose:
one slow or failed index must not turn the whole answer into no answer. v1 rejected every such
response, so on Explore with no tab selected a single failed index made the count request throw,
the results request never ran, and the page showed nothing.

## Decision
- The shared `nlqSearch` adapter returns the surviving hits and sets `isIncomplete: true`. Explore
  and Marketplace render them under a "results may be incomplete" warning.
- An incomplete answer with zero hits throws `IncompleteSearchResultsError`: it cannot be told
  apart from "nothing matches", so it surfaces as a search error instead of an empty state.
- Callers toast search failures with the "Error while fetching Search Results" fallback, since a
  non-Axios error has no server message. Explore toasts once per search even when the count and
  results requests both fail.
- Explore clears the previous query's rows when a search fails, and never caches an incomplete
  answer for replay.

The diagnostic fields stay optional, so complete responses from older servers are unaffected.
Keyword search does not read them; Marketplace keyword failures now toast too, through the same
catch.

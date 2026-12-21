# Registry list totals and cursors use the rows the caller can read

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial) · v2 2026-12-16 (per-request scan cost)
- **Deciders:** AI Registry maintainers
- **Guard:** `RowFilterDifferentialIT` and `ListRowAuthorizationIT.tagConditionalRegistryGrantCountsOnlyReadableSkillsInBothDirections`
- **Related:** ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies

## Context

A registry reader could follow a cursor to an empty page or see a count that included hidden assets.
A reader whose only grant depends on a tag or ownership can read matching items by ID.

## Decision

Listings for the five registry assets and their LLM and MCP services use the same operations as
an item read with the requested fields. Totals, including a count-only request, count readable
rows. Forward and backward cursors delimit this same set in database order.

## Consequences

An exact policy predicate lets the database count and page directly. When a policy needs the
authorizer, each request scans the candidate keys in batches of 256, retaining only its page of
readable keys. This bounds each authorization load and avoids collecting the catalog in memory.
The cost of an exact total in this case scales with the candidate set.

## Amendment

Every registry page with an inexact policy scope authorizes every candidate row selected by its
filters, including `include`. This applies to the first page, later forward and backward pages,
and `limit=0`. A readable row beyond any fixed refill budget still contributes to the total and
can determine whether a continuation exists. Scanning N candidates costs O(N) per request.
An exact SQL scope avoids those per-row checks.

# Bound Trino cross-database lineage candidates by both name and column count

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** mhdadizadeh
- **Guard:** `ingestion/tests/unit/source/database/trino/test_lineage.py` (cache saturation and candidate column budgets)
- **Related:** #41937

## Context

Two Trino catalogs can expose different columns for the same source name. Reusing the first
catalog's match or mismatch can hide a valid edge in the next catalog. Caching all lookup
candidates avoids that dependency, but a single name can retain several wide tables.

## Decision

Cache complete lookup results, including misses, for one scan. Reuse the project's 4,096-key
limit and cap retained columns at 65,536 across all candidates, counting nested fields.
That leaves room for 16 columns per key at full capacity. Flat synthetic columns at this
scale occupied roughly 110 MiB in a local test. Actual sizes vary with column metadata.

When a result does not fit, evaluate it without caching it. Never truncate a candidate list
to fit the budget. Recheck columns for each catalog and skip ambiguous matches.

## Consequences

Keeping earlier entries avoids evicting every reusable result on repeated sequential scans.
Uncached names cost another lookup on subsequent visits. With two catalogs sharing 400 names
and 500 columns per table, direct lookups rose from 400 to 669 while peak process memory
growth fell from about 341 to 116 MiB. The SDK's separate search cache can still retain
the same objects. Revisit these limits if typical table widths or lookup patterns change.

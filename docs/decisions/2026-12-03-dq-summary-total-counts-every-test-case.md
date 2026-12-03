# A table summary's total counts every test case

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** reviewer

## Context

A table's data quality summary includes test cases that have not produced a result. The status cards
show only test cases with a result, so their counts do not necessarily add up to Total.

## Decision

The table summary's Total counts every test case in the table's suite, including those with no result
yet; Success, Failed and Aborted count only test cases with that result.

## Consequences

Total represents the suite's test-case count, while the status cards represent result counts. The
cards may sum to less than Total when test cases have no result yet.

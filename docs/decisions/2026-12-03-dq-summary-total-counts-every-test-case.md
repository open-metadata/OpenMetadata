# A table summary's total counts every test case

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** reviewer

## Context

In [#39451](https://github.com/open-metadata/OpenMetadata/issues/39451), the table's Test Cases list
and Total Tests summary disagreed. The summary's entity aggregation used the default 10-bucket
limit and omitted test cases without a result. The fix uses 10,000 entity buckets, consistent with
the backend's `EntityBuilderConstant.MAX_AGGREGATE_SIZE`, and a missing-result bucket. The entity
aggregation remains bounded; suites exceeding that limit may still be undercounted.

The status cards count only their respective execution statuses, so their counts do not necessarily
add up to Total.

## Decision

The table summary's Total counts every test case in the table's suite, including those with no result
yet; Success, Failed and Aborted count only test cases with that result.

## Consequences

Total represents the suite's test-case count, while the status cards represent result counts. The
cards may sum to less than Total when test cases have no result yet.

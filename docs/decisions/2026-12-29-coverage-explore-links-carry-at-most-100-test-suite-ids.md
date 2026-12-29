# Coverage chart Explore links carry at most 100 test suite ids

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** PR #41953 author and reviewers
- **Guard:** `DataAssetsCoveragePieChartWidget.test.tsx`
- **Related:** #40927, PR #41953

## Context
The Data Assets Coverage chart lists its "Not Run" and "Not Covered" tables in Explore by test suite
id, because the table search document records neither a table's test count nor when its tests last
ran. Explore sends that filter in a GET request, which a 2.1.2 server rejected (414) somewhere
between 150 and 200 ids.

## Decision
An Explore link from the chart carries at most 100 table test suite ids (`MAX_LINKED_TEST_SUITES`).

- With more than 100 stale suites, "Not Run" opens Test Suites instead of a partial list.
- "Not Covered" counts every empty suite, up to the search result window of 10,000, since the count
  travels in a POST body. Its link excludes only the first 100 from "has tests", so beyond that the
  list is shorter than the count.

## Consequences
No backend or index change is needed. Catalogs with more than 100 stale or emptied suites get a less
exact drill-down. Storing test counts and the last run time on the table index would remove the need
for the ids, and with it this limit.

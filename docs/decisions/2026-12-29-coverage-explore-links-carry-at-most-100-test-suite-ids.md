# Coverage chart Explore links carry at most 100 test suite ids

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** PR #41953 author and reviewers
- **Guard:** `DataAssetsCoveragePieChartWidget.test.tsx`
- **Related:** #40927, PR #41953

## Context
The Data Assets Coverage chart lists the tables behind a segment in Explore by test suite id, because
the table search document records neither a table's test count nor when its tests last ran. Explore
sends that filter in a GET request, which a 2.1.2 server rejected (414) somewhere between 150 and
200 ids.

## Decision
An Explore link from the chart carries at most 100 table test suite ids (`MAX_LINKED_TEST_SUITES`),
and a segment opens Explore only when the list there matches its number. Otherwise it opens Test
Suites.

- "Not Covered" excludes the empty suites from "has tests".
- "Not Run" names the suites with tests but no result since the start date.
- "Covered" is "has tests" minus the "Not Run" suites, so its ids do not grow with coverage.

The counts themselves are not limited by the link: empty suites are looked up to the search result
window of 10,000 (`MAX_COUNTED_EMPTY_TEST_SUITES`), and the count travels in a POST body.

## Consequences
No backend or index change is needed, and a list never disagrees with its number. Catalogs with more
than 100 stale or emptied suites lose the Explore drill-down for the affected segments. Storing test
counts and the last run time on the table index would remove the need for the ids, and with it this
limit.

# A test case and its incidents are deleted in one transaction

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `EntityHardDeletionAtomicityIT.incidentAndResultCleanupFollowsSuccessfulDeletion`
- **Related:** ADR:2026-10-29-incident-listing-test-case-deletion-scoping-is-qualified

## Context
A hard delete committed the test case and its links first, and a background job deleted the
incident rows later. In between, and for good if the job failed, incidents existed with no test case,
and an incident listing with `include=all` answered 500 on them. Other time series are left behind on
purpose, because one parent can have millions of rows; an incident has a row per status change only.

## Decision
- A hard delete removes a test case's incidents, their history and their links in the transaction
  that removes the test case, for a single delete and for each chunk of a cascade (up to 500 test
  cases). `TestCaseRepository` does it in its `lockRowsForDelete`, the hook that runs there, so
  deletes of other entity types are unchanged.
- Search documents of the removed incidents are deleted in the background after the commit.
- Test case results stay in the background: there can be very many, and no reader needs their parent.
- Listings still skip an incident that lost its test case. A listing reads its rows and then their
  test cases in separate statements, so a delete can commit in between.

## Consequences
A delete that fails or rolls back keeps its incidents. A delete holds its locks for as long as
removing the incident history takes. For one test case with 2,000 incidents and 20,000 history rows,
the delete went from 0.6 to 1.4 s on PostgreSQL and from 2.0 to 3.7 s on MySQL (one local run each);
with 100 incidents it stayed near 0.3 s. Deleting a service with 500 test cases and 25,000 history
rows went from 14.1 to 15.9 s on MySQL and from 17.8 to 19.1 s on PostgreSQL; meanwhile the slowest
unrelated write went from 2.0 to 4.7 s on MySQL and stayed at 0.4 s on PostgreSQL. If that grows too long on real data, make the cascade chunk
smaller before moving the incidents out of the transaction.

# The glossary terms table reads approval tasks in pages of 50 rows, at most four at a time

- **Status:** Accepted
- **Revisions:** v1 2026-12-10 (initial)
- **Deciders:** anuj-kumary
- **Guard:** `useGlossaryProposals.test.tsx` (`keeps at most four reads in flight`, `reads only the new page when a term is expanded or more rows load`); `GlossaryReview.utils.test.ts` (`chunkPendingReviewIds`)
- **Related:** #40272, #40275, open-metadata/openmetadata-collate#9358

## Context
The terms table (`GlossaryTermTab`) used to load every open approval task in the glossary on
mount, page after page, which made glossary pages the slowest navigations in the frontend
performance report. It now reads only the tasks of the Draft and In Review rows it has loaded,
one React Query query per page of ids, refetched on focus. With Expand All and Load more, a table
can hold hundreds of pending rows, so the page boundaries decide how much is re-read when the rows
change, and the number of pages decides how many requests a refocus fires.

## Decision
- The table's approval-task reads are cut into pages of at most 50 ids (`PAGE_SIZE_LARGE`), per
  sibling list, **by row position**: each run of 50 loaded rows forms a page, and the page asks
  for the pending ids among those rows (`chunkPendingReviewIds`). A decided row, an expanded term
  or more loaded rows change only the pages whose rows changed; earlier pages keep their query
  keys and their cache.
- At most **4** of those reads are in flight at once, across all pages
  (`MAX_PARALLEL_TASK_READS`); more pages queue in FIFO order. React Query's `signal` is passed
  through, so a superseded read is cancelled.

## Consequences
A refocus on a table with many loaded pages sends its reads four at a time instead of all at once,
so a 300-row table finishes its refetch a little later. A decision re-reads one page, not the
pages after it. Rows removed from the list by the status filter shift the positions after them,
so those later pages are re-read once. Raise the cap only with a measurement of the backend list
under concurrent refetches; change the page rule only if pages stop being keyed by position.

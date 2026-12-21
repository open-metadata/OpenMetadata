# After a delete or restore, the Users list clears an active search, or refetches the page on screen

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Rohit0301, with review from chirag-madlani and ShaileshParmar11
- **Guard:** `src/test/browser/users/UserListActions.browser.test.tsx` (openmetadata-ui) and the Playwright helpers `permanentDeleteUser` / `softDeleteUser` in `playwright/utils/user.ts`
- **Related:** #39601 (bug), #39609 (first fix), #39608 (this rule)

## Context
A delete (soft or hard) or a restore on Settings › Users or Admins changes no filter, so no effect
refetches the list. The page used to refresh by clearing the search, which did nothing when the
search was already empty, leaving the row on screen until a reload (#39601). The first fix (#39609)
kept the search and re-ran it instead; with a search active it then refetched only the search, while
the e2e helpers `permanentDeleteUser` and `softDeleteUser` wait on a list refetch after acting on a
searched user, so they would hang. Three changes went back and forth on keeping versus clearing the
search.

## Decision
`UserListPageV1`'s `refreshUserList`, run after a delete or restore:
- **With a search active**, clears it (`handleSearch('')`): the page loads page 1 of the unsearched
  list, with the current Admins and Deleted filters.
- **Without a search**, refetches the page on screen with the same cursor. Only if that page comes
  back empty (its only user left the list) does it go back to page 1.
- A list fetch that fails, or that a newer request superseded, counts as no result: its response is
  dropped and it never triggers the fallback to page 1.

## Consequences
The e2e helpers can rely on a list request after acting on a searched user, and the browser tests
pin both paths. Keeping the search after an action would need the helpers to wait on the search
request instead, changed in the same PR as the page, with this record superseded.

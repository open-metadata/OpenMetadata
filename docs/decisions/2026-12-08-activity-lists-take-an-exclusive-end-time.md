# Entity and user activity lists take an exclusive end time

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial); v2 2026-12-09 (adds `startTs`); v3 2026-12-10 (the page names
  the next `endTs` in `paging.after`); v4 2026-12-10 (the UI reads past at most 3 empty pages)
- **Deciders:** Harsh Vador
- **Guard:** `ActivityResourceIT` ("test_getEntityActivityByFqn_endTsPagesToOlderEvents",
  "test_getUserActivity_endTsReturnsOnlyOlderEvents",
  "test_getUserActivity_pagesPastEventsTheCallerCannotView"), `ActivityStreamRepositoryTest`
  ("userActivityStopsBeforeEndTs", "userActivityHasNoUpperBoundWithoutEndTs",
  "userActivityFullPageNamesTheNextPagesEndTs", "userActivityShortPageIsTheLast",
  "userActivityFullPageWithinOneMillisecondMovesPastIt",
  "userActivityFirstFullPageWithinOneMillisecondMovesPastIt",
  "entityActivityCountStopsBeforeEndTs", "entityActivityCountStartsAtStartTs",
  "userActivityKeepsAStartTsPastTheFeedsThirtyDayFloor", "userActivityFloorsStartTsAtItsNinetyDayCap")
- **Related:** ADR:2026-11-16-a-capped-inbox-feed-is-cut-at-its-oldest-item

## Context
`GET /v1/activity/entity/{entityType}/{entityId}`, `/entity/{entityType}/name/{fqn}` and
`/user/{userId}` return the newest events in a `days` window, at most 200, and take no cursor. On a
busy entity or user, events older than the newest 200 cannot be reached, which is why the Inbox cuts
a capped feed at its oldest item.

## Decision
Those three endpoints take an optional `endTs`, in epoch milliseconds, and return only events whose
timestamp is strictly less than it, still bounded below by `days` and ordered newest first. Without
`endTs` they behave as before. The count-only response (`limit=0`) applies the same bound.

A full page carries the next older page's `endTs` in `paging.after`, as plain epoch milliseconds
rather than an encoded cursor; a short page carries none and is the last. It is the page's oldest
event plus one, so events that share the oldest timestamp come back again rather than being
skipped, and the client drops the ids it already has. When a whole page shares one millisecond,
`paging.after` is that millisecond, so paging moves past it. The server computes it from the page it
read, before `/user/{userId}` drops the events the caller cannot view, so the client never infers
the next page from what it was shown.
The repository represents an absent `endTs` as `Long.MAX_VALUE`, so one query serves both cases.

The same three endpoints also take an optional `startTs`, an inclusive lower bound in epoch
milliseconds used instead of `days`, as `/my-feed`, `/following` and `/mentions` already do. It is
floored at `MAX_PAGE_START_TS_DAYS` (91) days ago: these endpoints cap `days` at 90, where the feeds
cap it at 30 and floor `startTs` at `MAX_START_TS_DAYS` (31). A client whose window starts at the beginning of
a day can then count and list exactly that window: `days` counts whole days back from now, so it
reaches up to a day earlier.

## Consequences
Older activity on an entity or user page can be loaded on demand, and the Inbox cut can give way to
paging for these lists. A page can repeat events that share its oldest timestamp; if more than
`limit` events share one millisecond, paging skips the rest of them. On `/user/{userId}` a page can
be short or empty while `paging.after` still names an older page, because the caller may not view
every event the server read. The UI reads past such an empty page by itself, at most
`MAX_EMPTY_PAGES_READ_ON` (3) in a row, then offers Load more even with no rows, so a profile whose
recent events the caller can see none of costs a few requests, not one per page of the window.
The other activity lists (`/v1/activity`, `/my-feed`, `/following`, `/mentions`, `/about`) take no
end time yet.

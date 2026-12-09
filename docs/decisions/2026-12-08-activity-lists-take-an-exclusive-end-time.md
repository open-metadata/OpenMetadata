# Entity and user activity lists take an exclusive end time

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial); v2 2026-12-09 (adds `startTs`)
- **Deciders:** Harsh Vador
- **Guard:** `ActivityResourceIT` ("test_getEntityActivityByFqn_endTsPagesToOlderEvents",
  "test_getUserActivity_endTsReturnsOnlyOlderEvents"), `ActivityStreamRepositoryTest`
  ("userActivityStopsBeforeEndTs", "userActivityHasNoUpperBoundWithoutEndTs",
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
`endTs` they behave as before. The count-only response (`limit=0`) applies the same bound. A client
loads the next older page with `endTs` set to the oldest event it shows plus one, and drops the ids
it already has: events that share the oldest timestamp come back again rather than being skipped.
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
`limit` events share one millisecond, paging by `endTs` cannot get past them. `/user/{userId}`
filters out events the caller cannot view after reading the page, so a short or empty page does not
mean no older events exist. The other activity lists (`/v1/activity`, `/my-feed`, `/following`,
`/mentions`, `/about`) take no end time yet.

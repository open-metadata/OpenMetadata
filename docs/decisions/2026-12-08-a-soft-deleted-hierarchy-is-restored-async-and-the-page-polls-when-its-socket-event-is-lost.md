# A soft-deleted hierarchy is restored async, and the page polls when its socket event is lost

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial); v2 2026-12-10 (every service type; a late response is ignored; the page sets the restored state)
- **Deciders:** sonika-shah
- **Guard:** `useAsyncRestore.test.ts`; `restoreEntity` in `playwright/utils/entity.ts` (run by `ServiceEntity.spec.ts`)
- **Related:** ADR:2026-12-01-a-glossary-move-dialog-polls-when-its-socket-event-is-lost

## Context
Restoring a soft-deleted service (of any type), database or schema restores its whole subtree. The
synchronous `PUT /<entities>/restore` did that in the request, which takes minutes at about 10k
tables; any proxy with a shorter timeout answered 504 while the server kept going. The page then
showed the proxy's HTML in a toast, stayed "Deleted", and a second click was rejected with 400
because the first restore had finished. `PUT /<entities>/restore?async=true` already returns 202
with a `jobId` and reports the end on `restoreEntityChannel`, to the requesting user only, as a
best-effort event.

## Decision
- Service pages of every service type, and database and schema pages, restore with `async=true`
  through `useAsyncRestore`. After the 202 the page shows that the restore is running and the
  restore action is disabled.
- A restore response that arrives after the page switched to another entity is ignored. On
  success the page sets the entity to not deleted; it never toggles the flag, since the outcome
  can arrive minutes later, after something else already refreshed the entity.
- The job ends on the `restoreEntityChannel` event with its `jobId`, or when the entity read with
  `include=all` is no longer deleted. The page reads it every **5 s, at most 120 times (10 min)**;
  the budget covers a large subtree while bounding the extra load to one light GET per interval.
  Whichever comes first ends the job; a read that resolves after the job ended is ignored.
- When the budget runs out the page tells the user to refresh and keeps the restore action
  disabled: the restore may still be running, and its socket event can still end it.
- A 400 from the restore call is success when a fresh read shows the entity is no longer deleted
  (a stale page, a second click). The UI decides by reading the entity, not by matching the
  server's message.
- An HTML error body (a proxy's error page) is never shown as an error message; the caller's
  fallback text is shown instead.

## Consequences
A lost event costs the user at most one poll interval. A restore that outlives the budget ends
without a verdict until the user refreshes. A restore-job status endpoint keyed by `jobId` would
report the real outcome to any pod and tab and would replace the polling.

# A business process publish can name the revision of the draft's links its caller saw, and is refused with 412 when the links moved on

- **Status:** Accepted
- **Revisions:** v1 2026-11-10 (initial)
- **Deciders:** Harsha. A default that the second review of the business process branch proposed (backend finding 1) and this change implements. Harsha did not make this call and may overturn it.
- **Guard:** `BusinessProcessPublishIT` (`aLinkStagedAfterThePublisherReadTheLinks_isNotPublishedUntilTheyReadThemAgain`, `thePublishersOwnLinkEdit_givesTheRevisionTheirPublishNames`, `aPublishThatNamesNoLinksRevision_publishesTheStagedLinksAsBefore`), `BusinessProcessLinksIT.aLinkEditThatChangesNothing_leavesTheDraftAsItWas`, `ProcessDesigner.test.tsx` (the publish cases)
- **Related:** ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller, ADR:2026-11-09-business-process-writers-lock-the-entity-row-first, ADR:2026-11-09-business-process-publication-status-is-derived-and-draft-reads-need-editall

## Context
`If-Match` on a publish names the draft's sha256, and a link edit does not change the sha256. An
owner loaded the draft. Another editor, with EditAll on the process and EditLineage on a table,
then staged a link. The owner's publish still matched, and the link they never saw appeared on the
table's page, in `GET .../links` and in MCP.

## Decision
- The draft summary carries `linksRevision`, an integer from 0. A `PATCH .../links` that changes a
  staged row adds one, in its transaction, under the entity row lock. A change that changes no row
  leaves it as it was: what a publisher could have seen is the same, and counting it would refuse
  another editor's publish for nothing. A draft save carries the value over and a publish leaves it.
  Nothing resets it, so a value read before a publish cannot match again after one. A published
  process with no saved draft stands in with 0, and its first link edit stores 1.
- `GET` and `PUT .../draft`, and `fields=draft` for a caller with EditAll, return it in the draft
  summary. `GET .../links?scope=draft` and the `PATCH .../links` response return it as
  `linksRevision`. The published links leave it out. `GET .../links` reads the revision before the
  rows, so a link edit that lands in between leaves the caller an older revision than the links it
  shows: its publish is refused, never widened.
- `PUT .../publish?linksRevision=N` checks, after `If-Match`, that `N` is the stored value. Another
  value is 412 with a message that names the links. Without the parameter the publish works as
  before, so existing API and SDK callers keep working. The SDK has
  `publish(id, draftSha256, linksRevision)` beside `publish(id, draftSha256)`.
- The designer sends the revision that came with the links it shows: the draft-scope `GET .../links`
  it loaded, and the response of each `PATCH .../links` it sent. It does not take the revision of a
  draft save response. A save returns no links, so its revision could include a link the user has
  not seen. On a 412 from publish the designer reads the draft. The same sha256 means the links moved
  on, and the dialog says so and offers Reload. Another sha256 opens the dialog for a draft someone
  else saved, with Download my version.

## Consequences
The guarantee holds only for a caller that sends the parameter. A script that publishes without it
still publishes every staged link. The search document and the RDF graph leave out `draft`, so the
new field reaches neither. A hard delete of a linked entity removes its row without the process's
lock and without a new revision. That can only take a link away, never make one public. Revisit the
design if link edits need their own author trail, which a counter does not give.

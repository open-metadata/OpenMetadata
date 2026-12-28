# The change event feed returns only events of entities the caller may view

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `ChangeEventVisibilityTest`, `ChangeEventRepositoryFilterTest`,
  `ChangeEventDomainAccessIT`, `ChangeEventServiceTest` (SDK)
- **Related:** #40424, #40920,
  ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read,
  ADR:2026-11-13-a-listing-filters-its-rows-in-sql-compiled-from-the-callers-policies

## Context

`GET /v1/events` is open to admins and bots through `authorizeAdminOrBot`, which returns for any bot
without evaluating its policies. Each event carries the full entity it changed, so a bot whose
policies limit it to one domain read every domain's entities through the feed.

Authorizing the endpoint with the caller's policies cannot close this. A check on the listing has no
entity, and `hasDomain()` passes when there is none; and the default `DataConsumer` policy grants
`ViewAll`, so such a check would open the feed to every user. The decision has to be made per event.

## Decision

- Who may call the endpoint is unchanged: admins and bots; other users get `403`.
- Admins get every event, unfiltered. For other callers, events are checked by entity type, and only
  for types where a row's decision may differ for this caller (`RowDecisionGate.mayDiffer`): an own
  or team deny rule, or a view grant that is not unconditional. Since a team that owns a row brings
  its deny rules to callers outside it, one team's deny rule on view makes every bot's events of that
  type checked, `ingestion-bot`'s included.
- A checked event is judged as a read of its entity now (`ViewPermissionFilter.viewableIds`, batched
  per type), not on the copy the event stored: a copy can lack relationship fields, such as the
  copy a follow or vote event stores.
- An entity that no longer exists is judged only on the copy its `entityDeleted` event carries. Its
  other events are left out for a checked caller.
- A conversation event is judged by the conversation read check, for the conversation and its
  subject.
- Fail closed: an event without an entity type or id, with an unparsable payload, of a type without
  an entity repository, or whose check fails is left out.
- Paging follows the listing record: a filtered page refills from the following events up to 5 reads
  or 1000 scanned events, then returns short, or empty, with `paging.after` set. Clients page with
  `after` until it is null; the SDK's `ChangeEventService.list(ListParams)` sends it.
- The cursor stays a plain offset and is not sealed. It names a position in the event log, not the
  name or id of a hidden row, which is what sealing protects in other listings.

## Consequences

- Bots whose view is unconditional, such as `ingestion-bot` with its default policy, get the same
  events as before and pay no per-event check, until some team adds a deny rule on view.
- A checked caller does not see the events of types without a repository, nor the earlier events of
  a hard-deleted entity, even where it could read them before.
- An entity moved out of a bot's domain takes its earlier events with it, as a read of the entity
  would now return `403`.
- A client that polls with `timestamp` alone and stops at an empty page can miss events; it must
  follow `paging.after`.
- Conversation events are checked one at a time, within the scan budget. A page smaller than 100
  still reads 100 events per batch.

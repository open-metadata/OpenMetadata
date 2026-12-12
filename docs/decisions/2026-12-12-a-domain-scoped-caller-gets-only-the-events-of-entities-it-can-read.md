# A domain-scoped caller gets only the change events of entities it can read

- **Status:** Accepted
- **Revisions:** v1 2026-12-12 (initial)
- **Deciders:** Proposed in the pull request for #40424, for maintainer review
- **Guard:** `ChangeEventDomainFilterTest` in `openmetadata-service/src/test/java/org/openmetadata/service/resources/events/`
- **Related:** #40424, ADR:2026-11-03-a-csv-export-writes-only-rows-its-exporter-may-view

## Context
`GET /v1/events` returns each event with the full entity body and its change description. It only
checked `authorizeAdminOrBot`, so a bot holding `DomainOnlyAccessRole` got every domain's events,
although it gets 403 reading the same entities directly and search and lists narrow it.

## Decision
When `DomainAccessFilter.shouldApply` holds for the caller, each event on the page is kept only if
the caller may see its entity's domains, using the same hierarchy check as direct reads
(`SubjectContext.hasDomains`: own domain, its sub-domains, or no domain at all).

The entity's domains come, in order, from the event body's `domains` (when every reference has an
FQN), from the event's `domains` ids resolved to domain references, then from the entity as stored
now. If none of these gives the domains (a domain or entity that no longer resolves, a
time-series entity type), the event is dropped.

The filter runs on the page the repository already built. `paging.after` stays that page's
cursor, so a narrowed page can hold fewer than `limit` events, and `paging.total` counts the
events returned.

Admins and callers without the role see exactly what they saw before.

## Consequences
Domain-scoped bots can consume events without seeing other domains' bodies. A consumer must keep
following `paging.after` until it is empty rather than stop at a short page, which the endpoint
already asks for. Dropping unknown events means a domain-scoped bot may miss events of entities
that have since been hard-deleted or of time-series types; returning them would show data the
caller can't read. Revisit if events start carrying domain FQNs, which would make the lookups
unnecessary.

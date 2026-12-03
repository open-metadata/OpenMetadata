# Incident cards follow the list's date range and filter on the status event time

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Observability, UI team
- **Guard:** `IncidentManagerPageWidgets.test.tsx`
- **Related:** #38943, #39576; ADR:2026-11-16-incident-cards-describe-their-counts-as-daily-activity

## Context

The four AI-mode Incident Manager cards (Open, Resolved, Response Time, Resolution Time) always
queried the last 60 days. The incident list below them filters by a date range kept in the URL
(`startTs`, `endTs`) and by a date field (`dateField`: Created At or Updated At). With a range set,
the cards and the list described different periods and could not be compared.

## Decision

- The cards use the list's `startTs` / `endTs` URL params, read with `parseIncidentGroupFilters`,
  as their `chartFilter`. With neither param set they use the last 60 days, from the start of that
  day to the end of today.
- The cards always filter on the status event `timestamp`, the field their reports aggregate.
  `dateField` filters only the list rows and is not passed to the cards.
- The cards stay daily activity as the related record states. Their descriptions are unchanged;
  saying in the copy that the selected range applies is a wording change that needs its own record.

## Consequences

- Changing or clearing the range updates all four cards together, and a shared link reproduces them.
- With Updated At selected, the list filters incidents by their last update while the cards count
  the status events in the same range. The two still differ in what they count, as before.
- Passing `dateField` to the cards, or dropping the 60-day default, contradicts this record.

# OpenLineage eventTime is a plain string that the OpenLineage code parses as RFC 3339

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** sonika-shah, Vamsi-klu
- **Guard:** `OpenLineageMapperTest`, `OpenLineageResourceTest`, `OpenLineageResourceIT#testEventTimeWithUtcOffsetAndMicroseconds`, `OpenLineageResourceIT#testUnparseableEventTimeReturns400NamingValue`
- **Related:** #33028, #37634

## Context
`eventTime` in `openLineageRunEvent.json` was declared `"format": "date-time"`, so it was bound to
`java.util.Date` through the server's shared date format. That format accepts only a literal `Z`
and reads the fraction as a millisecond count. Airflow sends
`2026-09-08T08:29:49.711594+00:00`, which was rejected with a 400 that named no field; Spark sends
`2026-09-08T08:29:49.711594Z`, which was accepted and stored about twelve minutes late.

The shared format is also used to read and write every other `Date` on the server, including the
entity JSON already stored in the database, so changing it to fix one field was not worth the
risk. `eventTime` follows the OpenLineage spec, not an OpenMetadata format.

## Decision
- `eventTime` is `"type": "string"` with no `format`, and must stay that way. Putting
  `"format": "date-time"` back routes it through the shared date format again.
- `OpenLineageMapper` parses it with `OffsetDateTime.parse`: an offset is required (`Z` or
  `±HH:mm`), zero to nine fractional digits are accepted, and the value is truncated to epoch
  milliseconds.
- A value that does not parse (no offset, date only, `+0530`, an impossible date such as
  `2026-02-30`) is the producer's error. The single-event endpoint returns 400 with a message
  naming the value; the batch endpoint lists that event in `failedEvents` and processes the rest.
  The value is checked before the event-type filter and before any entity is resolved or created.
- Only that case is mapped to 400. Any other exception while an event is processed is still
  logged and returned as 500.
- A missing `eventTime` is not an error: `nominalStartTime` is used, then the server clock.

## Consequences
Producers that follow the OpenLineage spec work without a transformer. Values the old binding
tolerated but the spec does not allow (an epoch-millisecond number, a blank string) are now
rejected. The generated `eventTime` type is a string in every language, so clients format the
timestamp themselves. Other date fields keep the shared format and its limits; fixing those is
tracked by #33028 and would need its own record.

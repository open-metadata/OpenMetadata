# Schedules show their zone as its current UTC offset, and an app with no stored zone shows UTC

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Sweta Agarwalla
- **Guard:** `DateTimeUtils.test.ts` (`getUtcOffsetLabel`, `withScheduleTimezone`,
  `getScheduleDescriptionTexts`), `AppSchedule.test.tsx` (stored zone and UTC default),
  `SearchIndexApplication.browser.test.tsx`
- **Related:** ADR:2026-10-27-schedules-carry-an-iana-timezone (what is stored), open-metadata/OpenMetadata#38836

## Context

ADR:2026-10-27-schedules-carry-an-iana-timezone stores each schedule's zone as an IANA id and says
the cron description names that zone in parentheses. The screens did not agree on how: the ingestion
list and agent cards wrote `(UTC)`, the app Schedule tab put the zone on a separate Timezone row
and showed nothing for an app without a stored zone, and the hover cards showed no zone at all. Run
times, meanwhile, are written with an offset, `Dec 15, 2026, 01:45 (UTC+05:30)`
(`DATE_TIME_WITH_OFFSET_FORMAT`), so a schedule and its runs read in two different notations.

## Decision

- **Every schedule description ends with its zone as a UTC offset**, `At 12:00 AM (UTC+05:30)`,
  written by `withScheduleTimezone(text, zone)`, which uses `getUtcOffsetLabel(zone)`. This applies
  to the shared schedule text (ingestion list, agent cards), the `ScheduleInterval` preview, the app
  Schedule tab's Schedule Interval line, and the app, ingestion pipeline and test suite hover cards.
- The offset is the zone's offset **now**. A zone with daylight saving shows the offset in force
  today; the stored value stays the IANA id, so the schedule itself still follows the zone's rules.
- A zone Luxon cannot read is shown as written rather than dropped.
- **An app with no stored zone shows UTC**: it runs in the server JVM zone, which is UTC in the
  official images, and the UI cannot read the server's zone.
- The app Schedule tab no longer has a separate Timezone row; the zone is on the Schedule Interval.
- Schedules of external pipelines (a pipeline entity's `scheduleInterval`, read from Airflow and
  other orchestrators) carry no zone the platform knows, so they show none.

## Consequences

- A schedule and its run times read in the same notation.
- Two zones with the same offset today look the same; the picker still shows the IANA id when the
  schedule is edited.
- A self-hosted server whose JVM runs in another zone shows UTC for apps without a stored zone,
  which is wrong for that server. Revisit by exposing the server zone to the UI, or by storing a
  zone on every app.

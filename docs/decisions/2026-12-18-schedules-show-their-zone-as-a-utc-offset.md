# Schedules show their zone as its current UTC offset and offer no zone picker; a schedule with no stored zone shows UTC

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Sweta Agarwalla
- **Guard:** `DateTimeUtils.test.ts` (`getUtcOffsetLabel`, `getScheduleZoneLabel`, `withScheduleTimezone`,
  `getScheduleDescriptionTexts`), `AppSchedule.test.tsx` (stored zone and UTC default),
  `ScheduleInterval.test.tsx` (no picker), `ScheduleIntervalStep.test.tsx` (a new pipeline sends
  no zone, an edited one resends its own), `AppScheduleEdit.test.tsx`, `AppInstall.test.tsx`,
  `CronExpressionBuilder.test.tsx`, `SearchIndexApplication.browser.test.tsx`
- **Related:** ADR:2026-10-27-schedules-carry-an-iana-timezone (what is stored; its UI picker and
  browser-zone default are superseded here), open-metadata/OpenMetadata#38836

## Context

ADR:2026-10-27-schedules-carry-an-iana-timezone stores each schedule's zone as an IANA id and says
the cron description names that zone in parentheses. The screens did not agree on how: the ingestion
list and agent cards wrote `(UTC)`, the app Schedule tab put the zone on a separate Timezone row
and showed nothing for an app without a stored zone, and the hover cards showed no zone at all. Run
times, meanwhile, are written with an offset, `Dec 15, 2026, 01:45 (UTC+05:30)`
(`DATE_TIME_WITH_OFFSET_FORMAT`), so a schedule and its runs read in two different notations.

That record also put a zone picker on every schedule form (ingestion wizard, app install, app
schedule edit) and defaulted a new schedule to the browser zone. Choosing a zone per schedule is
more than most deployments need, and the zone a schedule runs in is decided by the platform, not by
whoever happens to create it: a new schedule landed in its creator's browser zone without them
choosing it. How a deployment chooses its scheduling zone is a separate decision, still open.

## Decision

- **Every schedule description ends with the zone it runs in**, written by
  `withScheduleTimezone(text, zone)`: plain `UTC` when the zone's offset today is zero,
  `At 12:00 AM (UTC)`, and otherwise the offset, `At 12:00 AM (UTC+05:30)`
  (`getScheduleZoneLabel`). `UTC+00:00` reads as noise next to a schedule; run times keep
  `getUtcOffsetLabel`'s full offset. This applies to the shared schedule text (ingestion list,
  agent cards), the `ScheduleInterval` preview, the app Schedule tab's Schedule Interval line, the
  app, ingestion pipeline and test suite hover cards, and the governance workflow builder's
  scheduled-trigger caption, which always reads `UTC`: a periodic trigger runs in the server zone,
  and the server rejects a stored zone whose rules differ.
- The offset is the zone's offset **now**. A zone with daylight saving shows the offset in force
  today; the stored value stays the IANA id, so the schedule itself still follows the zone's rules.
- A zone Luxon cannot read is shown as written rather than dropped.
- **An app with no stored zone shows UTC**: it runs in the server JVM zone, which is UTC in the
  official images, and the UI cannot read the server's zone.
- The app Schedule tab no longer has a separate Timezone row; the zone is on the Schedule Interval.
- **No schedule form offers a zone picker.** `ScheduleInterval` takes a `timezone` to display and
  has no way to change it.
- **A new schedule sends no zone**, so the server stores its default: `UTC` for a pipeline (the
  schema default), and for an app the server JVM zone (Quartz's default, UTC in the official
  images). The browser zone is no longer used.
- **An existing schedule keeps its stored zone**: editing it resends the zone it already has, and
  the description shows it. A zone can still be set through the API.
- Schedules of external pipelines (a pipeline entity's `scheduleInterval`, read from Airflow and
  other orchestrators) carry no zone the platform knows, so they show none.

## Consequences

- A schedule and its run times read in the same notation, except that a schedule in UTC says plain
  `UTC`. A run time is shown in the viewer's zone, so a schedule in UTC and its runs can show two
  different zones side by side; both are labelled.
- Two zones at offset zero today (UTC, and London in winter) both read `UTC`.
- Two zones with the same offset today look the same, and with no picker the IANA id is no longer
  shown anywhere in the UI.
- A schedule created in the UI before this change keeps the browser zone it was given, and nothing
  in the UI can change it back; the API can.
- A self-hosted server whose JVM runs in another zone shows UTC for apps without a stored zone,
  which is wrong for that server. Revisit by exposing the server zone to the UI, or by storing a
  zone on every app.

# Data models carry the refresh schedules their source reports

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** PR author; the scope (design option P1), the admin-mode inference and the card's visibility were chosen with the requester
- **Guard:** `RefreshScheduleValidatorTest`, `DashboardDataModelResourceIT` (refresh schedule tests), `DashboardDataModelIndexTest`, `test_powerbi_refresh_schedule.py`, `RefreshScheduleCard.test.tsx`, `RefreshScheduleCard.browser.test.tsx`
- **Related:** open-metadata/openmetadata-collate#8140, open-metadata/openmetadata-collate#9523, ADR:2026-12-15-powerbi-lifecycle-uses-completed-refresh-history

## Context

Power BI keeps a refresh schedule per semantic model: the days and times its data is reloaded, or
how often the query cache of a DirectQuery model is refreshed, in a Windows time zone. Users ask
when a model will next be fresh and whether its schedule is switched off. `lifeCycle.updated` says
when it last was (ADR:2026-12-15-powerbi-lifecycle-uses-completed-refresh-history); nothing said
when it will be. A schedule is a source fact, not an OpenMetadata setting, so it needs a field that
any dashboard connector can fill.

## Decision

**Field.** `DashboardDataModel.refreshSchedules` (and the same field on
`CreateDashboardDataModel`) is a list of `type/refreshSchedule.json`: a required `kind`
(`DataRefresh` or `CacheRefresh`), `enabled` when the source has an on/off switch, `days`,
`times` as 24-hour `HH:mm`, `intervalMinutes` (1 or more) for a schedule that runs every N
minutes, `timezone` as an IANA id, and `sourceTimezone` exactly as the source reported it.

**Server.** A PUT that omits the field keeps the stored list; a list that is sent replaces it
whole, a JSON patch can remove it, and a change makes a new version. `prepare()` rejects, with HTTP 400, a schedule
without a kind, an interval under 1, a time that is not `HH:mm`, or a zone that is not an IANA id,
and stores a valid zone trimmed. The field stays out of the search document until a search feature
maps it.

**Power BI.** With admin APIs, the connector reads `refreshSchedule` and
`directQueryRefreshSchedule` from the workspace scan it already runs. The scan leaves some models
out; an import-mode model (`contentProviderType` ending in `ImportMode`) with neither is stored as
`[{kind: DataRefresh, enabled: false}]`, read as "Not scheduled". Without admin APIs, it reads one
schedule per model: `/refreshSchedule` when the listing marks it `isRefreshable: true`,
`/directQueryRefreshSchedule` when `false`, and nothing when the flag is absent. These reads get no
application retries, and the first HTTP 429 skips the remaining schedule reads for the run. A read
the identity has no access to (HTTP 401, 403) is logged at info level, a schedule Power BI does not
keep (HTTP 400, 404, 415) at debug, and throttling, other failures and a payload that does not
parse as warnings. A failed or unreadable read sends no list, so the stored one is kept.

Days are sent Monday to Sunday and times zero-padded, sorted and unique, so an unchanged schedule
never makes a new version. Windows zone ids map to IANA ids through Unicode CLDR release 49
`windowsZones.xml` (territory 001). `UTC` stays `UTC`, where CLDR gives `Etc/UTC`. A zone the
table does not know leaves `timezone` out and keeps `sourceTimezone`.

**UI.** A Refresh card is in the data model page's default Model tab layout, at the top of the right
column. It shows on every Power BI semantic model, reading "Not reported" when no schedule was ever
stored, and on another model only once its list is non-empty. "Next refresh" is computed in the
browser from `days`, `times` and an IANA `timezone`, and is hidden for interval schedules and
unknown zones. "Last successful refresh" shows only on Power BI semantic models, the only ones
whose `lifeCycle.updated` comes from completed refreshes.

## Consequences

A dashboard connector can report schedules without a schema change, and a stale schedule never
overwrites a newer one when a read fails. Personas that saved a Model tab layout keep it as saved
and add the card from Customize. In admin mode, a scheduled refresh that Power BI leaves out of the
scan reads "Not scheduled" until the connector can read it otherwise. Searching or filtering by
schedule needs a mapping for the field first; reasons for "Not reported" are only in the ingestion
log. Revisit the admin-mode inference if the scan is shown to leave out models with an enabled
schedule.

# A chart PUT that names no dashboards keeps its dashboard links

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** Khairajani
- **Guard:** `ChartResourceIT#put_chartWithoutDashboards_keepsDashboardLinks`,
  `ChartResourceIT#bulk_chartWithoutDashboards_keepsDashboardLinks` and
  `ChartResourceIT#put_chartWithEmptyDashboards_unlinksDashboards`
- **Related:** open-metadata/openmetadata-collate#5968, the Metabase CLI E2E v2 suite (`ingest.repeat`)

## Context
Dashboard connectors send each chart before the dashboard that holds it, and the `CreateChart`
they send never lists dashboards; the later `CreateDashboard` names its charts. `PUT /v1/charts`
and `PUT /v1/charts/bulk` treated the missing list as empty and deleted every Dashboard→Chart link,
so on re-ingestion a chart vanished from its dashboards until the dashboard was written again, and
for good when the dashboard was unchanged or filtered out.

## Decision
- A chart PUT or bulk write whose `dashboards` is absent (null) keeps the chart's stored dashboard
  links. This holds with `overrideMetadata=true`.
- An explicit empty list removes them; a non-empty list replaces them, as before.
- PATCH applies the request as before.
- Dashboards own the Dashboard→Chart link. `ChartMapper.dashboards`, `ChartRepository.prepare`,
  `clearEntitySpecificRelationshipsForMany` and `ChartUpdater.keepsStoredDashboards` must keep null
  and an empty list apart.

## Consequences
Re-ingesting charts no longer unlinks them from dashboards. A client that wants to unlink a chart
through PUT must send `dashboards: []`. Revisit only if connectors start sending a chart's
dashboards with the chart itself.

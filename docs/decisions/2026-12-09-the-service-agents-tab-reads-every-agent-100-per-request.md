# The service Agents tab reads every agent of the service, 100 per request, with no pager

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** sweta1308
- **Guard:** `rest/ingestionPipelineAPI.test.ts#getAllIngestionPipelines`,
  `rest/applicationAPI.test.ts#getAiAutomationsByService` (each fails if the helper stops after one
  page), `useServiceAgents.test.ts` (badge count); reviewer for the "no pager" rule
- **Related:** #40162, #40164

## Context
The service Agents tab (the classic `ServiceDetailsPage` and the AI-mode page through
`useServiceAgents`) shows each agent as a card and has no pager. It read only the first page of
each list: 15 ingestion pipelines, and the `/ai/automations` endpoint's default of 10. Services
with more agents showed the full count in the badge but not the cards. The view cannot simply
page: the deployment summary card totals over every agent, and agents first seen on the progress
stream are merged into the same list.

## Decision
- The Metadata list reads every metadata ingestion pipeline of the service through
  `getAllIngestionPipelines`, and the Collate AI list reads every AutoPilot automation through
  `getAiAutomationsByService`. Each follows `paging.after` until a response carries no cursor.
- Each request asks for 100 rows (`ALL_INGESTION_PIPELINES_PAGE_SIZE`,
  `ALL_AI_AUTOMATIONS_PAGE_SIZE`, each citing this record). Both endpoints accept up to 1,000,000.
- The loop has **no maximum page count**. A cap would reintroduce the silent truncation this
  record exists to prevent, and the rows read are bounded by the agents the service actually has.
- The Metadata badge is the number of agents loaded plus stream-discovered agents, so it always
  matches the cards.

## Consequences
- Every agent is listed, and the badge and the summary card agree with the cards.
- A service with N metadata agents costs ceil(N / 100) sequential requests on open and on each
  refresh, each carrying `pipelineStatuses`. Typical services and every automations list (one per
  AutoPilot template) take one request.
- This is a bulk fetch, outside ADR:2026-10-13-ui-page-sizes-lists-15-25-50-grids-12-24-48.
- Revisit if services routinely reach hundreds of agents: the tab would then need server-side
  paging or virtualization with a summary computed by the server, not a cap on this loop.

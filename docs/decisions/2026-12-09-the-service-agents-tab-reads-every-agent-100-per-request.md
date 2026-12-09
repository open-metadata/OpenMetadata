# The service Agents tab reads every agent of the service, 100 per request, and pages the cards on screen

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial); v2 2026-12-09 (a search or filter on the classic page
  reads every match too)
- **Deciders:** sweta1308
- **Guard:** `rest/ingestionPipelineAPI.test.ts#getAllIngestionPipelines`,
  `rest/applicationAPI.test.ts#getAiAutomationsByService` (each fails if the helper stops after one
  page), `ServiceAgents.browser.test.tsx` (both pages: badge, two requests, on-screen paging),
  `MetadataAgentsView.test.tsx` (the page cut), `ServiceDetailsPage.test.tsx` (a search reads
  every match and stops at an empty page; a filter change returns to page 1)
- **Related:** #40162, #40164

## Context
The service Agents tab (the classic `ServiceDetailsPage` and the AI-mode page through
`useServiceAgents`) shows each agent as a card. It read only the first page of each list, 15
ingestion pipelines and the `/ai/automations` endpoint's default of 10, and rendered no pager, so
services with more agents showed the full count in the badge but not the cards. Fetching one page
per click would not fix it cleanly: the deployment summary card totals over every agent, and
agents first seen on the progress stream are merged into the same list.

## Decision
- The Metadata list reads every metadata ingestion pipeline of the service through
  `getAllIngestionPipelines`, and the Collate AI list reads every AutoPilot automation through
  `getAiAutomationsByService`. Each follows `paging.after` until a response carries no cursor.
- Each request asks for 100 rows (`ALL_INGESTION_PIPELINES_PAGE_SIZE`,
  `ALL_AI_AUTOMATIONS_PAGE_SIZE`, each citing this record). Both endpoints accept up to 1,000,000.
- The loop has **no maximum page count**. A cap would reintroduce the silent truncation this
  record exists to prevent, and the rows read are bounded by the agents the service actually has.
- The Metadata list pages the loaded agents **on screen** with the core `NextPrevious` pager in
  page-number mode (`MetadataAgentsView`), using the page's `usePaging` state: 15 per page by
  default, with the page-size picker. Changing page or page size sends no request. A list that
  shrinks below the current page shows its last page.
- A search or filter on the classic page reads every match the same way: the search index, 100
  per request, until the total is reached or a page comes back empty. So the on-screen pager is the
  only pager, and a new search or filter returns it to page 1. The tab renders no search box or
  filter today; this keeps that path consistent if one is wired back in.
- The deployment summary card and the Metadata badge use the whole list: the badge is the number
  of agents loaded plus stream-discovered agents.

## Consequences
- Every agent is reachable, and the badge and the summary card count every agent, not one page.
- A service with N metadata agents costs ceil(N / 100) sequential requests on open and on each
  refresh, each carrying `pipelineStatuses`. Typical services and every automations list (one per
  AutoPilot template) take one request.
- This is a bulk fetch, outside ADR:2026-10-13-ui-page-sizes-lists-15-25-50-grids-12-24-48.
- Revisit if services routinely reach hundreds of agents: the read itself would then need
  server-side paging with a summary computed by the server, not a cap on this loop.

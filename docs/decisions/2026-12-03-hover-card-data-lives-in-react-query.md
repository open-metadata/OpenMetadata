# Hover-card data lives in React Query: the entity for 5 minutes, live facts for 1

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial) · v2 2026-12-07 (counts from the paging total; the service's last-run lookup) · v3 2026-12-07 (asset counts from the search index; counts carried on the entity) · v4 2026-12-07 (people counts; a bot's roles) · v5 2026-12-08 (quality cards) · v6 2026-12-09 (AI and app cards; an app's last run)
- **Deciders:** Shrabanti Paul
- **Guard:** `useEntityHoverCard.test.tsx` (stale times and query keys), `EntityPopOverCard.test.tsx` (incident requests), `hoverCard.utils.test.ts` (strip selection), `serviceHoverCard.configs.test.ts` and `ServiceHoverCards.browser.test.tsx` (count and last-run requests), `governanceHoverCard.configs.test.ts` and `GovernanceHoverCards.browser.test.tsx` (asset-count and field requests); `peopleHoverCard.configs.test.ts` and `PeopleHoverCards.browser.test.tsx` (people counts and a bot's roles request); `aiHoverCard.configs.test.ts`, `appHoverCard.configs.test.ts`, `AiHoverCards.browser.test.tsx` and `AppHoverCards.browser.test.tsx` (per-type reads and an app's last-run request); reviewer
- **Related:** open-metadata/openmetadata-collate#9183, ADR:2026-11-06-floating-overlays-sit-on-bg-floating

## Context

The entity hover card (`EntityPopOverCard`) cached what it fetched in the application store's
`cachedEntityData`: a plain object keyed by FQN that grew with every entity hovered and never
expired. That was harmless while the card showed only a name, owners and tags. The new card also
shows facts that change while a page is open (whether tests are failing, when the table was last
profiled), and an object with no lifetime would keep showing a stale "Tests passing" for the rest
of the session. It was also an unbounded cache, which the repository forbids.

## Decision

- The hover card reads through React Query on the app's shared `queryClient`; `cachedEntityData`
  and `updateCachedEntityData` are removed from the application store.
- **The entity** (the GET by FQN with the type's `fields`) is keyed
  `['entity-hover-card', entityType, fqn, fields]` and is fresh for **5 minutes**
  (`HOVER_CARD_ENTITY_STALE_TIME_MS`). Name, description, owners and tags rarely change while a
  page is open, and hovering the same link again should not refetch it.
- **Live facts** (a request beyond the entity: the test summary, the latest table profile) are keyed
  `['entity-hover-card', entityType, fqn, 'fact', factId]` and are fresh for **1 minute**
  (`HOVER_CARD_FACT_STALE_TIME_MS`), so a re-hover after a test run shows the new result.
- **The incident strip** (Table): one request per open status (`New`, `Ack`, `Assigned`) to
  `testCaseIncidentStatus/search/list` with `latest=true` and `originEntityFQN`, up to 50 each, so
  resolved incidents are left out on the server and never use up the limit. The strip shows the
  most severe of them (`Severity1` first, an incident without a severity last), then the most
  recent; no strip when none is open or the table has no tests. A table with more than 50 open
  incidents of one status may show a less severe one; that is accepted for a hover preview.
- An unused card's queries are dropped after **10 minutes** (`HOVER_CARD_GC_TIME_MS`). That is the
  cache's bound: only cards hovered in the last ten minutes are held, however many entities a
  session touches.
- A stale entry still renders immediately and refreshes in the background (React Query's default),
  so a re-hover never shows a loader.
- The values live in `utils/entity/hover-card/hoverCard.constants.ts`.

## Consequences

Each card makes at most one entity request per 5 minutes and one request per fact per minute, and
the memory held is bounded by recent use rather than by the size of the catalog. Editing an entity
elsewhere in the app does not update an open hover card until its entity entry goes stale; if that
matters for a type, invalidate its `['entity-hover-card', entityType, fqn]` prefix after the edit.
Revisit the lifetimes if a type's facts need to be live to the second (an incident feed, a running
pipeline), by giving that fact a shorter stale time rather than shortening them all.

## Amendment (v2, 2026-12-07): counts and a service's last run

The service and hierarchy cards (open-metadata/openmetadata-collate#9185) add two lookups:

- **Counts of children** (a database's schemas, a schema's tables, a service's ingestion
  pipelines) come from the list endpoint's `paging.total`, as on the detail pages: `limit=0` when
  only the count is needed, so the children are never listed.
- **A service's last run**: one request to `services/ingestionPipelines` with `service` and
  `serviceType` (service names are unique per kind only), `fields=pipelineStatuses` and up to 50
  pipelines; the card shows the newest `pipelineStatuses[0].timestamp` among them, and the count
  from the same response's paging total. A service with more than 50 pipelines may show an older
  run; that is accepted for a hover preview.

## Amendment (v3, 2026-12-07): asset counts and counts on the entity

The governance cards (open-metadata/openmetadata-collate#9186) count in two more ways:

- **A count the entity carries** (a glossary's `termCount` and `usageCount`, a classification's
  `termCount`, a tag's or term's `usageCount`) is asked for in `fields` and shown with the
  entity: no second request. A domain's `childrenCount` is not used: it counts every level below
  the domain, while its page shows direct sub-domains.
- **A domain's or data product's assets** have no list endpoint, so they are counted the way their
  pages count them: one search over every index with the page's own filter and `pageSize: 0`,
  reading `hits.total.value`. A domain's direct sub-domains are counted the same way, over the
  domain index with its page's `parent.fullyQualifiedName` filter. Like any live fact each shows a
  skeleton while it loads and `--` if the search fails.
- **An ontology concept's hierarchy** is the one count read from listed `fields`
  (`superClasses`, `subClasses`): the concept API has no count endpoint. The server refuses a
  hierarchy past 10,000 axioms with a 400; the card then re-fetches with `lifecycleStatus` alone
  and shows the concept without its Hierarchy pill.

## Amendment (v4, 2026-12-07): people counts and a bot's roles

The people cards (open-metadata/openmetadata-collate#9186) never list a group's members to count
them:

- **A user's Owns and Follows** are counted the way the user page lists them: one search over
  every index with `pageSize: 0`, for assets owned by the user or one of their teams
  (`owners.id`), and for assets the user follows (`followers`).
- **A role's users** are counted over the user index by `roles.id`, so a role such as
  DataConsumer that every user holds is never listed. Its policies and teams come in `fields`.
- **A persona's users** are `userCount`, which the server counts; `users` is not requested.
  **A team's** users and sub-teams are `userCount` and `childrenCount` (direct children).
- **A bot's roles** belong to its bot user, so the card reads that user with `fields=roles` as a
  live fact: a skeleton while it loads, `--` if it fails, no pill without a bot user.

## Amendment (v5, 2026-12-08): quality cards

The quality and observability cards (open-metadata/openmetadata-collate#9187) read what their pages
read, plus one live fact:

- **A test case** asks for `testCaseResult,incidentStatus` in `fields`, so its last run and its
  latest incident record come with the entity; no second request. That record may be a resolved
  one, and the card says so ("Incident: Resolved").
- **An incident** has no entity of its own: it is the records of one `stateId`. The card reads
  `testCaseIncidentStatus/stateId/{stateId}` (the incident page's request) and shows the newest
  record's status, severity and assignee, timed from the oldest record (when it opened).
- **A test suite's schedule** is a live fact: when the suite has exactly one pipeline, that
  pipeline is read by FQN and its `scheduleInterval` described in words. The server lists
  pipelines in no fixed order, so a suite with none or several sends no request and shows no
  Schedule pill. Its pass rate comes from `summary` in `fields`.
- **A KPI** asks for `kpiResult`; an **alert** for `filteringRules`.
- **A Data Insights chart** such as "Owner coverage by team" is a custom chart
  (`DataInsightCustomChart`, what a KPI measures against), whose API has no GET by name (only
  `/name/{fqn}/data`). These cards use existing endpoints only, so its card is built from the name
  alone and sends no request. A name the server seeds as a system chart (the app's
  `SystemChartType`, the KPI charts in `DataInsightChart`, and two live charts) is badged
  "Data Insights" and titled in words; any other is badged "Custom" and keeps its name. The legacy
  `dataInsightChart` type keeps the minimal card in the quality family.

A quality card's status tints the header (`tintByStatus`): failed red, at-risk amber, passing or
enabled green. Other families keep their colour whatever their status.

## Amendment (v6, 2026-12-09): AI and app cards

The AI and app cards (open-metadata/openmetadata-collate#9188) read one entity each, plus one live
fact:

- **An LLM model, MCP server, AI application and prompt template** have no handler in
  `entityUtilClassBase.getEntityByFqn`, so each reads `/{collection}/name/{fqn}` (`rest/aiAssetAPI.ts`)
  with `include=all`, so a deleted one still opens and reads Deleted. Their counts (tools,
  resources, variables, the agents or apps that use them) are lengths of lists the entity carries;
  only an MCP server asks for `tools,resources` in `fields`.
- **A task** is read by its readable id (`/tasks/name/TASK-…`) with `assignees,about`; **an
  announcement** and **a learning resource** by their own GET by name; **a context memory** with
  `sourceEntity,sourceFile`, which the server leaves out unless asked, for its Source row.
- **An app's last run** is a live fact: `apps/name/{name}/status?limit=1`, the newest run record
  (none when the app has never run; the card then reads "Enabled"). Not `runs/latest`: for an
  External app that returns the pipeline status with no run `status`, and fetches the pipeline's
  logs from the pipeline service on every call. A disabled app sends no request and reads
  "Disabled". A cron schedule is described in words once the cron parser has loaded, with no
  request.
- The AI types, a memory, an announcement and a learning resource have no page in OpenMetadata, so
  their cards have no View more and a markdown link to one does not navigate, unless a downstream
  build routes the type through `hasEntityLink` (Collate's AI asset pages). A task's View more
  waits for the task, then opens its asset's Tasks tab.

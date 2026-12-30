# Ingestion pipeline alert links open the service Agents tab, Metadata sub-tab

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** backend notifications, UI services
- **Guard:** `EntityUrlsTest`, `BuildEntityUrlHelperTest`, `NotificationTemplateHelperAdvancedTest`
  (backend link), `ServiceDetailsPage.test.tsx` "Legacy ingestions tab" and
  `connections.module.test.tsx` (UI redirects, classic and AI mode); `IngestionPipelineAlertLink.spec.ts` (Playwright: a real alert's
  link opens the Agents tab in both modes, so a rename on either side fails it)
- **Related:** open-metadata/OpenMetadata#39502, open-metadata/OpenMetadata#39501,
  open-metadata/OpenMetadata#20178

## Context
Notifications for `ingestionPipeline` events (email templates, Slack, Teams, Google Chat) link to
the UI. The backend wrote the UI route as a string literal, `/service/<type>s/<fqn>/ingestions`.
#20178 renamed the UI tab from `ingestions` to `agents` without touching the backend, so every
such link opened a blank service page. Unit tests asserted the same literal and kept passing.

## Decision
- `EntityUrls.getIngestionPipelineUrl` and `BuildEntityUrlHelper` link non-test-suite,
  non-application pipelines to `/service/<serviceType>s/<serviceFqn>/agents/metadata`: the UI
  service page's `EntityTabs.AGENTS` tab with the `ServiceAgentSubTabs.METADATA` sub-tab.
- The path is defined once, as `EntityUrls.SERVICE_AGENTS_TAB`; both builders use it.
- A `/service/<category>/<fqn>/ingestions` URL, from links sent before this change, still lands
  on the Agents tab: in classic mode `ServiceDetailsPage` replaces it with the `agents/metadata`
  path, and in AI mode the connections module's `/service` redirect maps the `ingestions` tab to
  `/connections/<category>/<fqn>/agents`. Both read `LEGACY_INGESTIONS_TAB` from
  `constants/constants.ts`.

## Consequences
- Renaming `EntityTabs.AGENTS` or `ServiceAgentSubTabs.METADATA`, or moving the service Agents
  tab, must update `EntityUrls.SERVICE_AGENTS_TAB` in the same change, and redirect the old path
  in both modes as `LEGACY_INGESTIONS_TAB` does.
- The `ingestions` redirect stays while notification links using it may still be in inboxes.
- Revisit if the backend gains a shared route registry with the UI; this record then names it.

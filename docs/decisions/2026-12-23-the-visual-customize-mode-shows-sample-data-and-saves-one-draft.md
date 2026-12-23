# The visual customize mode shows sample data and saves one draft

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** UI team
- **Guard:** `PersonaCustomizeApp.test.tsx`, `SampleDataProvider.test.tsx`, `usePersonaCustomizeStore.test.ts`
- **Related:** ADR:2026-12-23-prebuilt-personas-are-marked-by-the-system-provider

## Context
Admins customized a persona's sidebar, Home and details pages in separate editors, each away from
the page it changes. The visual mode shows the app as members of the persona see it and edits those
same settings in place. The admin's own data would be misleading there: members have other
permissions, and an empty install would show nothing to click.

## Decision
- The mode is a view of the persona's layout document. It adds no setting and no endpoint, and it
  never checks `provider`: `canCustomizeVisually` alone decides which personas are offered it.
- Listing pages are one generic page of sample rows (`PreviewListingPage`), not the live pages fed
  with fake responses. Where members can switch views (Domains, Data products), the toggle edits
  `defaultViewModes`, the setting behind View Mode in the App layout card. Home renders the real
  Domains and Data products widgets over a query client seeded with sample data, and the widget
  picker's picture for every other one: the real ones would load the admin's data, and My tasks
  could resolve it. Curated assets is real while editing, since its rule is set inside it.
- Pages come from `PersonaClassBase.getPreviewPages()`, matched to sidebar items by route. A
  distribution adds its own there; a page without an entry says it is not part of the preview.
- Details pages are the existing editors, with their own headers hidden.
- Every edit goes to one draft (`usePersonaCustomizeStore`), and Save sends one document write. The
  open page and mode live in the URL hash.
- Saving first reads what is stored and merges the draft onto it (`rebasePersonaDocument`): the save
  is a patch by position, so made from an older read it could change the wrong sidebar item. Each
  page and the sidebar merge separately. If two admins change the sidebar, the last save wins.
- The draft is kept in memory, so leaving the mode without closing it resumes the edits, merged the
  same way. A reload or opening another persona loses them; the browser warns about the reload only
  while the mode is open.

## Consequences
Previews need no permissions or data and cannot leak or change any. The cost is that a listing shows
the title, main columns and views of the real page, but not its filters. A new Home widget shows its
picture until it is seeded in `sampleData.utils.ts`. Turning the mode on for custom personas means
changing `canCustomizeVisually` and removing the settings cards it replaces; the classic navigation
and App layout cards are not covered and need a place first.

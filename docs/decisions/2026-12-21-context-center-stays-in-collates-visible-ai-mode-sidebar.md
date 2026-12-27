# Context Center stays in Collate's visible AI-mode sidebar

- **Status:** Superseded by ADR:2026-12-22-context-center-follows-connections-in-the-ai-mode-sidebar
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** UI maintainers
- **Guard:** `AppModeSidebarPersonaCustomization.spec.ts` › *the default persona sidebar shows the default visible items in order* (Collate nightly, `COLLATE_APP_MODE_SIDEBAR_DEFAULT_VISIBLE_NAV_KEYS`); OSS order in `SidebarSubMenuVisibility.browser.test.tsx`
- **Related:** #40365, #39392, #41186

## Context
The app-mode sidebar sorts the merged module list by `navOrder` and shows only the first
`APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT` (10) items. The rest go under **More**. OSS has fewer than
10 modules, so it never overflows. Collate adds Chat, Dashboards and Automations, which fills the
first 10 slots up to Context Center (`navOrder` 80). Any new module with a lower `navOrder` pushes
Context Center under More in Collate only. OSS CI does not catch this. #40365 added AI Registry at 64,
and Context Center dropped out of Collate's default sidebar until #41186 moved AI Registry to 82.
#39392 had restored Context Center to the same list once before.

## Decision
Context Center must stay within the first `APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT` items of Collate's
default AI-mode sidebar. A new top-level module uses a `navOrder` greater than 80 unless it is
deliberately meant to displace an item from Collate's visible list. That choice needs product
sign-off and an update to `COLLATE_APP_MODE_SIDEBAR_DEFAULT_VISIBLE_NAV_KEYS` in the same PR.

## Consequences
New modules land under More in Collate by default, and personas can still pin them through sidebar
customization. Promoting a module into the visible list is an explicit choice: it changes a
Collate-wide default, so the visible count or the order has to be revisited on purpose. If Collate
removes one of its own visible modules or the visible count grows, this rule can be relaxed.

# A LESS-to-Tailwind migration keeps what a fresh page load shows

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Harshit Shah
- **Guard:** `ActivityFeedTab.component.test.tsx` (`omits the outer border when bordered is false`);
  `EntitySummaryPanel.test.tsx` (`adds containerClassName to the summary panel card`);
  `PersonaSelectableList.component.test.tsx` (`applies titleProps size and weight to the popover title`)
- **Related:** open-metadata/openmetadata-collate#8288

## Context
A LESS file imported by a lazily loaded page is only in the document once that page has been
visited. `users.less` restyled shared pieces (`.activity-feed-tab`, `.summary-panel-container`,
`.domain-link`, the persona popover title) without scoping them to the user page. After a visit to
a user profile, those rules also changed the Explore summary panel, every domain link and the
Teams persona popover until the next full reload. The look of those screens depended on browsing
order.

## Decision
- A migration reproduces the styles each screen has on a fresh load of that screen.
- Rules that reached other screens only because their page had been visited earlier are dropped.
- Where the owning page needs a shared component to look different, the component gets a prop
  (`ActivityFeedTab bordered`, `EntitySummaryPanel containerClassName`,
  `PersonaSelectableList titleProps`) and only that page passes it.
- Breakpoints keep the LESS boundary. `@media (max-width: N)` includes `N`, while Tailwind's
  `max-[N]` is `width < N`. So write the wide layout as `min-[N+1px]:` over a narrow base.

## Consequences
After visiting a user profile, other screens no longer change. The Explore panel, domain links and
the Teams persona title keep their fresh-load look. Each style difference a page needs is visible
as a prop at its call site, not hidden in a stylesheet that loads late.
